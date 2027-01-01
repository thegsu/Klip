package com.example.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata as PlatformMediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import com.example.MainActivity
import com.example.R
import com.example.data.ArtworkCache
import com.example.model.AudioTrack
import com.example.model.RepeatModeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class EnginePlaybackState(
    val currentTrackId: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatModeState = RepeatModeState.OFF,
    val errorMessage: String? = null
)

/**
 * Lightweight foreground playback service backed by ExoPlayer and the platform
 * MediaSession (zero media3-session / Android Auto provider probing).
 */
class SonaPlaybackService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): SonaPlaybackService = this@SonaPlaybackService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var player: ExoPlayer
    private lateinit var mediaSession: MediaSession
    private lateinit var notificationManager: NotificationManager
    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    private var forcePlaying = false
    private var wasPausedByFocus = false
    private var suppressFocusLossUntilMs = 0L

    private val queueMap = HashMap<String, AudioTrack>()
    private var artworkJob: Job? = null
    private var currentArtTrackId: String? = null
    private var currentArtBitmap: Bitmap? = null
    private var isForeground = false

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                // Once we cleanly own focus again (e.g., call ended), restore normal auto-pause.
                forcePlaying = false
                player.volume = 1f
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (!forcePlaying && SystemClock.elapsedRealtime() >= suppressFocusLossUntilMs) {
                    player.volume = DUCK_VOLUME
                }
            }

            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (forcePlaying || SystemClock.elapsedRealtime() < suppressFocusLossUntilMs) {
                    return@OnAudioFocusChangeListener
                }
                if (player.isPlaying) {
                    wasPausedByFocus = true
                    player.pause()
                }
            }
        }
    }

    private val _playbackState = MutableStateFlow(EnginePlaybackState())
    val playbackState: StateFlow<EnginePlaybackState> = _playbackState.asStateFlow()

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updateStateAndSession()
            updateNotification(isPlaying)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            updateStateAndSession()
            if (playbackState == Player.STATE_ENDED && !player.playWhenReady) {
                updateNotification(isPlaying = false)
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            updateStateAndSession()
            loadNotificationArtIfNeeded(mediaItem?.mediaId)
            if (player.isPlaying || isForeground) {
                updateNotification(player.isPlaying)
            }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            _playbackState.update { it.copy(shuffleEnabled = shuffleModeEnabled) }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            _playbackState.update { it.copy(repeatMode = repeatMode.toRepeatState()) }
        }

        override fun onPlayerError(error: PlaybackException) {
            _playbackState.update {
                it.copy(
                    isPlaying = false,
                    errorMessage = error.errorCodeName.ifBlank { "Cannot play track" }
                )
            }
            updateNotification(isPlaying = false)
        }
    }

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(NotificationManager::class.java)
        audioManager = getSystemService(AudioManager::class.java)
        ensureNotificationChannel()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 30_000, 1_000, 2_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        player = ExoPlayer.Builder(this)
            .setLoadControl(loadControl)
            // Audio focus is managed directly via AudioManager so other apps/calls pause Sona
            // automatically, while tapping Play manually can still force playback through.
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ false)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.addListener(playerListener)

        mediaSession = MediaSession(this, "SonaPlaybackSession").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    if (player.playbackState == Player.STATE_ENDED) {
                        player.seekTo(0L)
                    }
                    startPlayback(forceIfDenied = true)
                }

                override fun onPause() {
                    pausePlayback()
                }

                override fun onSkipToNext() {
                    skipNext()
                }

                override fun onSkipToPrevious() {
                    skipPrevious()
                }

                override fun onSeekTo(pos: Long) {
                    seekTo(pos)
                }

                override fun onStop() {
                    pausePlayback()
                    stopForegroundSafely(removeNotification = true)
                    stopSelf()
                }
            })
            isActive = true
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_PLAY_PAUSE -> togglePlayPause()
            ACTION_NEXT -> skipNext()
            ACTION_PREV -> skipPrevious()
            ACTION_STOP -> {
                pausePlayback()
                stopForegroundSafely(removeNotification = true)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!player.playWhenReady || player.mediaItemCount == 0 ||
            player.playbackState == Player.STATE_ENDED
        ) {
            stopForegroundSafely(removeNotification = true)
            stopSelf()
        }
    }

    fun playQueue(
        tracks: List<AudioTrack>,
        startIndex: Int,
        shuffleEnabled: Boolean,
        repeatMode: RepeatModeState
    ) {
        if (tracks.isEmpty()) return
        queueMap.clear()
        tracks.forEach { queueMap[it.id] = it }

        val mediaItems = tracks.map { track ->
            MediaItem.Builder()
                .setMediaId(track.id)
                .setUri(Uri.parse(track.uri))
                .build()
        }

        player.shuffleModeEnabled = shuffleEnabled
        player.repeatMode = repeatMode.toPlayerRepeatMode()
        player.setMediaItems(mediaItems, startIndex.coerceIn(tracks.indices), 0L)
        player.prepare()
        startPlayback(forceIfDenied = true)

        val chosen = tracks.getOrNull(startIndex)
        _playbackState.update {
            it.copy(
                currentTrackId = chosen?.id,
                isPlaying = true,
                positionMs = 0L,
                durationMs = chosen?.durationMs ?: 0L,
                shuffleEnabled = shuffleEnabled,
                repeatMode = repeatMode,
                errorMessage = null
            )
        }
        loadNotificationArtIfNeeded(chosen?.id)
        updateStateAndSession()
        updateNotification(isPlaying = true)
    }

    fun updateTrackMetadata(track: AudioTrack) {
        if (queueMap.containsKey(track.id)) {
            queueMap[track.id] = track
            if (player.currentMediaItem?.mediaId == track.id) {
                updateStateAndSession()
                if (player.isPlaying || isForeground) {
                    updateNotification(player.isPlaying)
                }
            }
        }
    }

    fun togglePlayPause() {
        if (player.isPlaying) {
            pausePlayback()
        } else {
            if (player.playbackState == Player.STATE_ENDED) {
                player.seekTo(0L)
            }
            if (player.mediaItemCount > 0) {
                startPlayback(forceIfDenied = true)
            }
        }
    }

    fun skipNext() {
        if (player.mediaItemCount == 0) return
        if (player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
        } else {
            player.seekTo(0, 0L)
        }
        if (!player.isPlaying) startPlayback(forceIfDenied = true)
    }

    fun skipPrevious() {
        if (player.mediaItemCount == 0) return
        if (player.currentPosition > 3_000L) {
            player.seekTo(0L)
        } else if (player.hasPreviousMediaItem()) {
            player.seekToPreviousMediaItem()
        } else {
            player.seekTo(0L)
        }
        updateStateAndSession()
    }

    fun seekTo(positionMs: Long) {
        val duration = player.duration.takeIf { it > 0L } ?: _playbackState.value.durationMs
        val clamped = if (duration > 0L) {
            positionMs.coerceIn(0L, duration)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        player.seekTo(clamped)
        updateStateAndSession()
    }

    fun setShuffleEnabled(enabled: Boolean) {
        player.shuffleModeEnabled = enabled
        _playbackState.update { it.copy(shuffleEnabled = enabled) }
    }

    fun setRepeatMode(mode: RepeatModeState) {
        player.repeatMode = mode.toPlayerRepeatMode()
        _playbackState.update { it.copy(repeatMode = mode) }
    }

    fun currentPositionMs(): Long = player.currentPosition.coerceAtLeast(0L)

    fun currentDurationMs(): Long {
        val exoDuration = player.duration
        if (exoDuration > 0L && exoDuration != C.TIME_UNSET) return exoDuration
        val activeId = player.currentMediaItem?.mediaId
        return activeId?.let { queueMap[it]?.durationMs } ?: 0L
    }

    fun syncStateSnapshot() {
        updateStateAndSession()
    }

    private fun updateStateAndSession() {
        val trackId = player.currentMediaItem?.mediaId
        val track = trackId?.let { queueMap[it] }
        val duration = currentDurationMs()
        val position = currentPositionMs()
        val playing = player.isPlaying

        _playbackState.update { state ->
            state.copy(
                currentTrackId = trackId ?: state.currentTrackId,
                isPlaying = playing,
                positionMs = position,
                durationMs = if (duration > 0L) duration else state.durationMs,
                shuffleEnabled = player.shuffleModeEnabled,
                repeatMode = player.repeatMode.toRepeatState()
            )
        }

        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_SEEK_TO or
            PlaybackState.ACTION_STOP

        val pbState = when {
            playing -> PlaybackState.STATE_PLAYING
            player.playbackState == Player.STATE_BUFFERING -> PlaybackState.STATE_BUFFERING
            player.mediaItemCount == 0 -> PlaybackState.STATE_NONE
            else -> PlaybackState.STATE_PAUSED
        }

        mediaSession.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(pbState, position, if (playing) 1f else 0f)
                .build()
        )

        if (track != null) {
            val metaBuilder = PlatformMediaMetadata.Builder()
                .putString(PlatformMediaMetadata.METADATA_KEY_TITLE, track.title)
                .putLong(PlatformMediaMetadata.METADATA_KEY_DURATION, duration)
            if (track.artist.isNotBlank()) {
                metaBuilder.putString(PlatformMediaMetadata.METADATA_KEY_ARTIST, track.artist)
            }
            if (currentArtTrackId == track.id && currentArtBitmap != null) {
                metaBuilder.putBitmap(PlatformMediaMetadata.METADATA_KEY_ALBUM_ART, currentArtBitmap)
            }
            mediaSession.setMetadata(metaBuilder.build())
        }
    }

    private fun loadNotificationArtIfNeeded(trackId: String?) {
        if (trackId == null || trackId == currentArtTrackId) return
        currentArtTrackId = trackId
        currentArtBitmap = null
        artworkJob?.cancel()
        val track = queueMap[trackId] ?: return
        artworkJob = serviceScope.launch {
            val loaded = ArtworkCache.load(this@SonaPlaybackService, track.uri, 256)
            if (currentArtTrackId == trackId && loaded != null) {
                currentArtBitmap = loaded
                updateStateAndSession()
                if (player.isPlaying || isForeground) {
                    updateNotification(player.isPlaying)
                }
            }
        }
    }

    private fun updateNotification(isPlaying: Boolean) {
        val trackId = player.currentMediaItem?.mediaId ?: return
        val track = queueMap[trackId] ?: return
        val notification = buildNotification(track, isPlaying)

        if (isPlaying) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }
                isForeground = true
            }
        } else {
            if (isForeground) {
                stopForegroundSafely(removeNotification = false)
            }
            runCatching { notificationManager.notify(NOTIFICATION_ID, notification) }
        }
    }

    private fun buildNotification(track: AudioTrack, isPlaying: Boolean): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val prevAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_notif_prev),
            getString(R.string.cd_previous),
            serviceActionIntent(ACTION_PREV, 1)
        ).build()

        val playPauseAction = Notification.Action.Builder(
            Icon.createWithResource(
                this,
                if (isPlaying) R.drawable.ic_notif_pause else R.drawable.ic_notif_play
            ),
            getString(if (isPlaying) R.string.cd_pause else R.string.cd_play),
            serviceActionIntent(ACTION_TOGGLE_PLAY_PAUSE, 2)
        ).build()

        val nextAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_notif_next),
            getString(R.string.cd_next),
            serviceActionIntent(ACTION_NEXT, 3)
        ).build()

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        builder
            .setSmallIcon(R.drawable.ic_notif_music)
            .setContentTitle(track.title)
            .setContentText(track.artist.ifBlank { getString(R.string.app_name) })
            .setContentIntent(contentIntent)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(isPlaying)
            .setShowWhen(false)
            .addAction(prevAction)
            .addAction(playPauseAction)
            .addAction(nextAction)
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)
            )

        if (currentArtTrackId == track.id && currentArtBitmap != null) {
            builder.setLargeIcon(currentArtBitmap)
        }

        return builder.build()
    }

    private fun serviceActionIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, SonaPlaybackService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun stopForegroundSafely(removeNotification: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(
                if (removeNotification) STOP_FOREGROUND_REMOVE else STOP_FOREGROUND_DETACH
            )
        } else {
            @Suppress("DEPRECATION")
            stopForeground(removeNotification)
        }
        isForeground = false
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.app_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun RepeatModeState.toPlayerRepeatMode(): Int = when (this) {
        RepeatModeState.OFF -> Player.REPEAT_MODE_OFF
        RepeatModeState.ALL -> Player.REPEAT_MODE_ALL
        RepeatModeState.ONE -> Player.REPEAT_MODE_ONE
    }

    private fun Int.toRepeatState(): RepeatModeState = when (this) {
        Player.REPEAT_MODE_ALL -> RepeatModeState.ALL
        Player.REPEAT_MODE_ONE -> RepeatModeState.ONE
        else -> RepeatModeState.OFF
    }

    private fun startPlayback(forceIfDenied: Boolean) {
        val granted = requestAudioFocus()
        if (granted) {
            if (wasPausedByFocus) {
                // Ignore immediate bounce-back loss right after the user manually resumes.
                suppressFocusLossUntilMs = SystemClock.elapsedRealtime() + FORCE_GRACE_MS
            }
            forcePlaying = false
            wasPausedByFocus = false
            player.volume = 1f
            player.play()
        } else if (forceIfDenied) {
            forcePlaying = true
            wasPausedByFocus = false
            suppressFocusLossUntilMs = SystemClock.elapsedRealtime() + FORCE_GRACE_MS
            player.volume = 1f
            player.play()
        }
    }

    private fun pausePlayback() {
        forcePlaying = false
        wasPausedByFocus = false
        suppressFocusLossUntilMs = 0L
        player.volume = 1f
        player.pause()
        abandonAudioFocus()
    }

    private fun requestAudioFocus(): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val request = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        PlatformAudioAttributes.Builder()
                            .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
                            .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAcceptsDelayedFocusGain(false)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(audioFocusListener, mainHandler)
                    .build()
                    .also { focusRequest = it }
                audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    audioFocusListener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN
                ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }
        }.getOrDefault(true)
    }

    private fun abandonAudioFocus() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(audioFocusListener)
            }
        }
    }

    override fun onDestroy() {
        artworkJob?.cancel()
        serviceScope.cancel()
        abandonAudioFocus()
        player.removeListener(playerListener)
        player.release()
        mediaSession.isActive = false
        mediaSession.release()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "sona_playback"
        private const val NOTIFICATION_ID = 1001
        private const val DUCK_VOLUME = 0.25f
        private const val FORCE_GRACE_MS = 2_500L
        private const val ACTION_TOGGLE_PLAY_PAUSE = "com.example.sona.TOGGLE_PLAY_PAUSE"
        private const val ACTION_NEXT = "com.example.sona.NEXT"
        private const val ACTION_PREV = "com.example.sona.PREV"
        private const val ACTION_STOP = "com.example.sona.STOP"
    }
}
