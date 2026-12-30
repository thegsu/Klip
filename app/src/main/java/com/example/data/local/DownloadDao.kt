package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DownloadEntity>>

    @Query("SELECT * FROM downloads WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): DownloadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: DownloadEntity): Long

    @Query(
        """
        UPDATE downloads
        SET status = :status,
            progressPercent = :progressPercent,
            downloadedBytes = :downloadedBytes,
            totalBytes = :totalBytes,
            errorMessage = :errorMessage
        WHERE id = :id
        """
    )
    suspend fun updateProgress(
        id: Long,
        status: String,
        progressPercent: Int,
        downloadedBytes: Long,
        totalBytes: Long,
        errorMessage: String? = null
    )

    @Query(
        """
        UPDATE downloads
        SET status = :status,
            progressPercent = 100,
            downloadedBytes = :fileSize,
            totalBytes = :fileSize,
            fileUri = :fileUri,
            fileName = :fileName,
            errorMessage = NULL
        WHERE id = :id
        """
    )
    suspend fun markCompleted(
        id: Long,
        status: String,
        fileUri: String,
        fileName: String,
        fileSize: Long
    )

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM downloads WHERE status = 'completed'")
    suspend fun deleteCompleted()

    @Query("UPDATE downloads SET status = 'cancelled', errorMessage = 'Interrupted' WHERE status IN ('queued', 'downloading')")
    suspend fun markInterruptedDownloadsCancelled()
}
