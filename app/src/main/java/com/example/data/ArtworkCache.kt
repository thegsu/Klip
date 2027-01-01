package com.example.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Ultra-lightweight cover cache (3 MB RAM cap, RGB_565) supporting:
 * 1) Persistent local covers saved on download (instant, zero decoder cost)
 * 2) Embedded ID3v2 APIC pictures via MediaMetadataRetriever
 * 3) System MediaStore loadThumbnail (API 29+)
 * 4) Remote HTTPS thumbnails (cached locally to disk)
 */
object ArtworkCache {

    private const val MAX_CACHE_BYTES = 3 * 1024 * 1024
    private const val MAX_EMBED_JPEG_BYTES = 120 * 1024 // LAME jump3r limit is 128 KB (131072 bytes)
    private const val COVER_DIR = "covers"

    private val bitmapCache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val missingLocal = object : LruCache<String, Boolean>(256) {}
    private val missingRemote = object : LruCache<String, Boolean>(128) {}
    private val keyHashCache = object : LruCache<String, String>(512) {}
    private val decodeSemaphore = Semaphore(2)
    private val sha1Local = object : ThreadLocal<MessageDigest>() {
        override fun initialValue(): MessageDigest = MessageDigest.getInstance("SHA-1")
    }

    private val _coverRevision = MutableStateFlow(0)
    val coverRevision: StateFlow<Int> = _coverRevision.asStateFlow()

    /** Normalizes content://media/external_primary/... and external/... to the same key. */
    fun canonicalUriKey(uriString: String): String {
        return uriString.replace(
            "content://media/external_primary/",
            "content://media/external/"
        )
    }

    /** Fast synchronous lookup so ArtworkTile renders cached covers on frame 0 without flicker. */
    fun getMemoryCached(uriString: String, remoteFallbackUrl: String?, targetSizePx: Int): Bitmap? {
        if (uriString.isNotBlank()) {
            val canonical = canonicalUriKey(uriString)
            bitmapCache.get("local:$canonical@$targetSizePx")?.let { return it }
        }
        if (!remoteFallbackUrl.isNullOrBlank()) {
            bitmapCache.get("remote:$remoteFallbackUrl@$targetSizePx")?.let { return it }
        }
        return null
    }

    suspend fun load(
        context: Context,
        uriString: String,
        targetSizePx: Int,
        remoteFallbackUrl: String? = null
    ): Bitmap? {
        val canonical = canonicalUriKey(uriString)
        val cacheKey = "local:$canonical@$targetSizePx"
        bitmapCache.get(cacheKey)?.let { return it }

        return withContext(Dispatchers.IO) {
            decodeSemaphore.withPermit {
                coroutineContext.ensureActive()
                bitmapCache.get(cacheKey)?.let { return@withPermit it }

                // 1. Fast disk cover cache written at download time
                val diskFile = coverFileForKey(context, canonical)
                if (diskFile.exists() && diskFile.length() > 0L) {
                    val bmp = decodeSampledFile(diskFile, targetSizePx)
                    if (bmp != null) {
                        bitmapCache.put(cacheKey, bmp)
                        return@withPermit bmp
                    }
                }

                // 2. Embedded album art / system thumbnail
                if (missingLocal.get(canonical) == null) {
                    val embedded = loadEmbeddedOrSystemThumb(context, uriString, targetSizePx)
                    if (embedded != null) {
                        bitmapCache.put(cacheKey, embedded)
                        return@withPermit embedded
                    }
                    missingLocal.put(canonical, true)
                }

                // 3. Optional remote fallback (e.g., Download history)
                if (!remoteFallbackUrl.isNullOrBlank()) {
                    val remote = loadRemoteInternal(context, remoteFallbackUrl, targetSizePx)
                    if (remote != null) {
                        bitmapCache.put(cacheKey, remote)
                        return@withPermit remote
                    }
                }
                null
            }
        }
    }

    suspend fun loadRemote(
        context: Context,
        urlString: String,
        targetSizePx: Int
    ): Bitmap? {
        if (urlString.isBlank()) return null
        val cacheKey = "remote:$urlString@$targetSizePx"
        bitmapCache.get(cacheKey)?.let { return it }
        return withContext(Dispatchers.IO) {
            decodeSemaphore.withPermit {
                coroutineContext.ensureActive()
                loadRemoteInternal(context, urlString, targetSizePx)
            }
        }
    }

    fun saveCoverBytesForUri(context: Context, uriString: String, jpegBytes: ByteArray) {
        if (jpegBytes.isEmpty()) return
        val canonical = canonicalUriKey(uriString)
        runCatching {
            val file = coverFileForKey(context, canonical)
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { it.write(jpegBytes) }
            missingLocal.remove(canonical)
            // Only remove stale entries for this track instead of evicting the entire RAM cache.
            val prefix = "local:$canonical@"
            bitmapCache.snapshot().keys.forEach { key ->
                if (key.startsWith(prefix)) bitmapCache.remove(key)
            }
            _coverRevision.value = _coverRevision.value + 1
        }
    }

    /**
     * Fetches a thumbnail URL, center-crops it into a crisp 1:1 album cover (removing
     * YouTube's dark letterbox bars), and compresses to JPEG <= 120 KB for ID3v2 APIC embedding.
     */
    suspend fun fetchSquareCoverJpeg(
        urlString: String?,
        videoId: String? = null
    ): ByteArray? {
        val candidates = buildList {
            if (!urlString.isNullOrBlank() && urlString.startsWith("https://", ignoreCase = true)) {
                add(urlString)
            }
            if (!videoId.isNullOrBlank()) {
                val hq = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
                val mq = "https://i.ytimg.com/vi/$videoId/mqdefault.jpg"
                if (hq !in this) add(hq)
                if (mq !in this) add(mq)
            }
        }
        if (candidates.isEmpty()) return null

        return withContext(Dispatchers.IO) {
            var rawBytes: ByteArray? = null
            for (candidate in candidates) {
                rawBytes = downloadUrlBytes(candidate)
                if (rawBytes != null && rawBytes.isNotEmpty()) break
            }
            if (rawBytes == null || rawBytes.isEmpty()) return@withContext null
            val rawBmp = decodeSampledBytes(rawBytes, 480) ?: return@withContext null
            val square = cropCenterSquare(rawBmp, targetSize = 400)
            if (square !== rawBmp) rawBmp.recycle()

            try {
                for (quality in intArrayOf(82, 70, 58, 46)) {
                    val out = ByteArrayOutputStream(32 * 1024)
                    square.compress(Bitmap.CompressFormat.JPEG, quality, out)
                    val bytes = out.toByteArray()
                    if (bytes.size <= MAX_EMBED_JPEG_BYTES) {
                        return@withContext bytes
                    }
                }
                val smaller = Bitmap.createScaledBitmap(square, 280, 280, true)
                val out = ByteArrayOutputStream(20 * 1024)
                smaller.compress(Bitmap.CompressFormat.JPEG, 70, out)
                smaller.recycle()
                out.toByteArray().takeIf { it.size <= MAX_EMBED_JPEG_BYTES }
            } finally {
                square.recycle()
            }
        }
    }

    fun clearMemory() {
        bitmapCache.evictAll()
        missingLocal.evictAll()
        missingRemote.evictAll()
    }

    private fun loadEmbeddedOrSystemThumb(
        context: Context,
        uriString: String,
        targetSizePx: Int
    ): Bitmap? {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val bytes = retriever.embeddedPicture
            if (bytes != null && bytes.isNotEmpty()) {
                val bmp = decodeSampledBytes(bytes, targetSizePx)
                if (bmp != null) return bmp
            }
        } catch (_: Exception) {
            // Fall through to system thumbnail
        } finally {
            runCatching { retriever.release() }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val thumb = context.contentResolver.loadThumbnail(
                    uri,
                    Size(targetSizePx.coerceAtLeast(96), targetSizePx.coerceAtLeast(96)),
                    null
                )
                return thumb
            }
        }
        return null
    }

    private fun loadRemoteInternal(
        context: Context,
        urlString: String,
        targetSizePx: Int
    ): Bitmap? {
        val cacheKey = "remote:$urlString@$targetSizePx"
        bitmapCache.get(cacheKey)?.let { return it }
        if (missingRemote.get(urlString) != null) return null

        val diskFile = coverFileForKey(context, urlString)
        if (diskFile.exists() && diskFile.length() > 0L) {
            val bmp = decodeSampledFile(diskFile, targetSizePx)
            if (bmp != null) {
                bitmapCache.put(cacheKey, bmp)
                return bmp
            }
        }

        if (!urlString.startsWith("https://", ignoreCase = true)) {
            missingRemote.put(urlString, true)
            return null
        }

        val rawBytes = downloadUrlBytes(urlString)
        if (rawBytes == null || rawBytes.isEmpty()) {
            missingRemote.put(urlString, true)
            return null
        }

        val decoded = decodeSampledBytes(rawBytes, targetSizePx)
        if (decoded == null) {
            missingRemote.put(urlString, true)
            return null
        }

        // Crop to clean square (removes YouTube 4:3 letterbox bars) and persist locally.
        val square = cropCenterSquare(decoded, minOf(decoded.width, decoded.height, 400))
        if (square !== decoded) decoded.recycle()
        runCatching {
            diskFile.parentFile?.mkdirs()
            FileOutputStream(diskFile).use { out ->
                square.compress(Bitmap.CompressFormat.JPEG, 78, out)
            }
        }

        bitmapCache.put(cacheKey, square)
        return square
    }

    private fun downloadUrlBytes(urlString: String): ByteArray? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6_000
                readTimeout = 8_000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "image/*")
                setRequestProperty("User-Agent", "Mozilla/5.0 (Android) Sona/1.0")
            }
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream(24 * 1024)
                val buf = ByteArray(8 * 1024)
                var total = 0
                while (total < 2 * 1024 * 1024) {
                    val read = input.read(buf)
                    if (read == -1) break
                    out.write(buf, 0, read)
                    total += read
                }
                out.toByteArray()
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun cropCenterSquare(src: Bitmap, targetSize: Int): Bitmap {
        val side = minOf(src.width, src.height)
        // For classic 4:3 YouTube hqdefault thumbnails (480x360), trim slightly inside to avoid black bars.
        val isLetterboxed4x3 = src.width * 3 == src.height * 4
        val cropSide = if (isLetterboxed4x3) (side * 0.78f).toInt().coerceAtLeast(1) else side
        val cropX = (src.width - cropSide) / 2
        val cropY = (src.height - cropSide) / 2
        val cropped = if (cropX != 0 || cropY != 0 || cropSide != src.width || cropSide != src.height) {
            Bitmap.createBitmap(src, cropX, cropY, cropSide, cropSide)
        } else {
            src
        }
        return if (cropped.width != targetSize || cropped.height != targetSize) {
            Bitmap.createScaledBitmap(cropped, targetSize, targetSize, true).also {
                if (cropped !== src) cropped.recycle()
            }
        } else {
            cropped
        }
    }

    private fun decodeSampledBytes(data: ByteArray, reqSize: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        val sample = calcSampleSize(bounds.outWidth, bounds.outHeight, reqSize) ?: return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeByteArray(data, 0, data.size, opts)
    }

    private fun decodeSampledFile(file: File, reqSize: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val sample = calcSampleSize(bounds.outWidth, bounds.outHeight, reqSize) ?: return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    private fun calcSampleSize(width: Int, height: Int, reqSize: Int): Int? {
        if (width <= 0 || height <= 0) return null
        var sample = 1
        val maxDim = maxOf(width, height)
        while ((maxDim / sample) > reqSize * 2) {
            sample *= 2
        }
        return sample
    }

    private fun coverFileForKey(context: Context, key: String): File {
        val hex = keyHashCache.get(key) ?: run {
            val md = sha1Local.get() ?: MessageDigest.getInstance("SHA-1")
            md.reset()
            val digest = md.digest(key.toByteArray(Charsets.UTF_8))
            buildString(20) {
                for (i in 0 until 10) {
                    val v = digest[i].toInt() and 0xFF
                    append("0123456789abcdef"[v ushr 4])
                    append("0123456789abcdef"[v and 0x0F])
                }
            }.also { keyHashCache.put(key, it) }
        }
        return File(File(context.filesDir, COVER_DIR), "$hex.jpg")
    }
}
