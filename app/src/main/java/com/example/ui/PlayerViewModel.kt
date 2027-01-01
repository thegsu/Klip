package com.example.ui

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.AudioLibraryScanner
import com.example.data.FolderPreferences
import com.example.data.SavedPlayerPrefs
import com.example.data.download.DownloadPhase
import com.example.data.download.MediaDownloader
import com.example.data.network.HttpStatusException
import com.example.data.network.MediaResolver
import com.example.data.network.ResolvedAudio
import com.example.data.network.YouTubeLinkParser
import com.example.model.AppTab
import com.example.model.AudioTrack
import com.example.model.DownloadHistoryItem
import com.example.model.DownloadPreview
import com.example.model.DownloadStatus
import com.example.model.DownloadUiState
import com.example.model.PlaybackProgress
import com.example.model.PlayerUiState
import com.example.model.RepeatModeState
import com.example.model.SortOrder
import com.example.playback.SonaPlaybackService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.Locale

class PlayerViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val scanner = AudioLibraryScanner(appContext)
    private val preferences = FolderPreferences(appContext)
    private val resolver = MediaResolver()
    private val downloader = MediaDownloader(appContext)

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private val _playbackProgress = MutableStateFlow(PlaybackProgress())
    val playbackProgress: StateFlow<PlaybackProgress> = _playbackProgress.asStateFlow()

    private var playbackService: SonaPlaybackService? = null
    private var serviceStateJob: Job? = null
    private var isBound = false
    private var tickerJob: Job? = null
    private var scanJob: Job? = null
    private var metadataJob: Job? = null
    private var fetchJob: Job? = null
    private var downloadJob: Job? = null
    private var resolvedCache: ResolvedAudio? = null
    private var currentTreeUri: String? = null
    private var isUiVisible = true
    private var pendingPlayRequest: Triple<List<AudioTrack>, Int, Boolean>? = null

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val localService = (service as? SonaPlaybackService.LocalBinder)?.getService() ?: return
            playbackService = localService
            observeServiceState(localService)
            pendingPlayRequest?.let { (queue, startIndex, shuffle) ->
                pendingPlayRequest = null
                startForegroundServiceAndPlay(localService, queue, startIndex, shuffle)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            serviceStateJob?.cancel()
            playbackService = null
        }
    }

    init {
        bindPlaybackService()
        viewModelScope.launch {
            val saved = preferences.prefsFlow.first()
            applySavedPrefsAndScan(saved)
        }
    }

    private fun bindPlaybackService() {
        val intent = Intent(appContext, SonaPlaybackService::class.java)
        runCatching {
            isBound = appContext.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
        }
    }

    private fun observeServiceState(service: SonaPlaybackService) {
        serviceStateJob?.cancel()
        service.syncStateSnapshot()
        serviceStateJob = viewModelScope.launch {
            service.playbackState.collect { engine ->
                var previousId: String? = null
                var resolvedDuration = 0L
                _uiState.update { state ->
                    previousId = state.currentTrackId
                    val idx = engine.currentTrackId?.let { id ->
                        state.tracks.indexOfFirst { it.id == id }
                    } ?: -1
                    resolvedDuration = if (engine.durationMs > 0L) {
                        engine.durationMs
                    } else {
                        state.tracks.getOrNull(idx)?.durationMs ?: _playbackProgress.value.durationMs
                    }
                    state.copy(
                        currentTrackId = engine.currentTrackId ?: state.currentTrackId,
                        currentTrackIndex = idx,
                        isPlaying = engine.isPlaying,
                        shuffleEnabled = engine.shuffleEnabled,
                        repeatMode = engine.repeatMode
                    )
                }
                _playbackProgress.value = PlaybackProgress(
                    positionMs = engine.positionMs,
                    durationMs = resolvedDuration
                )
                if (engine.currentTrackId != null && engine.currentTrackId != previousId) {
                    enrichTrackIfMissing(engine.currentTrackId)
                }
                updateTicker()
            }
        }
    }

    private fun applySavedPrefsAndScan(saved: SavedPlayerPrefs) {
        currentTreeUri = saved.folderTreeUri
        _uiState.update { state ->
            state.copy(
                folderDisplayPath = saved.folderDisplayPath,
                isCustomFolder = saved.folderTreeUri != null,
                sortOrder = saved.sortOrder,
                shuffleEnabled = saved.shuffleEnabled,
                repeatMode = saved.repeatMode,
                customServerUrl = saved.customServerUrl,
                download = state.download.copy(history = saved.downloadHistory)
            )
        }
        playbackService?.setShuffleEnabled(saved.shuffleEnabled)
        playbackService?.setRepeatMode(saved.repeatMode)
        rescan()
    }

    fun selectTab(tab: AppTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun handleSharedLink(sharedText: String) {
        val url = YouTubeLinkParser.extractFirstUrl(sharedText) ?: sharedText.trim()
        if (url.isBlank()) return
        _uiState.update { state ->
            state.copy(
                activeTab = AppTab.DOWNLOAD,
                isNowPlayingExpanded = false,
                download = state.download.copy(linkInput = url, errorMessage = null)
            )
        }
        fetchLink()
    }

    fun onUiVisibilityChanged(visible: Boolean) {
        isUiVisible = visible
        if (visible) {
            playbackService?.syncStateSnapshot()
        }
        updateTicker()
    }

    fun rescan(autoPlayUri: String? = null) {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            _uiState.update { it.copy(isScanning = true, folderError = null) }
            val treeUri = currentTreeUri
            val sortOrder = _uiState.value.sortOrder

            val loaded: List<AudioTrack>
            var errorText: String? = null
            if (treeUri != null) {
                if (!scanner.hasPersistedReadPermission(treeUri)) {
                    errorText = "Folder access denied"
                    loaded = emptyList()
                } else {
                    loaded = scanner.scanTreeFolder(treeUri, sortOrder)
                }
            } else {
                loaded = scanner.scanDefaultFolder(sortOrder)
            }

            _uiState.update { state ->
                val activeId = state.currentTrackId
                val updatedIndex = if (activeId != null) {
                    loaded.indexOfFirst { it.id == activeId }
                } else {
                    -1
                }
                state.copy(
                    tracks = loaded,
                    filteredTracks = filterTracks(loaded, state.searchQuery),
                    currentTrackIndex = updatedIndex,
                    isScanning = false,
                    folderError = errorText
                )
            }

            if (autoPlayUri != null) {
                val targetIndex = loaded.indexOfFirst {
                    AudioLibraryScanner.urisMatch(it.uri, autoPlayUri) ||
                        AudioLibraryScanner.urisMatch(it.id, autoPlayUri)
                }
                if (targetIndex >= 0) {
                    dispatchQueueAndPlay(loaded, targetIndex, _uiState.value.shuffleEnabled)
                }
            }
        }
    }

    fun onFolderSelected(treeUri: Uri) {
        val rwFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val tookRw = runCatching {
            appContext.contentResolver.takePersistableUriPermission(treeUri, rwFlags)
        }.isSuccess
        if (!tookRw) {
            runCatching {
                appContext.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        val uriString = treeUri.toString()
        val displayPath = AudioLibraryScanner.buildDisplayPathFromTreeUri(uriString)
        currentTreeUri = uriString
        viewModelScope.launch {
            preferences.setCustomFolder(uriString, displayPath)
            _uiState.update {
                it.copy(
                    folderDisplayPath = displayPath,
                    isCustomFolder = true,
                    folderError = null
                )
            }
            rescan()
        }
    }

    fun resetToDefaultFolder() {
        currentTreeUri = null
        viewModelScope.launch {
            preferences.resetToDefaultFolder()
            _uiState.update {
                it.copy(
                    folderDisplayPath = AudioLibraryScanner.DEFAULT_FOLDER_PATH,
                    isCustomFolder = false,
                    folderError = null
                )
            }
            rescan()
        }
    }

    fun setSortOrder(sortOrder: SortOrder) {
        if (_uiState.value.sortOrder == sortOrder) return
        viewModelScope.launch {
            preferences.setSortOrder(sortOrder)
        }
        _uiState.update { state ->
            val sorted = AudioLibraryScanner.sortTracks(state.tracks, sortOrder)
            val newIndex = state.currentTrackId?.let { id ->
                sorted.indexOfFirst { it.id == id }
            } ?: -1
            state.copy(
                sortOrder = sortOrder,
                tracks = sorted,
                filteredTracks = filterTracks(sorted, state.searchQuery),
                currentTrackIndex = newIndex
            )
        }
    }

    fun setCustomServerUrl(rawUrl: String): Boolean {
        val validated = YouTubeLinkParser.validateCustomServerUrl(rawUrl) ?: return false
        viewModelScope.launch {
            preferences.setCustomServerUrl(validated)
        }
        _uiState.update { it.copy(customServerUrl = validated) }
        return true
    }

    // --- Download Flow ---

    fun onDownloadLinkChange(value: String) {
        _uiState.update { state ->
            state.copy(
                download = state.download.copy(
                    linkInput = value,
                    errorMessage = null
                )
            )
        }
    }

    fun clearDownloadLink() {
        fetchJob?.cancel()
        resolvedCache = null
        _uiState.update { state ->
            state.copy(
                download = DownloadUiState(history = state.download.history)
            )
        }
    }

    fun selectDownloadBitrate(bitrateKbps: Int) {
        _uiState.update { state ->
            state.copy(
                download = state.download.copy(selectedBitrateKbps = bitrateKbps)
            )
        }
    }

    fun fetchLink() {
        val rawUrl = _uiState.value.download.linkInput.trim()
        if (YouTubeLinkParser.extractVideoId(rawUrl) == null) {
            _uiState.update { state ->
                state.copy(
                    download = state.download.copy(
                        status = DownloadStatus.FAILED,
                        errorMessage = "Enter a valid YouTube link"
                    )
                )
            }
            return
        }

        fetchJob?.cancel()
        resolvedCache = null
        _uiState.update { state ->
            state.copy(
                download = state.download.copy(
                    status = DownloadStatus.FETCHING,
                    preview = null,
                    errorMessage = null,
                    progressPercent = 0,
                    lastSavedUri = null,
                    lastSavedTitle = null
                )
            )
        }

        fetchJob = viewModelScope.launch {
            val serverUrl = _uiState.value.customServerUrl
            val bitrate = _uiState.value.download.selectedBitrateKbps
            val result = resolver.resolvePreview(rawUrl, serverUrl, bitrate)
            result.onSuccess { resolved ->
                resolvedCache = resolved
                _uiState.update { state ->
                    state.copy(
                        download = state.download.copy(
                            status = DownloadStatus.READY,
                            preview = DownloadPreview(
                                videoId = resolved.videoId,
                                title = resolved.title,
                                artist = resolved.artist,
                                durationSec = resolved.durationSec,
                                thumbnailUrl = resolved.thumbnailUrl?.takeIf { it.isNotBlank() }
                                    ?: "https://i.ytimg.com/vi/${resolved.videoId}/hqdefault.jpg",
                                isServerMp3 = resolved.isServerMp3
                            ),
                            errorMessage = null
                        )
                    )
                }
            }.onFailure { err ->
                _uiState.update { state ->
                    state.copy(
                        download = state.download.copy(
                            status = DownloadStatus.FAILED,
                            errorMessage = friendlyError(err)
                        )
                    )
                }
            }
        }
    }

    fun startDownload() {
        val rawUrl = _uiState.value.download.linkInput.trim()
        val bitrate = _uiState.value.download.selectedBitrateKbps
        val serverUrl = _uiState.value.customServerUrl
        val treeUri = currentTreeUri

        if (downloadJob?.isActive == true) return

        downloadJob = viewModelScope.launch {
            val triedClients = mutableSetOf<String>()
            var currentResolved = resolvedCache
            var lastError: Throwable? = null

            for (attempt in 0 until 4) {
                try {
                    val resolved = currentResolved ?: run {
                        _uiState.update { state ->
                            state.copy(
                                download = state.download.copy(
                                    status = DownloadStatus.DOWNLOADING,
                                    progressPercent = 0,
                                    errorMessage = null
                                )
                            )
                        }
                        resolver.resolvePreview(rawUrl, serverUrl, bitrate, triedClients)
                            .getOrThrow()
                    }
                    triedClients.add(resolved.clientName)
                    resolvedCache = resolved

                    _uiState.update { state ->
                        state.copy(
                            download = state.download.copy(
                                status = DownloadStatus.DOWNLOADING,
                                progressPercent = 2,
                                errorMessage = null,
                                preview = DownloadPreview(
                                    videoId = resolved.videoId,
                                    title = resolved.title,
                                    artist = resolved.artist,
                                    durationSec = resolved.durationSec,
                                    thumbnailUrl = resolved.thumbnailUrl?.takeIf { it.isNotBlank() }
                                        ?: "https://i.ytimg.com/vi/${resolved.videoId}/hqdefault.jpg",
                                    isServerMp3 = resolved.isServerMp3
                                )
                            )
                        )
                    }

                    val saved = downloader.downloadAndSaveMp3(
                        resolved = resolved,
                        bitrateKbps = bitrate,
                        customTreeUri = treeUri,
                        onProgress = { phase, pct ->
                            val status = when (phase) {
                                DownloadPhase.DOWNLOADING -> DownloadStatus.DOWNLOADING
                                DownloadPhase.ENCODING -> DownloadStatus.ENCODING
                            }
                            _uiState.update { state ->
                                state.copy(
                                    download = state.download.copy(
                                        status = status,
                                        progressPercent = pct
                                    )
                                )
                            }
                        }
                    )

                    val now = System.currentTimeMillis()
                    val newHistoryItem = DownloadHistoryItem(
                        id = "${saved.uri}_$now",
                        title = saved.title,
                        artist = saved.artist,
                        uri = saved.uri,
                        thumbnailUrl = saved.thumbnailUrl?.takeIf { it.isNotBlank() }
                            ?: "https://i.ytimg.com/vi/${resolved.videoId}/hqdefault.jpg",
                        bitrateKbps = bitrate,
                        timestampMs = now
                    )
                    var updatedHistory: List<DownloadHistoryItem> = emptyList()
                    _uiState.update { state ->
                        updatedHistory = (listOf(newHistoryItem) + state.download.history
                            .filterNot { AudioLibraryScanner.urisMatch(it.uri, saved.uri) }).take(40)
                        state.copy(
                            download = state.download.copy(
                                status = DownloadStatus.SAVED,
                                progressPercent = 100,
                                lastSavedUri = saved.uri,
                                lastSavedTitle = saved.title,
                                errorMessage = null,
                                history = updatedHistory
                            )
                        )
                    }
                    preferences.saveDownloadHistory(updatedHistory)
                    // Immediately refresh song list so the new MP3 is ready to play.
                    rescan()
                    return@launch
                } catch (c: CancellationException) {
                    _uiState.update { state ->
                        state.copy(
                            download = state.download.copy(
                                status = DownloadStatus.CANCELLED,
                                progressPercent = 0
                            )
                        )
                    }
                    throw c
                } catch (t: Throwable) {
                    lastError = t
                    val shouldRotate = t is HttpStatusException && t.code == 403 ||
                        (t is IOException && isConnectionReset(t))
                    if (!shouldRotate || attempt >= 3) break
                    currentResolved = null
                }
            }

            _uiState.update { state ->
                state.copy(
                    download = state.download.copy(
                        status = DownloadStatus.FAILED,
                        errorMessage = friendlyError(lastError ?: IOException("Download failed"))
                    )
                )
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
    }

    fun playLastDownloaded() {
        val uri = _uiState.value.download.lastSavedUri ?: return
        _uiState.update { it.copy(activeTab = AppTab.SONGS) }
        val existingIndex = _uiState.value.tracks.indexOfFirst {
            AudioLibraryScanner.urisMatch(it.uri, uri) ||
                AudioLibraryScanner.urisMatch(it.id, uri)
        }
        if (existingIndex >= 0) {
            dispatchQueueAndPlay(_uiState.value.tracks, existingIndex, _uiState.value.shuffleEnabled)
        } else {
            rescan(autoPlayUri = uri)
        }
    }

    fun playHistoryItem(item: DownloadHistoryItem) {
        val state = _uiState.value
        val existingIndex = state.tracks.indexOfFirst {
            AudioLibraryScanner.urisMatch(it.uri, item.uri) ||
                AudioLibraryScanner.urisMatch(it.id, item.uri)
        }
        if (existingIndex >= 0) {
            val target = state.tracks[existingIndex]
            if (target.id == state.currentTrackId && playbackService != null) {
                togglePlayPause()
            } else {
                dispatchQueueAndPlay(state.tracks, existingIndex, state.shuffleEnabled)
            }
        } else {
            rescan(autoPlayUri = item.uri)
        }
    }

    fun removeHistoryItem(id: String) {
        var updated: List<DownloadHistoryItem> = emptyList()
        _uiState.update { state ->
            updated = state.download.history.filterNot { it.id == id }
            state.copy(download = state.download.copy(history = updated))
        }
        viewModelScope.launch {
            preferences.saveDownloadHistory(updated)
        }
    }

    fun clearHistory() {
        _uiState.update { state ->
            state.copy(download = state.download.copy(history = emptyList()))
        }
        viewModelScope.launch {
            preferences.saveDownloadHistory(emptyList())
        }
    }

    // --- Playback & Search ---

    fun toggleSearchVisibility() {
        _uiState.update { state ->
            if (state.isSearchVisible) {
                state.copy(
                    isSearchVisible = false,
                    searchQuery = "",
                    filteredTracks = state.tracks
                )
            } else {
                state.copy(isSearchVisible = true)
            }
        }
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { state ->
            state.copy(
                searchQuery = query,
                filteredTracks = filterTracks(state.tracks, query)
            )
        }
    }

    fun playTrack(track: AudioTrack) {
        val state = _uiState.value
        val activeList = state.filteredTracks.ifEmpty { state.tracks }
        val index = activeList.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        if (track.id == state.currentTrackId && playbackService != null) {
            togglePlayPause()
            return
        }
        dispatchQueueAndPlay(activeList, index, state.shuffleEnabled)
    }

    fun playAll() {
        val list = _uiState.value.filteredTracks.ifEmpty { _uiState.value.tracks }
        if (list.isEmpty()) return
        if (_uiState.value.shuffleEnabled) {
            viewModelScope.launch { preferences.setShuffleEnabled(false) }
        }
        dispatchQueueAndPlay(list, 0, shuffleEnabled = false)
    }

    fun shuffleAndPlay() {
        val list = _uiState.value.filteredTracks.ifEmpty { _uiState.value.tracks }
        if (list.isEmpty()) return
        if (!_uiState.value.shuffleEnabled) {
            viewModelScope.launch { preferences.setShuffleEnabled(true) }
        }
        val startIdx = list.indices.random()
        dispatchQueueAndPlay(list, startIdx, shuffleEnabled = true)
    }

    private fun dispatchQueueAndPlay(
        queue: List<AudioTrack>,
        startIndex: Int,
        shuffleEnabled: Boolean
    ) {
        val service = playbackService
        if (service == null) {
            pendingPlayRequest = Triple(queue, startIndex, shuffleEnabled)
            bindPlaybackService()
            return
        }
        startForegroundServiceAndPlay(service, queue, startIndex, shuffleEnabled)
    }

    private fun startForegroundServiceAndPlay(
        service: SonaPlaybackService,
        queue: List<AudioTrack>,
        startIndex: Int,
        shuffleEnabled: Boolean
    ) {
        runCatching {
            ContextCompat.startForegroundService(
                appContext,
                Intent(appContext, SonaPlaybackService::class.java)
            )
        }
        service.playQueue(
            tracks = queue,
            startIndex = startIndex,
            shuffleEnabled = shuffleEnabled,
            repeatMode = _uiState.value.repeatMode
        )
    }

    fun togglePlayPause() {
        playbackService?.togglePlayPause()
    }

    fun skipNext() {
        playbackService?.skipNext()
    }

    fun skipPrevious() {
        playbackService?.skipPrevious()
    }

    fun seekTo(positionMs: Long) {
        val clamped = positionMs.coerceAtLeast(0L)
        playbackService?.seekTo(clamped)
        _playbackProgress.update { it.copy(positionMs = clamped) }
    }

    fun toggleShuffle() {
        val next = !_uiState.value.shuffleEnabled
        playbackService?.setShuffleEnabled(next)
        _uiState.update { it.copy(shuffleEnabled = next) }
        viewModelScope.launch {
            preferences.setShuffleEnabled(next)
        }
    }

    fun cycleRepeatMode() {
        val next = when (_uiState.value.repeatMode) {
            RepeatModeState.OFF -> RepeatModeState.ALL
            RepeatModeState.ALL -> RepeatModeState.ONE
            RepeatModeState.ONE -> RepeatModeState.OFF
        }
        playbackService?.setRepeatMode(next)
        _uiState.update { it.copy(repeatMode = next) }
        viewModelScope.launch {
            preferences.setRepeatMode(next)
        }
    }

    fun openNowPlaying() {
        if (_uiState.value.currentTrackId == null) return
        playbackService?.syncStateSnapshot()
        _uiState.update { it.copy(isNowPlayingExpanded = true) }
    }

    fun closeNowPlaying() {
        _uiState.update { it.copy(isNowPlayingExpanded = false) }
    }

    fun openSettings() {
        _uiState.update { it.copy(isSettingsOpen = true) }
    }

    fun closeSettings() {
        _uiState.update { it.copy(isSettingsOpen = false) }
    }

    private fun enrichTrackIfMissing(trackId: String) {
        val existing = _uiState.value.tracks.firstOrNull { it.id == trackId } ?: return
        if (existing.artist.isNotBlank() && existing.durationMs > 0L) return
        metadataJob?.cancel()
        metadataJob = viewModelScope.launch {
            val meta = scanner.readTrackMetadata(existing.uri) ?: return@launch
            var updatedTrack: AudioTrack? = null
            _uiState.update { state ->
                val updated = state.tracks.map { track ->
                    if (track.id != trackId) {
                        track
                    } else {
                        track.copy(
                            title = meta.title ?: track.title,
                            artist = meta.artist ?: track.artist,
                            durationMs = if (meta.durationMs > 0L) meta.durationMs else track.durationMs
                        ).also { updatedTrack = it }
                    }
                }
                state.copy(
                    tracks = updated,
                    filteredTracks = filterTracks(updated, state.searchQuery)
                )
            }
            if (_uiState.value.currentTrackId == trackId && meta.durationMs > 0L) {
                _playbackProgress.update { it.copy(durationMs = meta.durationMs) }
            }
            updatedTrack?.let { playbackService?.updateTrackMetadata(it) }
        }
    }

    private fun updateTicker() {
        tickerJob?.cancel()
        val shouldTick = isUiVisible && _uiState.value.isPlaying && playbackService != null
        if (!shouldTick) return
        tickerJob = viewModelScope.launch {
            while (isActive) {
                val service = playbackService ?: break
                val pos = service.currentPositionMs()
                val dur = service.currentDurationMs()
                _playbackProgress.update { prev ->
                    val nextDur = if (dur > 0L) dur else prev.durationMs
                    if (prev.positionMs == pos && prev.durationMs == nextDur) {
                        prev
                    } else {
                        PlaybackProgress(positionMs = pos, durationMs = nextDur)
                    }
                }
                delay(500L)
            }
        }
    }

    private fun filterTracks(tracks: List<AudioTrack>, query: String): List<AudioTrack> {
        val trimmed = query.trim().lowercase(Locale.ROOT)
        if (trimmed.isEmpty()) return tracks
        return tracks.filter {
            it.title.lowercase(Locale.ROOT).contains(trimmed) ||
                it.artist.lowercase(Locale.ROOT).contains(trimmed)
        }
    }

    private fun isConnectionReset(err: Throwable): Boolean {
        val msg = err.message.orEmpty().lowercase(Locale.ROOT)
        return msg.contains("reset") || msg.contains("broken pipe") ||
            msg.contains("eof") || msg.contains("closed")
    }

    private fun friendlyError(err: Throwable): String {
        return when {
            err is HttpStatusException && err.code == 403 -> "HTTP 403 — try another link or server"
            isConnectionReset(err) -> "Connection reset — retry"
            !err.message.isNullOrBlank() -> err.message!!
            else -> "Download failed"
        }
    }

    override fun onCleared() {
        tickerJob?.cancel()
        scanJob?.cancel()
        metadataJob?.cancel()
        fetchJob?.cancel()
        downloadJob?.cancel()
        serviceStateJob?.cancel()
        if (isBound) {
            runCatching { appContext.unbindService(serviceConnection) }
            isBound = false
        }
        playbackService = null
        super.onCleared()
    }
}
