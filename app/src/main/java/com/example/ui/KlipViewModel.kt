package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.DownloadRepository
import com.example.data.download.MediaDownloader
import com.example.data.local.DownloadEntity
import com.example.data.local.KlipDatabase
import com.example.data.local.PreferencesRepository
import com.example.data.network.MediaResolver
import com.example.data.network.YouTubeLinkParser
import com.example.model.DownloadMode
import com.example.model.DownloadStatus
import com.example.model.MediaFormatOption
import com.example.model.ResolutionSource
import com.example.model.ResolvedVideo
import com.example.model.UserPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class LibraryFilter { ALL, VIDEO, AUDIO }

sealed interface LookupState {
    data object Idle : LookupState
    data object Loading : LookupState
    data class Ready(val video: ResolvedVideo) : LookupState
    data class Error(val message: String) : LookupState
}

data class ActiveTransferInfo(
    val recordId: Long,
    val videoId: String,
    val progressPercent: Int,
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val speedBytesPerSecond: Long
)

data class KlipUiState(
    val linkInput: String = "",
    val lookupState: LookupState = LookupState.Idle,
    val selectedMode: DownloadMode = DownloadMode.VIDEO,
    val selectedFormatId: String? = null,
    val libraryFilter: LibraryFilter = LibraryFilter.ALL,
    val activeTransfers: Map<Long, ActiveTransferInfo> = emptyMap(),
    val showSettingsSheet: Boolean = false,
    val snackbarMessage: String? = null
)

class KlipViewModel(application: Application) : AndroidViewModel(application) {

    private val database = KlipDatabase.getInstance(application)
    private val repository = DownloadRepository(application, database.downloadDao())
    private val preferencesRepository = PreferencesRepository(application)

    private val _uiState = MutableStateFlow(KlipUiState())
    val uiState: StateFlow<KlipUiState> = _uiState.asStateFlow()

    val downloads: StateFlow<List<DownloadEntity>> = repository.allDownloads
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    val preferences: StateFlow<UserPreferences> = preferencesRepository.preferencesFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = UserPreferences()
        )

    private val downloadJobs = mutableMapOf<Long, Job>()
    private var lastHandledSharedText: String? = null

    init {
        viewModelScope.launch {
            repository.markStaleActiveDownloads()
        }
        viewModelScope.launch {
            preferences.collect { prefs ->
                if (_uiState.value.lookupState is LookupState.Idle) {
                    _uiState.update { it.copy(selectedMode = prefs.defaultMode) }
                }
            }
        }
    }

    fun onLinkInputChanged(newValue: String) {
        _uiState.update { state ->
            val resetLookup = if (newValue.isBlank()) LookupState.Idle else state.lookupState
            state.copy(linkInput = newValue, lookupState = resetLookup)
        }
    }

    fun handleIncomingShareText(sharedText: String?) {
        if (sharedText.isNullOrBlank() || sharedText == lastHandledSharedText) return
        lastHandledSharedText = sharedText
        val extracted = YouTubeLinkParser.extractFirstUrl(sharedText)
        if (extracted.isNotBlank()) {
            _uiState.update { it.copy(linkInput = extracted) }
            if (YouTubeLinkParser.parse(extracted) != null) {
                fetchLink(extracted)
            }
        }
    }

    fun clearLink() {
        _uiState.update {
            it.copy(
                linkInput = "",
                lookupState = LookupState.Idle,
                selectedFormatId = null
            )
        }
    }

    fun pasteAndFetch(clipboardText: String?) {
        val cleaned = clipboardText?.trim().orEmpty()
        if (cleaned.isEmpty()) {
            showSnackbar("Clipboard is empty")
            return
        }
        val url = YouTubeLinkParser.extractFirstUrl(cleaned)
        _uiState.update { it.copy(linkInput = url) }
        if (YouTubeLinkParser.parse(url) != null) {
            fetchLink(url)
        } else {
            _uiState.update {
                it.copy(lookupState = LookupState.Error("Clipboard link isn't a valid YouTube URL."))
            }
        }
    }

    fun fetchLink(overrideUrl: String? = null) {
        val raw = (overrideUrl ?: _uiState.value.linkInput).trim()
        if (raw.isEmpty()) {
            _uiState.update {
                it.copy(lookupState = LookupState.Error("Paste a YouTube video link first."))
            }
            return
        }

        if (YouTubeLinkParser.parse(raw) == null) {
            _uiState.update {
                it.copy(lookupState = LookupState.Error("Enter a valid YouTube video link."))
            }
            return
        }

        _uiState.update { it.copy(lookupState = LookupState.Loading, selectedFormatId = null) }

        viewModelScope.launch {
            val prefs = preferences.value
            when (val result = repository.resolver.resolve(raw, prefs.customServerUrl)) {
                is MediaResolver.ResolveResult.Success -> {
                    val video = result.video
                    val mode = chooseInitialMode(video, prefs.defaultMode)
                    val defaultOption = pickPreferredOption(video, mode, prefs)
                    _uiState.update {
                        it.copy(
                            lookupState = LookupState.Ready(video),
                            selectedMode = mode,
                            selectedFormatId = defaultOption?.id
                        )
                    }
                }
                is MediaResolver.ResolveResult.Error -> {
                    _uiState.update {
                        it.copy(lookupState = LookupState.Error(result.message))
                    }
                }
            }
        }
    }

    fun selectMode(mode: DownloadMode) {
        val ready = _uiState.value.lookupState as? LookupState.Ready
        val defaultOption = ready?.let { pickPreferredOption(it.video, mode, preferences.value) }
        _uiState.update {
            it.copy(
                selectedMode = mode,
                selectedFormatId = defaultOption?.id
            )
        }
    }

    fun selectFormat(formatId: String) {
        _uiState.update { it.copy(selectedFormatId = formatId) }
    }

    fun startSelectedDownload() {
        val ready = _uiState.value.lookupState as? LookupState.Ready ?: return
        val mode = _uiState.value.selectedMode
        val options = if (mode == DownloadMode.VIDEO) ready.video.videoOptions else ready.video.audioOptions
        val selected = options.firstOrNull { it.id == _uiState.value.selectedFormatId }
            ?: options.firstOrNull()
            ?: run {
                showSnackbar("No stream available. Add an HTTPS endpoint in Preferences.")
                openSettingsSheet()
                return
            }

        startDownloadInternal(ready.video, mode, selected)
    }

    private fun startDownloadInternal(
        video: ResolvedVideo,
        mode: DownloadMode,
        option: MediaFormatOption
    ) {
        viewModelScope.launch {
            val recordId = repository.createQueuedDownload(video, mode.storageKey, option)
            launchTransferJob(recordId, video, option)
        }
    }

    private fun launchTransferJob(
        recordId: Long,
        video: ResolvedVideo,
        option: MediaFormatOption
    ) {
        val job = viewModelScope.launch {
            _uiState.update { state ->
                state.copy(
                    activeTransfers = state.activeTransfers + (
                        recordId to ActiveTransferInfo(
                            recordId = recordId,
                            videoId = video.videoId,
                            progressPercent = 0,
                            bytesDownloaded = 0L,
                            totalBytes = option.contentLengthBytes ?: 0L,
                            speedBytesPerSecond = 0L
                        )
                    )
                )
            }

            try {
                repository.updateProgress(
                    id = recordId,
                    status = DownloadStatus.DOWNLOADING,
                    progressPercent = 0,
                    downloadedBytes = 0L,
                    totalBytes = option.contentLengthBytes ?: 0L
                )

                val streamResult = repository.resolver.resolveStreamUrlForDownload(
                    video = video,
                    option = option,
                    customServerUrl = preferences.value.customServerUrl
                )

                val resolvedStream = streamResult.getOrElse { err ->
                    repository.updateProgress(
                        id = recordId,
                        status = DownloadStatus.FAILED,
                        progressPercent = 0,
                        downloadedBytes = 0L,
                        totalBytes = 0L,
                        errorMessage = err.message ?: "Unable to resolve media stream."
                    )
                    showSnackbar(err.message ?: "Download failed")
                    return@launch
                }

                val targetTitle = resolvedStream.suggestedFileName
                    ?.substringBeforeLast('.')
                    ?.takeIf { it.isNotBlank() }
                    ?: video.title

                val downloadResult = repository.downloader.download(
                    recordId = recordId,
                    streamUrl = resolvedStream.url,
                    rawTitle = targetTitle,
                    extension = resolvedStream.extension,
                    mimeType = resolvedStream.mimeType,
                    onProgress = { progress ->
                        val pct = if (progress.totalBytes > 0L) {
                            ((progress.bytesDownloaded * 100L) / progress.totalBytes).toInt().coerceIn(0, 99)
                        } else {
                            0
                        }
                        _uiState.update { state ->
                            state.copy(
                                activeTransfers = state.activeTransfers + (
                                    recordId to ActiveTransferInfo(
                                        recordId = recordId,
                                        videoId = video.videoId,
                                        progressPercent = pct,
                                        bytesDownloaded = progress.bytesDownloaded,
                                        totalBytes = progress.totalBytes,
                                        speedBytesPerSecond = progress.speedBytesPerSecond
                                    )
                                )
                            )
                        }
                        repository.updateProgress(
                            id = recordId,
                            status = DownloadStatus.DOWNLOADING,
                            progressPercent = pct,
                            downloadedBytes = progress.bytesDownloaded,
                            totalBytes = progress.totalBytes
                        )
                    }
                )

                downloadResult.fold(
                    onSuccess = { out ->
                        repository.markCompleted(
                            id = recordId,
                            fileUri = out.contentUri,
                            fileName = out.fileName,
                            fileSize = out.fileSizeBytes
                        )
                        showSnackbar("Saved ${out.fileName}")
                    },
                    onFailure = { err ->
                        if (err is CancellationException || err.message?.contains("Canceled", true) == true) {
                            repository.updateProgress(
                                id = recordId,
                                status = DownloadStatus.CANCELLED,
                                progressPercent = 0,
                                downloadedBytes = 0L,
                                totalBytes = 0L,
                                errorMessage = "Cancelled"
                            )
                        } else {
                            repository.updateProgress(
                                id = recordId,
                                status = DownloadStatus.FAILED,
                                progressPercent = 0,
                                downloadedBytes = 0L,
                                totalBytes = 0L,
                                errorMessage = err.message ?: "Download failed."
                            )
                            showSnackbar(err.message ?: "Download failed")
                        }
                    }
                )
            } catch (_: CancellationException) {
                repository.updateProgress(
                    id = recordId,
                    status = DownloadStatus.CANCELLED,
                    progressPercent = 0,
                    downloadedBytes = 0L,
                    totalBytes = 0L,
                    errorMessage = "Cancelled"
                )
            } finally {
                downloadJobs.remove(recordId)
                _uiState.update { state ->
                    state.copy(activeTransfers = state.activeTransfers - recordId)
                }
            }
        }
        downloadJobs[recordId] = job
    }

    fun cancelDownload(recordId: Long) {
        repository.downloader.cancel(recordId)
        downloadJobs.remove(recordId)?.cancel()
    }

    fun retryDownload(entity: DownloadEntity) {
        viewModelScope.launch {
            repository.updateProgress(
                id = entity.id,
                status = DownloadStatus.QUEUED,
                progressPercent = 0,
                downloadedBytes = 0L,
                totalBytes = 0L
            )
            val result = repository.resolver.resolve(entity.sourceUrl, preferences.value.customServerUrl)
            if (result is MediaResolver.ResolveResult.Success) {
                val video = result.video
                val isAudio = entity.mode == DownloadMode.AUDIO.storageKey
                val pool = if (isAudio) video.audioOptions else video.videoOptions
                val match = pool.firstOrNull { it.label == entity.qualityLabel }
                    ?: pool.firstOrNull()
                if (match != null) {
                    launchTransferJob(entity.id, video, match)
                } else {
                    repository.updateProgress(
                        id = entity.id,
                        status = DownloadStatus.FAILED,
                        progressPercent = 0,
                        downloadedBytes = 0L,
                        totalBytes = 0L,
                        errorMessage = "Stream unavailable. Configure a custom HTTPS endpoint."
                    )
                }
            } else if (result is MediaResolver.ResolveResult.Error) {
                repository.updateProgress(
                    id = entity.id,
                    status = DownloadStatus.FAILED,
                    progressPercent = 0,
                    downloadedBytes = 0L,
                    totalBytes = 0L,
                    errorMessage = result.message
                )
            }
        }
    }

    fun deleteDownload(entity: DownloadEntity) {
        viewModelScope.launch {
            repository.deleteDownload(entity, deleteLocalFile = true)
            showSnackbar("Removed")
        }
    }

    fun clearCompletedDownloads() {
        viewModelScope.launch {
            repository.clearCompleted()
            showSnackbar("Cleared completed history")
        }
    }

    fun openDownload(entity: DownloadEntity) {
        val uri = entity.fileUri
        if (uri.isNullOrBlank()) {
            showSnackbar("File not available")
            return
        }
        val opened = MediaDownloader.openMedia(getApplication(), uri, entity.mimeType)
        if (!opened) {
            showSnackbar("No app found to open ${entity.formatExt.uppercase()} files")
        }
    }

    fun shareDownload(entity: DownloadEntity) {
        val uri = entity.fileUri
        if (uri.isNullOrBlank()) {
            showSnackbar("File not available")
            return
        }
        val shared = MediaDownloader.shareMedia(getApplication(), uri, entity.mimeType, entity.title)
        if (!shared) {
            showSnackbar("Unable to share file")
        }
    }

    fun setLibraryFilter(filter: LibraryFilter) {
        _uiState.update { it.copy(libraryFilter = filter) }
    }

    fun openSettingsSheet() {
        _uiState.update { it.copy(showSettingsSheet = true) }
    }

    fun closeSettingsSheet() {
        _uiState.update { it.copy(showSettingsSheet = false) }
    }

    fun savePreferences(
        defaultMode: DownloadMode,
        defaultVideoQuality: String,
        defaultAudioQuality: String,
        rawServerUrl: String
    ): String? {
        val validated = YouTubeLinkParser.validateCustomServerUrl(rawServerUrl)
            ?: return "Endpoint must be a valid https:// URL."

        viewModelScope.launch {
            preferencesRepository.savePreferences(
                defaultMode = defaultMode,
                defaultVideoQuality = defaultVideoQuality,
                defaultAudioQuality = defaultAudioQuality,
                customServerUrl = validated
            )
            _uiState.update { it.copy(showSettingsSheet = false) }
            showSnackbar("Preferences saved")

            // If a link is currently loaded, re-resolve immediately with the updated endpoint
            val current = _uiState.value.lookupState
            if (current is LookupState.Ready) {
                fetchLink(current.video.canonicalUrl)
            }
        }
        return null
    }

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    private fun showSnackbar(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    private fun chooseInitialMode(video: ResolvedVideo, preferred: DownloadMode): DownloadMode {
        return when (preferred) {
            DownloadMode.VIDEO -> if (video.videoOptions.isNotEmpty() || video.audioOptions.isEmpty()) DownloadMode.VIDEO else DownloadMode.AUDIO
            DownloadMode.AUDIO -> if (video.audioOptions.isNotEmpty() || video.videoOptions.isEmpty()) DownloadMode.AUDIO else DownloadMode.VIDEO
        }
    }

    private fun pickPreferredOption(
        video: ResolvedVideo,
        mode: DownloadMode,
        prefs: UserPreferences
    ): MediaFormatOption? {
        val pool = if (mode == DownloadMode.VIDEO) video.videoOptions else video.audioOptions
        if (pool.isEmpty()) return null
        return if (mode == DownloadMode.VIDEO) {
            pool.firstOrNull { it.qualityValue == prefs.defaultVideoQuality }
                ?: pool.firstOrNull { !it.isVideoOnlyWarning }
                ?: pool.firstOrNull()
        } else {
            pool.firstOrNull { it.qualityValue == prefs.defaultAudioQuality }
                ?: pool.firstOrNull()
        }
    }
}
