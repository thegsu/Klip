package com.example.data

import android.content.Context
import com.example.data.download.MediaDownloader
import com.example.data.local.DownloadDao
import com.example.data.local.DownloadEntity
import com.example.data.network.MediaResolver
import com.example.model.DownloadStatus
import com.example.model.MediaFormatOption
import com.example.model.ResolvedVideo
import kotlinx.coroutines.flow.Flow

class DownloadRepository(
    private val context: Context,
    private val downloadDao: DownloadDao,
    val resolver: MediaResolver = MediaResolver(),
    val downloader: MediaDownloader = MediaDownloader(context)
) {
    val allDownloads: Flow<List<DownloadEntity>> = downloadDao.observeAll()

    suspend fun markStaleActiveDownloads() {
        downloadDao.markInterruptedDownloadsCancelled()
    }

    suspend fun createQueuedDownload(
        video: ResolvedVideo,
        modeKey: String,
        option: MediaFormatOption
    ): Long {
        val entity = DownloadEntity(
            videoId = video.videoId,
            sourceUrl = video.canonicalUrl,
            title = video.title,
            channel = video.channel,
            thumbnailUrl = video.thumbnailUrl,
            mode = modeKey,
            qualityLabel = option.label,
            formatExt = option.extension,
            mimeType = option.mimeType,
            status = DownloadStatus.QUEUED.storageKey,
            totalBytes = option.contentLengthBytes ?: 0L
        )
        return downloadDao.insert(entity)
    }

    suspend fun getById(id: Long): DownloadEntity? = downloadDao.getById(id)

    suspend fun updateProgress(
        id: Long,
        status: DownloadStatus,
        progressPercent: Int,
        downloadedBytes: Long,
        totalBytes: Long,
        errorMessage: String? = null
    ) {
        downloadDao.updateProgress(
            id = id,
            status = status.storageKey,
            progressPercent = progressPercent.coerceIn(0, 100),
            downloadedBytes = downloadedBytes,
            totalBytes = totalBytes,
            errorMessage = errorMessage
        )
    }

    suspend fun markCompleted(id: Long, fileUri: String, fileName: String, fileSize: Long) {
        downloadDao.markCompleted(
            id = id,
            status = DownloadStatus.COMPLETED.storageKey,
            fileUri = fileUri,
            fileName = fileName,
            fileSize = fileSize
        )
    }

    suspend fun deleteDownload(entity: DownloadEntity, deleteLocalFile: Boolean = true) {
        downloader.cancel(entity.id)
        if (deleteLocalFile && !entity.fileUri.isNullOrBlank()) {
            MediaDownloader.deleteMediaFile(context, entity.fileUri)
        }
        downloadDao.deleteById(entity.id)
    }

    suspend fun clearCompleted() {
        downloadDao.deleteCompleted()
    }
}
