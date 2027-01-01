package com.example.data

import android.content.ContentUris
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.example.model.AudioTrack
import com.example.model.SortOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

class AudioLibraryScanner(private val context: Context) {

    suspend fun scanDefaultFolder(sortOrder: SortOrder): List<AudioTrack> =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
            } else {
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            }

            val projection = buildList {
                add(MediaStore.Audio.Media._ID)
                add(MediaStore.Audio.Media.DISPLAY_NAME)
                add(MediaStore.Audio.Media.TITLE)
                add(MediaStore.Audio.Media.ARTIST)
                add(MediaStore.Audio.Media.DURATION)
                add(MediaStore.Audio.Media.DATE_ADDED)
                add(MediaStore.Audio.Media.SIZE)
                add(MediaStore.Audio.Media.MIME_TYPE)
            }.toTypedArray()

            val selection: String
            val selectionArgs: Array<String>
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                selection = "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?"
                selectionArgs = arrayOf("%$DEFAULT_FOLDER_PATH%")
            } else {
                @Suppress("DEPRECATION")
                selection = "${MediaStore.Audio.Media.DATA} LIKE ?"
                selectionArgs = arrayOf("%/$DEFAULT_FOLDER_PATH/%")
            }

            val results = ArrayList<AudioTrack>()
            runCatching {
                resolver.query(
                    collection,
                    projection,
                    selection,
                    selectionArgs,
                    "${MediaStore.Audio.Media.DATE_ADDED} DESC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                    val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                    val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                    val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                    val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                    val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)

                    while (cursor.moveToNext()) {
                        val mediaId = cursor.getLong(idCol)
                        val displayName = cursor.getString(nameCol).orEmpty()
                        val mimeType = cursor.getString(mimeCol)
                        if (!isAudioFile(displayName, mimeType)) continue

                        val rawTitle = cursor.getString(titleCol).orEmpty()
                        val rawArtist = cursor.getString(artistCol).orEmpty()
                        val durationMs = cursor.getLong(durationCol).coerceAtLeast(0L)
                        val dateAdded = cursor.getLong(dateCol).coerceAtLeast(0L)
                        val size = cursor.getLong(sizeCol).coerceAtLeast(0L)
                        val uri = ContentUris.withAppendedId(collection, mediaId)

                        results.add(
                            AudioTrack(
                                id = uri.toString(),
                                uri = uri.toString(),
                                title = resolveTrackTitle(rawTitle, displayName),
                                artist = cleanArtist(rawArtist),
                                durationMs = durationMs,
                                dateAddedSec = dateAdded,
                                sizeBytes = size,
                                mimeType = mimeType
                            )
                        )
                    }
                }
            }
            sortTracks(results, sortOrder)
        }

    fun hasPersistedReadPermission(treeUriString: String): Boolean {
        val target = runCatching { Uri.parse(treeUriString) }.getOrNull() ?: return false
        return context.contentResolver.persistedUriPermissions.any {
            it.uri == target && it.isReadPermission
        }
    }

    suspend fun scanTreeFolder(
        treeUriString: String,
        sortOrder: SortOrder
    ): List<AudioTrack> = withContext(Dispatchers.IO) {
        val treeUri = Uri.parse(treeUriString)
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val resolver = context.contentResolver
        val results = ArrayList<AudioTrack>()
        val queue = ArrayDeque<Pair<String, Int>>()
        queue.add(rootDocId to 0)

        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE
        )

        while (queue.isNotEmpty() && results.size < MAX_SCAN_TRACKS) {
            val (docId, depth) = queue.removeFirst()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            runCatching {
                resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val modCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    val sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)

                    while (cursor.moveToNext() && results.size < MAX_SCAN_TRACKS) {
                        val childId = if (idCol >= 0) cursor.getString(idCol) else null
                        if (childId.isNullOrBlank()) continue
                        val displayName = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else ""
                        if (displayName.startsWith(".")) continue
                        val mimeType = if (mimeCol >= 0) cursor.getString(mimeCol) else null

                        if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (depth < MAX_SCAN_DEPTH) {
                                queue.addLast(childId to depth + 1)
                            }
                            continue
                        }

                        if (!isAudioFile(displayName, mimeType)) continue

                        val lastModifiedMs = if (modCol >= 0 && !cursor.isNull(modCol)) {
                            cursor.getLong(modCol).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                        val sizeBytes = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) {
                            cursor.getLong(sizeCol).coerceAtLeast(0L)
                        } else {
                            0L
                        }
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)

                        results.add(
                            AudioTrack(
                                id = docUri.toString(),
                                uri = docUri.toString(),
                                title = resolveTrackTitle("", displayName),
                                artist = "",
                                durationMs = 0L,
                                dateAddedSec = lastModifiedMs / 1000L,
                                sizeBytes = sizeBytes,
                                mimeType = mimeType
                            )
                        )
                    }
                }
            }
        }

        sortTracks(results, sortOrder)
    }

    suspend fun readTrackMetadata(uriString: String): TrackMetadata? = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, Uri.parse(uriString))
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.let { cleanArtist(it) }
                ?.takeIf { it.isNotBlank() }
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: 0L
            TrackMetadata(title = title, artist = artist, durationMs = durationMs)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    data class TrackMetadata(
        val title: String?,
        val artist: String?,
        val durationMs: Long
    )

    companion object {
        const val DEFAULT_FOLDER_PATH = "Music/Riff"
        private const val MAX_SCAN_DEPTH = 3
        private const val MAX_SCAN_TRACKS = 2000

        private val AUDIO_EXTENSIONS = setOf(
            "mp3", "m4a", "flac", "wav", "ogg", "aac", "opus", "wma"
        )

        fun buildInitialMusicUri(): Uri {
            val encodedPath = Uri.encode("primary:$DEFAULT_FOLDER_PATH")
            return Uri.parse("content://com.android.externalstorage.documents/document/$encodedPath")
        }

        fun buildDisplayPathFromTreeUri(treeUriString: String): String {
            return runCatching {
                val uri = Uri.parse(treeUriString)
                val docId = DocumentsContract.getTreeDocumentId(uri)
                val normalized = docId.replace('\\', '/')
                val afterColon = normalized.substringAfter(':', normalized).trim('/')
                afterColon.ifBlank { DEFAULT_FOLDER_PATH }
            }.getOrDefault(DEFAULT_FOLDER_PATH)
        }

        fun urisMatch(a: String?, b: String?): Boolean {
            if (a.isNullOrBlank() || b.isNullOrBlank()) return false
            return ArtworkCache.canonicalUriKey(a) == ArtworkCache.canonicalUriKey(b)
        }

        fun isAudioFile(displayName: String, mimeType: String?): Boolean {
            if (mimeType != null && mimeType.startsWith("audio/", ignoreCase = true)) {
                return true
            }
            val ext = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return ext in AUDIO_EXTENSIONS
        }

        fun resolveTrackTitle(rawTitle: String, displayName: String): String {
            val trimmedTitle = rawTitle.trim()
            if (trimmedTitle.isNotEmpty() && !trimmedTitle.equals("<unknown>", ignoreCase = true)) {
                return trimmedTitle
            }
            val baseName = displayName
                .substringAfterLast('/')
                .substringBeforeLast('.')
                .replace('_', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
            return baseName.ifEmpty { "Track" }
        }

        fun cleanArtist(rawArtist: String): String {
            val trimmed = rawArtist.trim()
            return if (trimmed.equals("<unknown>", ignoreCase = true)) "" else trimmed
        }

        fun sortTracks(tracks: List<AudioTrack>, sortOrder: SortOrder): List<AudioTrack> {
            return when (sortOrder) {
                SortOrder.RECENT -> tracks.sortedByDescending { it.dateAddedSec }
                SortOrder.TITLE -> tracks.sortedBy { it.title.lowercase(Locale.ROOT) }
                SortOrder.DURATION -> tracks.sortedByDescending { it.durationMs }
            }
        }

        fun formatDuration(durationMs: Long): String {
            if (durationMs <= 0L) return "0:00"
            val totalSeconds = durationMs / 1000L
            val hours = totalSeconds / 3600L
            val minutes = (totalSeconds % 3600L) / 60L
            val seconds = totalSeconds % 60L
            return if (hours > 0L) {
                String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format(Locale.US, "%d:%02d", minutes, seconds)
            }
        }
    }
}
