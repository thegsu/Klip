package com.example.model

import androidx.compose.runtime.Immutable

enum class AppTab {
    SONGS,
    DOWNLOAD
}

enum class RepeatModeState {
    OFF,
    ALL,
    ONE
}

enum class SortOrder {
    RECENT,
    TITLE,
    DURATION
}

enum class DownloadStatus {
    IDLE,
    FETCHING,
    READY,
    DOWNLOADING,
    ENCODING,
    SAVED,
    FAILED,
    CANCELLED
}

@Immutable
data class PlaybackProgress(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L
)

@Immutable
data class AudioTrack(
    val id: String,
    val uri: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val dateAddedSec: Long,
    val sizeBytes: Long,
    val mimeType: String? = null
)

@Immutable
data class DownloadPreview(
    val videoId: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val thumbnailUrl: String? = null,
    val isServerMp3: Boolean = false
)

@Immutable
data class DownloadHistoryItem(
    val id: String,
    val title: String,
    val artist: String,
    val uri: String,
    val thumbnailUrl: String? = null,
    val bitrateKbps: Int = 192,
    val timestampMs: Long = 0L
)

@Immutable
data class DownloadUiState(
    val linkInput: String = "",
    val status: DownloadStatus = DownloadStatus.IDLE,
    val preview: DownloadPreview? = null,
    val selectedBitrateKbps: Int = 192,
    val progressPercent: Int = 0,
    val errorMessage: String? = null,
    val lastSavedUri: String? = null,
    val lastSavedTitle: String? = null,
    val history: List<DownloadHistoryItem> = emptyList()
)

@Immutable
data class PlayerUiState(
    val activeTab: AppTab = AppTab.SONGS,
    val tracks: List<AudioTrack> = emptyList(),
    val filteredTracks: List<AudioTrack> = emptyList(),
    val isScanning: Boolean = false,
    val folderDisplayPath: String = "Music/Riff",
    val isCustomFolder: Boolean = false,
    val folderError: String? = null,
    val searchQuery: String = "",
    val isSearchVisible: Boolean = false,
    val sortOrder: SortOrder = SortOrder.RECENT,
    val customServerUrl: String = "",
    val currentTrackId: String? = null,
    val currentTrackIndex: Int = -1,
    val isPlaying: Boolean = false,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatModeState = RepeatModeState.OFF,
    val isNowPlayingExpanded: Boolean = false,
    val isSettingsOpen: Boolean = false,
    val download: DownloadUiState = DownloadUiState()
) {
    val currentTrack: AudioTrack?
        get() = currentTrackId?.let { id -> tracks.firstOrNull { it.id == id } }
}
