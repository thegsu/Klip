package com.example.model

enum class DownloadMode(val storageKey: String, val displayName: String) {
    VIDEO("video", "Video"),
    AUDIO("audio", "Audio");

    companion object {
        fun fromKey(key: String?): DownloadMode =
            entries.firstOrNull { it.storageKey.equals(key, ignoreCase = true) } ?: VIDEO
    }
}

enum class DownloadStatus(val storageKey: String) {
    QUEUED("queued"),
    DOWNLOADING("downloading"),
    COMPLETED("completed"),
    FAILED("failed"),
    CANCELLED("cancelled");

    companion object {
        fun fromKey(key: String?): DownloadStatus =
            entries.firstOrNull { it.storageKey.equals(key, ignoreCase = true) } ?: FAILED
    }
}

enum class ResolutionSource {
    DIRECT,
    CUSTOM_SERVER
}

data class MediaFormatOption(
    val id: String,
    val label: String,
    val sublabel: String,
    val qualityValue: String,
    val mimeType: String,
    val extension: String,
    val bitrateKbps: Int? = null,
    val contentLengthBytes: Long? = null,
    val directUrl: String? = null,
    val source: ResolutionSource = ResolutionSource.DIRECT,
    val isAudioOnly: Boolean = false,
    val isVideoOnlyWarning: Boolean = false
)

data class ResolvedVideo(
    val videoId: String,
    val originalUrl: String,
    val canonicalUrl: String,
    val title: String,
    val channel: String,
    val durationSeconds: Long? = null,
    val thumbnailUrl: String,
    val videoOptions: List<MediaFormatOption>,
    val audioOptions: List<MediaFormatOption>,
    val extractionNote: String? = null,
    val source: ResolutionSource = ResolutionSource.DIRECT
)

data class UserPreferences(
    val defaultMode: DownloadMode = DownloadMode.VIDEO,
    val defaultVideoQuality: String = "720",
    val defaultAudioQuality: String = "192",
    val customServerUrl: String = ""
)

fun formatDuration(seconds: Long?): String {
    if (seconds == null || seconds <= 0L) return ""
    val hrs = seconds / 3600
    val mins = (seconds % 3600) / 60
    val secs = seconds % 60
    return if (hrs > 0) {
        String.format("%d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format("%d:%02d", mins, secs)
    }
}

fun formatBytes(bytes: Long?): String {
    if (bytes == null || bytes <= 0L) return ""
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format("%.1f GB", bytes / gb)
        bytes >= mb -> String.format("%.1f MB", bytes / mb)
        bytes >= kb -> String.format("%.0f KB", bytes / kb)
        else -> "$bytes B"
    }
}

fun formatSpeed(bytesPerSecond: Long): String {
    if (bytesPerSecond <= 0L) return ""
    val mb = 1024.0 * 1024.0
    return when {
        bytesPerSecond >= mb -> String.format("%.1f MB/s", bytesPerSecond / mb)
        bytesPerSecond >= 1024.0 -> String.format("%.0f KB/s", bytesPerSecond / 1024.0)
        else -> "$bytesPerSecond B/s"
    }
}
