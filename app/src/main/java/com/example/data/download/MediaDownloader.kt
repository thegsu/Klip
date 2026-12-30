package com.example.data.download

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.net.toUri
import com.example.data.network.YouTubeLinkParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class MediaDownloader(
    private val context: Context,
    private val httpClient: OkHttpClient = defaultDownloadClient()
) {

    data class ProgressUpdate(
        val bytesDownloaded: Long,
        val totalBytes: Long,
        val speedBytesPerSecond: Long
    )

    data class DownloadOutput(
        val contentUri: String,
        val fileName: String,
        val fileSizeBytes: Long
    )

    private val activeCalls = ConcurrentHashMap<Long, Call>()

    fun cancel(recordId: Long) {
        activeCalls.remove(recordId)?.cancel()
    }

    suspend fun download(
        recordId: Long,
        streamUrl: String,
        rawTitle: String,
        extension: String,
        mimeType: String,
        onProgress: suspend (ProgressUpdate) -> Unit
    ): Result<DownloadOutput> = withContext(Dispatchers.IO) {
        if (!YouTubeLinkParser.isSafeHttpsMediaUrl(streamUrl)) {
            return@withContext Result.failure(IOException("Invalid HTTPS media URL."))
        }

        val safeBase = YouTubeLinkParser.sanitizeFileName(rawTitle, "klip_media")
        val cleanExt = extension.lowercase().filter { it.isLetterOrDigit() }.ifBlank { "mp4" }
        val fileName = "${safeBase}_${System.currentTimeMillis() % 10000}.$cleanExt"

        var createdUri: Uri? = null
        var createdFile: File? = null

        val request = Request.Builder()
            .url(streamUrl)
            .header("User-Agent", USER_AGENT)
            .build()

        val call = httpClient.newCall(request)
        activeCalls[recordId] = call

        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IOException("Download failed (HTTP ${response.code}).")
                    )
                }

                val body = response.body ?: return@withContext Result.failure(
                    IOException("Empty response body.")
                )
                val totalBytes = body.contentLength()

                val outputStream: OutputStream
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                        put(MediaStore.Downloads.MIME_TYPE, mimeType)
                        put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Klip")
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = context.contentResolver.insert(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        values
                    ) ?: return@withContext Result.failure(IOException("Could not create destination file."))
                    createdUri = uri
                    outputStream = context.contentResolver.openOutputStream(uri)
                        ?: return@withContext Result.failure(IOException("Could not open destination stream."))
                } else {
                    val dir = File(
                        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
                        "Klip"
                    ).apply { mkdirs() }
                    val file = File(dir, fileName)
                    createdFile = file
                    createdUri = Uri.fromFile(file)
                    outputStream = FileOutputStream(file)
                }

                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var totalRead = 0L
                var lastReportTime = System.currentTimeMillis()
                var lastReportBytes = 0L

                body.byteStream().use { input ->
                    outputStream.use { out ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            out.write(buffer, 0, read)
                            totalRead += read

                            val now = System.currentTimeMillis()
                            val elapsedMs = now - lastReportTime
                            if (elapsedMs >= 250L) {
                                val deltaBytes = totalRead - lastReportBytes
                                val speed = if (elapsedMs > 0L) (deltaBytes * 1000L) / elapsedMs else 0L
                                onProgress(
                                    ProgressUpdate(
                                        bytesDownloaded = totalRead,
                                        totalBytes = totalBytes,
                                        speedBytesPerSecond = speed
                                    )
                                )
                                lastReportTime = now
                                lastReportBytes = totalRead
                            }
                        }
                        out.flush()
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && createdUri != null) {
                    val doneValues = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    context.contentResolver.update(createdUri!!, doneValues, null, null)
                }

                val finalSize = if (totalRead > 0L) totalRead else totalBytes.coerceAtLeast(0L)
                onProgress(ProgressUpdate(finalSize, finalSize, 0L))

                Result.success(
                    DownloadOutput(
                        contentUri = createdUri.toString(),
                        fileName = fileName,
                        fileSizeBytes = finalSize
                    )
                )
            }
        } catch (e: Exception) {
            cleanupPartial(createdUri, createdFile)
            Result.failure(e)
        } finally {
            activeCalls.remove(recordId)
        }
    }

    private fun cleanupPartial(uri: Uri?, file: File?) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri != null) {
                context.contentResolver.delete(uri, null, null)
            } else {
                file?.delete()
            }
        } catch (_: Exception) {
            // Best-effort cleanup
        }
    }

    companion object {
        private const val DEFAULT_BUFFER_SIZE = 16 * 1024
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

        fun defaultDownloadClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        fun openMedia(context: Context, uriString: String, mimeType: String): Boolean {
            return try {
                val uri = uriString.toUri()
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mimeType)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(Intent.createChooser(intent, "Open with"))
                true
            } catch (_: Exception) {
                false
            }
        }

        fun shareMedia(context: Context, uriString: String, mimeType: String, title: String): Boolean {
            return try {
                val uri = uriString.toUri()
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = mimeType
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_TITLE, title)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(intent, "Share media"))
                true
            } catch (_: Exception) {
                false
            }
        }

        fun deleteMediaFile(context: Context, uriString: String?) {
            if (uriString.isNullOrBlank()) return
            try {
                val uri = uriString.toUri()
                if (uri.scheme == "content") {
                    context.contentResolver.delete(uri, null, null)
                } else if (uri.scheme == "file" && uri.path != null) {
                    File(uri.path!!).delete()
                }
            } catch (_: Exception) {
                // Ignore if already removed by user externally
            }
        }
    }
}
