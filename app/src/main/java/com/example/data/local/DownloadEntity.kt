package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val videoId: String,
    val sourceUrl: String,
    val title: String,
    val channel: String,
    val thumbnailUrl: String,
    val mode: String, // "video" or "audio"
    val qualityLabel: String, // e.g. "720p", "192 kbps"
    val formatExt: String, // "mp4", "mp3", "m4a", "webm"
    val mimeType: String,
    val status: String, // "queued", "downloading", "completed", "failed", "cancelled"
    val progressPercent: Int = 0,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val fileUri: String? = null,
    val fileName: String? = null,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)
