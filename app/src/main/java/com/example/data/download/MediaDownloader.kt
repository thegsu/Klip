package com.example.data.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.example.data.ArtworkCache
import com.example.data.AudioLibraryScanner
import com.example.data.network.HttpStatusException
import com.example.data.network.ResolvedAudio
import com.example.data.network.YouTubeLinkParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class SavedMp3Result(
    val uri: String,
    val fileName: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String? = null
)

enum class DownloadPhase {
    DOWNLOADING,
    ENCODING
}

class MediaDownloader(private val context: Context) {

    private val client = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(6, 30, TimeUnit.SECONDS))
        .retryOnConnectionFailure(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    suspend fun downloadAndSaveMp3(
        resolved: ResolvedAudio,
        bitrateKbps: Int,
        customTreeUri: String?,
        onProgress: (phase: DownloadPhase, percent: Int) -> Unit
    ): SavedMp3Result = withContext(Dispatchers.IO) {
        val tempDir = File(context.cacheDir, "sona_tmp").apply { mkdirs() }
        val ext = when (resolved.mimeType.lowercase()) {
            "audio/mpeg" -> "mp3"
            "audio/mp4" -> "m4a"
            "audio/webm" -> "webm"
            else -> "bin"
        }
        val rawFile = File(tempDir, "raw_${System.nanoTime()}.$ext")
        val mp3File = File(tempDir, "out_${System.nanoTime()}.mp3")
        val taggedFile = File(tempDir, "tag_${System.nanoTime()}.mp3")

        try {
            val isAlreadyMp3 = resolved.isServerMp3 || resolved.mimeType.equals("audio/mpeg", true)
            val maxDlPct = if (isAlreadyMp3) 95 else 55

            // Fetch album cover concurrently with audio download so it adds zero extra wait time.
            val fallbackThumb = resolved.thumbnailUrl?.takeIf { it.isNotBlank() }
                ?: "https://i.ytimg.com/vi/${resolved.videoId}/hqdefault.jpg"
            val coverBytes: ByteArray? = coroutineScope {
                val coverDeferred = async {
                    ArtworkCache.fetchSquareCoverJpeg(
                        urlString = fallbackThumb,
                        videoId = resolved.videoId
                    )
                }

                downloadFast(
                    resolved = resolved,
                    targetFile = rawFile,
                    onProgress = { pct ->
                        val mapped = (pct * maxDlPct) / 100
                        onProgress(DownloadPhase.DOWNLOADING, mapped.coerceIn(0, maxDlPct))
                    }
                )

                coverDeferred.await()
            }

            currentCoroutineContext().ensureActive()
            if (rawFile.length() <= 0L) {
                throw IOException("Downloaded audio file is empty")
            }

            val finalFile = if (isAlreadyMp3) {
                if (!hasId3v2Header(rawFile)) {
                    prependId3v2WithCover(rawFile, taggedFile, resolved.title, resolved.artist, coverBytes)
                    taggedFile
                } else {
                    rawFile
                }
            } else {
                onProgress(DownloadPhase.ENCODING, 56)
                Mp3Transcoder.transcodeToMp3(
                    inputFile = rawFile,
                    outputMp3 = mp3File,
                    bitrateKbps = bitrateKbps,
                    onProgress = { encodePct ->
                        val mapped = 56 + ((encodePct * 42) / 100)
                        onProgress(DownloadPhase.ENCODING, mapped.coerceIn(56, 98))
                    }
                )
                if (mp3File.length() <= 0L) {
                    throw IOException("Encoded MP3 is empty")
                }
                prependId3v2WithCover(
                    src = mp3File,
                    dest = taggedFile,
                    title = resolved.title,
                    artist = resolved.artist,
                    coverJpeg = coverBytes
                )
                taggedFile
            }

            currentCoroutineContext().ensureActive()
            if (finalFile.length() <= 0L) {
                throw IOException("Final MP3 file is empty")
            }
            val safeName = "${YouTubeLinkParser.sanitizeFileName(resolved.title)}.mp3"
            val savedUri = saveMp3ToDestination(finalFile, safeName, resolved, customTreeUri)
            val savedUriStr = savedUri.toString()

            // Save persistent disk cover copy so UI shows cover instantaneously.
            if (coverBytes != null) {
                ArtworkCache.saveCoverBytesForUri(context, savedUriStr, coverBytes)
            }

            SavedMp3Result(
                uri = savedUriStr,
                fileName = safeName,
                title = resolved.title,
                artist = resolved.artist,
                thumbnailUrl = resolved.thumbnailUrl
                    ?: "https://i.ytimg.com/vi/${resolved.videoId}/hqdefault.jpg"
            )
        } finally {
            runCatching { rawFile.delete() }
            runCatching { mp3File.delete() }
            runCatching { taggedFile.delete() }
        }
    }

    private suspend fun downloadFast(
        resolved: ResolvedAudio,
        targetFile: File,
        onProgress: (Int) -> Unit
    ) {
        val total = resolved.contentLength
        val isGoogleVideo = resolved.streamUrl.contains("googlevideo.com", ignoreCase = true)

        // Use 3 concurrent range workers for larger googlevideo.com files for 2–3x faster downloads.
        if (isGoogleVideo && total > PARALLEL_MIN_BYTES) {
            val parallelOk = runCatching {
                downloadParallelChunks(resolved, targetFile, total, onProgress)
                targetFile.length() == total
            }.getOrElse { err ->
                if (err is HttpStatusException && (err.code == 403 || err.code == 404 || err.code == 410)) {
                    throw err
                }
                false
            }
            if (parallelOk) return
            targetFile.delete()
        }

        downloadResumable(resolved, targetFile, onProgress)
    }

    private suspend fun downloadParallelChunks(
        resolved: ResolvedAudio,
        targetFile: File,
        total: Long,
        onProgress: (Int) -> Unit
    ) = coroutineScope {
        val ranges = ArrayList<LongRange>()
        var start = 0L
        while (start < total) {
            val end = minOf(start + CHUNK_BYTES - 1L, total - 1L)
            ranges.add(start..end)
            start = end + 1L
        }

        RandomAccessFile(targetFile, "rw").use { raf ->
            raf.setLength(total)
            val nextIdx = AtomicInteger(0)
            val downloadedBytes = AtomicLong(0L)
            val lastPct = AtomicInteger(-1)
            val backoffs = longArrayOf(300L, 700L, 1_400L)

            val workerCount = minOf(PARALLEL_WORKERS, ranges.size)
            val jobs = (0 until workerCount).map {
                async(Dispatchers.IO) {
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val idx = nextIdx.getAndIncrement()
                        if (idx >= ranges.size) break
                        val range = ranges[idx]

                        var attempt = 0
                        var useQueryRange = false
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            try {
                                val url = if (useQueryRange) {
                                    appendRangeParam(resolved.streamUrl, range.first, range.last)
                                } else {
                                    resolved.streamUrl
                                }
                                val reqBuilder = Request.Builder().url(url)
                                resolved.headers.forEach { (k, v) -> reqBuilder.header(k, v) }
                                if (!useQueryRange) {
                                    reqBuilder.header("Range", "bytes=${range.first}-${range.last}")
                                }
                                if (attempt > 0) reqBuilder.header("Connection", "close")

                                client.newCall(reqBuilder.build()).execute().use { resp ->
                                    if (resp.code == 403 && !useQueryRange) {
                                        useQueryRange = true
                                        throw IOException("Retry with query range")
                                    }
                                    if (resp.code == 403 || resp.code == 404 || resp.code == 410) {
                                        throw HttpStatusException(resp.code, "HTTP ${resp.code}")
                                    }
                                    if (resp.code != 206) {
                                        throw IOException("Server did not honor range (${resp.code})")
                                    }
                                    val expectedLen = (range.last - range.first + 1L)
                                    val body = resp.body ?: throw IOException("Empty chunk")
                                    val chunkOut = ByteArrayOutputStream(expectedLen.toInt())
                                    body.byteStream().use { input ->
                                        while (true) {
                                            currentCoroutineContext().ensureActive()
                                            val read = input.read(buf)
                                            if (read == -1) break
                                            chunkOut.write(buf, 0, read)
                                            val totalDone = downloadedBytes.addAndGet(read.toLong())
                                            val pct = ((totalDone * 100L) / total).toInt().coerceIn(0, 100)
                                            val prev = lastPct.get()
                                            if (pct > prev && lastPct.compareAndSet(prev, pct)) {
                                                onProgress(pct)
                                            }
                                        }
                                    }
                                    val bytes = chunkOut.toByteArray()
                                    if (bytes.size.toLong() != expectedLen) {
                                        throw IOException("Incomplete chunk (${bytes.size}/$expectedLen)")
                                    }
                                    synchronized(raf) {
                                        raf.seek(range.first)
                                        raf.write(bytes)
                                    }
                                }
                                break
                            } catch (e: HttpStatusException) {
                                throw e
                            } catch (e: IOException) {
                                if (attempt >= backoffs.size) throw e
                                delay(backoffs[attempt])
                                attempt++
                            }
                        }
                    }
                }
            }
            jobs.awaitAll()
        }
    }

    private suspend fun downloadResumable(
        resolved: ResolvedAudio,
        targetFile: File,
        onProgress: (Int) -> Unit
    ) {
        val total = resolved.contentLength
        val useChunks = resolved.streamUrl.contains("googlevideo.com", ignoreCase = true)
        val backoffs = longArrayOf(350L, 800L, 1_500L, 2_500L)

        var downloaded = 0L
        var useQueryRange = false

        FileOutputStream(targetFile).use { output ->
            if (!useChunks || total <= 0L) {
                var attempt = 0
                while (true) {
                    currentCoroutineContext().ensureActive()
                    try {
                        val reqBuilder = Request.Builder().url(resolved.streamUrl)
                        resolved.headers.forEach { (k, v) -> reqBuilder.header(k, v) }
                        if (downloaded > 0L) {
                            reqBuilder.header("Range", "bytes=$downloaded-")
                        }
                        if (attempt > 0) reqBuilder.header("Connection", "close")

                        client.newCall(reqBuilder.build()).execute().use { resp ->
                            if (resp.code == 403 || resp.code == 404 || resp.code == 410) {
                                throw HttpStatusException(resp.code, "HTTP ${resp.code}")
                            }
                            if (!resp.isSuccessful) {
                                throw IOException("HTTP ${resp.code}")
                            }
                            val body = resp.body ?: throw IOException("Empty response")
                            val contentLen = body.contentLength().let {
                                if (it > 0L) downloaded + it else total
                            }
                            body.byteStream().use { input ->
                                val buf = ByteArray(32 * 1024)
                                var lastPct = -1
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val read = input.read(buf)
                                    if (read == -1) break
                                    output.write(buf, 0, read)
                                    downloaded += read
                                    if (contentLen > 0L) {
                                        val pct = ((downloaded * 100L) / contentLen).toInt().coerceIn(0, 100)
                                        if (pct != lastPct) {
                                            lastPct = pct
                                            onProgress(pct)
                                        }
                                    }
                                }
                            }
                        }
                        output.flush()
                        return
                    } catch (e: HttpStatusException) {
                        throw e
                    } catch (e: IOException) {
                        if (attempt >= backoffs.size) throw e
                        delay(backoffs[attempt])
                        attempt++
                    }
                }
            }

            var lastPct = -1
            while (downloaded < total) {
                currentCoroutineContext().ensureActive()
                val end = minOf(downloaded + CHUNK_BYTES - 1L, total - 1L)
                var attempt = 0
                var chunkDone = false

                while (!chunkDone) {
                    currentCoroutineContext().ensureActive()
                    try {
                        val url = if (useQueryRange) {
                            appendRangeParam(resolved.streamUrl, downloaded, end)
                        } else {
                            resolved.streamUrl
                        }
                        val reqBuilder = Request.Builder().url(url)
                        resolved.headers.forEach { (k, v) -> reqBuilder.header(k, v) }
                        if (!useQueryRange) {
                            reqBuilder.header("Range", "bytes=$downloaded-$end")
                        }
                        if (attempt > 0) reqBuilder.header("Connection", "close")

                        client.newCall(reqBuilder.build()).execute().use { resp ->
                            if (resp.code == 403 && !useQueryRange) {
                                useQueryRange = true
                                throw IOException("Retry with query range")
                            }
                            if (resp.code == 403 || resp.code == 404 || resp.code == 410) {
                                throw HttpStatusException(resp.code, "HTTP ${resp.code}")
                            }
                            if (!resp.isSuccessful) {
                                throw IOException("HTTP ${resp.code}")
                            }
                            val body = resp.body ?: throw IOException("Empty chunk")
                            body.byteStream().use { input ->
                                val buf = ByteArray(32 * 1024)
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val read = input.read(buf)
                                    if (read == -1) break
                                    output.write(buf, 0, read)
                                    downloaded += read
                                    val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                    if (pct != lastPct) {
                                        lastPct = pct
                                        onProgress(pct)
                                    }
                                }
                            }
                        }
                        chunkDone = true
                    } catch (e: HttpStatusException) {
                        throw e
                    } catch (e: IOException) {
                        if (attempt >= backoffs.size) throw e
                        delay(backoffs[attempt])
                        attempt++
                    }
                }
            }
            output.flush()
        }
    }

    private fun hasId3v2Header(file: File): Boolean {
        if (file.length() < 3L) return false
        return runCatching {
            FileInputStream(file).use { input ->
                val b = ByteArray(3)
                input.read(b) == 3 &&
                    b[0] == 'I'.code.toByte() &&
                    b[1] == 'D'.code.toByte() &&
                    b[2] == '3'.code.toByte()
            }
        }.getOrDefault(false)
    }

    private fun prependId3v2WithCover(
        src: File,
        dest: File,
        title: String,
        artist: String,
        coverJpeg: ByteArray?
    ) {
        val frames = ByteArrayOutputStream()
        if (title.isNotBlank()) writeTextFrame(frames, "TIT2", title)
        if (artist.isNotBlank()) writeTextFrame(frames, "TPE1", artist)
        if (coverJpeg != null && coverJpeg.isNotEmpty()) {
            writeApicFrame(frames, coverJpeg)
        }
        val frameBytes = frames.toByteArray()
        val size = frameBytes.size

        FileOutputStream(dest).use { out ->
            if (size > 0) {
                out.write(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0))
                out.write(
                    byteArrayOf(
                        ((size shr 21) and 0x7F).toByte(),
                        ((size shr 14) and 0x7F).toByte(),
                        ((size shr 7) and 0x7F).toByte(),
                        (size and 0x7F).toByte()
                    )
                )
                out.write(frameBytes)
            }
            FileInputStream(src).use { input -> input.copyTo(out, 64 * 1024) }
        }
    }

    private fun writeTextFrame(out: ByteArrayOutputStream, id: String, value: String) {
        val text = value.toByteArray(Charsets.UTF_8)
        val payloadLen = 1 + text.size
        out.write(id.toByteArray(Charsets.US_ASCII))
        out.write(intToBigEndian(payloadLen))
        out.write(0); out.write(0)
        out.write(3) // UTF-8
        out.write(text)
    }

    private fun writeApicFrame(out: ByteArrayOutputStream, jpeg: ByteArray) {
        val mime = "image/jpeg".toByteArray(Charsets.US_ASCII)
        // encoding(1) + mime + null(1) + picType(1: front cover=3) + desc null(1) + image bytes
        val payloadLen = 1 + mime.size + 1 + 1 + 1 + jpeg.size
        out.write("APIC".toByteArray(Charsets.US_ASCII))
        out.write(intToBigEndian(payloadLen))
        out.write(0); out.write(0)
        out.write(0) // ISO-8859-1 header fields
        out.write(mime)
        out.write(0)
        out.write(3) // Cover (front)
        out.write(0) // Empty description
        out.write(jpeg)
    }

    private fun intToBigEndian(v: Int): ByteArray = byteArrayOf(
        ((v shr 24) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(),
        ((v shr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte()
    )

    private fun saveMp3ToDestination(
        mp3File: File,
        displayName: String,
        resolved: ResolvedAudio,
        customTreeUri: String?
    ): Uri {
        if (!customTreeUri.isNullOrBlank()) {
            val treeUri = Uri.parse(customTreeUri)
            val canWrite = context.contentResolver.persistedUriPermissions.any {
                it.uri == treeUri && it.isWritePermission
            }
            if (canWrite) {
                runCatching {
                    val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                    val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
                    val targetUri = DocumentsContract.createDocument(
                        context.contentResolver,
                        parentDocUri,
                        "audio/mpeg",
                        displayName
                    ) ?: throw IOException("Cannot create document")
                    context.contentResolver.openOutputStream(targetUri)?.use { out ->
                        FileInputStream(mp3File).use { input -> input.copyTo(out, 64 * 1024) }
                    } ?: throw IOException("Cannot write document")
                    return targetUri
                }
            }
        }

        val resolver = context.contentResolver
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Audio.Media.TITLE, resolved.title)
            if (resolved.artist.isNotBlank()) {
                put(MediaStore.Audio.Media.ARTIST, resolved.artist)
            }
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
            put(MediaStore.Audio.Media.IS_MUSIC, 1)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Riff")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
        }

        val inserted = resolver.insert(collection, values)
            ?: throw IOException("Could not save MP3 to ${AudioLibraryScanner.DEFAULT_FOLDER_PATH}")

        try {
            resolver.openOutputStream(inserted)?.use { out ->
                FileInputStream(mp3File).use { input -> input.copyTo(out, 64 * 1024) }
            } ?: throw IOException("Failed to open output stream")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val complete = ContentValues().apply {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                }
                resolver.update(inserted, complete, null, null)
            }
            return inserted
        } catch (t: Throwable) {
            runCatching { resolver.delete(inserted, null, null) }
            throw t
        }
    }

    private fun appendRangeParam(url: String, start: Long, end: Long): String {
        val separator = if (url.contains('?')) '&' else '?'
        return "$url${separator}range=$start-$end"
    }

    companion object {
        private const val CHUNK_BYTES = 1024L * 1024L
        private const val PARALLEL_MIN_BYTES = 1536L * 1024L
        private const val PARALLEL_WORKERS = 3
    }
}
