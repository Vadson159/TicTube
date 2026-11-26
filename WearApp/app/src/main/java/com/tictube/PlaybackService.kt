package com.tictube

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.FlagSet
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

@Immutable
data class QueueTrack(
    val url: String,
    val title: String,
    val channel: String = "",
    val thumbnailUrl: String = ""
)

@Immutable
data class PlaybackSnapshot(
    val hasMedia: Boolean = false,
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val isBuffering: Boolean = false,
    val errorMsg: String? = null,
    val offlineFallbackPath: String? = null,
    val currentUrl: String = "",
    val title: String = "",
    val channel: String = "",
    val uploaderUrl: String = "",
    val uploaderAvatarUrl: String = "",
    val subscriberCount: Long = -1L,
    val thumbnailUrl: String = "",
    val isLocal: Boolean = false,
    val isLive: Boolean = false,
    val isAudioOnly: Boolean = false,
    val isShort: Boolean = false,
    val qualityLabel: String = "",
    val speed: Float = 1.0f,
    val repeatOne: Boolean = false,
    val sleepTimerRemainingSec: Long = 0L,
    val queue: List<QueueTrack> = emptyList(),
    val currentIndex: Int = 0,
    val playbackContext: PlaybackContext = PlaybackContext.SINGLE,
    val resolvedStream: ResolvedStream? = null
) {
    val hasNext: Boolean get() = currentIndex < queue.size - 1
    val hasPrevious: Boolean get() = currentIndex > 0
}

/**
 * Media3 [MediaSessionService] managing ExoPlayer, adaptive video+audio stream merging,
 * single-shot error recovery with muxed fallback, background queue auto-advance,
 * repeat-one, sleep timer, watch-history & offline resume persistence, and Wear OS
 * MediaSession / Ongoing Activity integration.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var forwardingPlayer: QueueForwardingPlayer? = null
    private lateinit var httpDataSourceFactory: DefaultHttpDataSource.Factory
    private lateinit var dataSourceFactory: DefaultDataSource.Factory
    private lateinit var mediaSourceFactory: DefaultMediaSourceFactory

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var extractionJob: Job? = null
    private var historyTrackerJob: Job? = null
    private var sleepTimerJob: Job? = null

    private var autoRefreshAttempted = false
    private var muxedFallbackAttempted = false
    private var liveAudioOnlyOverride: Boolean? = null
    private var pendingReloadUrl: String = ""
    private var pendingReloadPosMs: Long = -1L
    private var pendingReloadAutoPlay: Boolean? = null

    companion object {
        private const val TAG = "PlaybackService"
        val SPEEDS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        val SLEEP_TIMER_PRESETS_MIN = listOf(0, 10, 15, 30, 45, 60)

        @Volatile
        private var instance: PlaybackService? = null

        var player: ExoPlayer? = null
            private set

        private val _snapshot = MutableStateFlow(PlaybackSnapshot())
        val snapshot: StateFlow<PlaybackSnapshot> = _snapshot.asStateFlow()

        private const val PENDING_KEY_QUEUE = "queue"
        private const val PENDING_KEY_SLEEP = "sleep_timer"

        private val pendingLock = Any()
        private val pendingActions = LinkedHashMap<String, (PlaybackService) -> Unit>()

        internal data class QualityReloadParams(
            val resumeFromHistory: Boolean,
            val explicitPositionMs: Long,
            val autoPlay: Boolean
        )

        internal fun computeQualityReloadParams(
            hasError: Boolean,
            isLoading: Boolean,
            currentPositionMs: Long,
            playWhenReady: Boolean,
            pendingPositionMs: Long = -1L,
            pendingAutoPlay: Boolean? = null
        ): QualityReloadParams {
            if (isLoading && pendingPositionMs >= 0L) {
                return QualityReloadParams(
                    resumeFromHistory = false,
                    explicitPositionMs = pendingPositionMs,
                    autoPlay = pendingAutoPlay ?: playWhenReady
                )
            }
            val safePos = currentPositionMs.coerceAtLeast(0L)
            val resumeFromHistory = (hasError || isLoading) && safePos <= 1_000L
            return QualityReloadParams(
                resumeFromHistory = resumeFromHistory,
                explicitPositionMs = if (resumeFromHistory) -1L else safePos,
                autoPlay = if (resumeFromHistory) true else playWhenReady
            )
        }

        internal fun shouldPersistPosition(snap: PlaybackSnapshot): Boolean =
            !snap.isLive && !snap.isLoading && snap.currentUrl.isNotBlank()

        internal fun canAdvanceNext(snap: PlaybackSnapshot): Boolean =
            snap.hasNext || (!snap.isLocal && !snap.resolvedStream?.relatedVideos.isNullOrEmpty())

        internal fun canSeekPreviousInTrack(snap: PlaybackSnapshot, positionMs: Long): Boolean =
            snap.hasPrevious || (!snap.isLive && positionMs > 4_000L)

        internal fun shouldReloadForLiveAudioToggle(snap: PlaybackSnapshot): Boolean =
            snap.isLive && !snap.isLocal && snap.isAudioOnly && snap.resolvedStream?.isHls != true

        internal fun loadingSnapshotForTrack(
            base: PlaybackSnapshot,
            track: QueueTrack,
            tracks: List<QueueTrack> = base.queue,
            currentIndex: Int = base.currentIndex,
            playbackContext: PlaybackContext = base.playbackContext
        ): PlaybackSnapshot {
            val url = track.url
            val isLocal = url.startsWith("file://") || url.startsWith("/")
            return base.copy(
                hasMedia = true,
                isPlaying = false,
                isLoading = true,
                isBuffering = false,
                errorMsg = null,
                offlineFallbackPath = null,
                currentUrl = url,
                title = track.title.ifBlank { "Loading\u2026" },
                channel = track.channel,
                uploaderUrl = "",
                uploaderAvatarUrl = "",
                subscriberCount = -1L,
                thumbnailUrl = track.thumbnailUrl,
                isLocal = isLocal,
                isLive = false,
                isAudioOnly = isLocal && url.endsWith(".m4a", ignoreCase = true),
                isShort = playbackContext == PlaybackContext.SHORTS,
                qualityLabel = if (isLocal) "Offline" else "",
                queue = tracks,
                currentIndex = currentIndex,
                playbackContext = playbackContext,
                resolvedStream = null
            )
        }

        internal fun nextSpeedAfter(currentSpeed: Float): Float {
            val idx = SPEEDS.indexOfFirst { abs(it - currentSpeed) < 0.05f }
            return SPEEDS[(idx + 1) % SPEEDS.size]
        }

        internal fun computeSleepRemainingSec(deadlineElapsedMs: Long, nowElapsedMs: Long): Long {
            val diffMs = deadlineElapsedMs - nowElapsedMs
            if (diffMs <= 0L) return 0L
            return (diffMs + 999L) / 1_000L
        }

        internal fun toLocalFileUriString(filePathOrUri: String): String {
            val trimmed = filePathOrUri.trim()
            if (trimmed.startsWith("file://", ignoreCase = true)) return trimmed
            return Uri.fromFile(File(trimmed)).toString()
        }

        fun playSingle(
            ctx: Context,
            url: String,
            title: String,
            channel: String = "",
            thumbnailUrl: String = "",
            playbackContext: PlaybackContext = PlaybackContext.SINGLE
        ) {
            playQueue(
                ctx = ctx,
                tracks = listOf(QueueTrack(url, title, channel, thumbnailUrl)),
                startIndex = 0,
                playbackContext = playbackContext
            )
        }

        fun playQueue(
            ctx: Context,
            tracks: List<QueueTrack>,
            startIndex: Int,
            playbackContext: PlaybackContext
        ) {
            if (tracks.isEmpty()) return
            val safeIdx = startIndex.coerceIn(0, tracks.lastIndex)
            val currentSnap = _snapshot.value
            val requestedTrack = tracks[safeIdx]
            val p = player
            // If exact same URL is already loading or active & healthy, update queue metadata without reloading!
            if (currentSnap.currentUrl == requestedTrack.url &&
                currentSnap.hasMedia &&
                currentSnap.errorMsg == null &&
                (currentSnap.isLoading || p?.currentMediaItem != null)
            ) {
                _snapshot.update {
                    it.copy(
                        queue = tracks,
                        currentIndex = safeIdx,
                        playbackContext = playbackContext,
                        isShort = it.isShort || playbackContext == PlaybackContext.SHORTS
                    )
                }
                instance?.notifyMediaCommandsChanged()
                if (!currentSnap.isLoading && p != null) {
                    if (p.playbackState == Player.STATE_ENDED) {
                        p.seekTo(0L)
                    }
                    if (!p.isPlaying) {
                        p.play()
                    }
                }
                return
            }

            if (instance == null || p == null) {
                // Publish loading state immediately so PlayerActivity never flashes "Nothing playing" on cold start
                _snapshot.update {
                    loadingSnapshotForTrack(it, requestedTrack, tracks, safeIdx, playbackContext)
                }
            }

            dispatchOrEnqueue(
                ctx = ctx,
                key = PENDING_KEY_QUEUE,
                onStartFailed = {
                    _snapshot.update { cur ->
                        if (cur.currentUrl == requestedTrack.url && cur.isLoading) {
                            cur.copy(isLoading = false, errorMsg = "Could not start playback service")
                        } else {
                            cur
                        }
                    }
                }
            ) { svc ->
                svc.startQueueInternal(tracks, safeIdx, playbackContext)
            }
        }

        fun appendQueueTracks(
            moreTracks: List<QueueTrack>,
            expectedContext: PlaybackContext? = null
        ) {
            if (moreTracks.isEmpty()) return
            var added = false
            _snapshot.update { cur ->
                if (expectedContext != null && cur.playbackContext != expectedContext) return@update cur
                val existingUrls = cur.queue.mapTo(HashSet()) { it.url }
                val uniqueNew = moreTracks.filter { it.url.isNotBlank() && existingUrls.add(it.url) }
                if (uniqueNew.isEmpty()) {
                    cur
                } else {
                    added = true
                    cur.copy(queue = cur.queue + uniqueNew)
                }
            }
            if (added) {
                instance?.notifyMediaCommandsChanged()
            }
        }

        fun togglePlayPause() {
            val p = player ?: return
            if (p.isPlaying) {
                instance?.persistCurrentPositionNow()
                p.pause()
            } else {
                if (p.playbackState == Player.STATE_ENDED) p.seekTo(0L)
                p.play()
            }
        }

        fun playNext() {
            instance?.playNextInternal()
        }

        /** Advances to the next queued track, or appends & plays the first unseen related video. */
        fun playNextOrRelated() {
            instance?.playNextOrRelatedInternal()
        }

        fun playPrevious() {
            instance?.playPreviousInternal()
        }

        /** Rewinds to 0 if >5s into a non-Short track, otherwise jumps to the previous track in queue. */
        fun playPreviousSmart() {
            instance?.playPreviousSmartInternal()
        }

        fun jumpToIndex(index: Int) {
            instance?.jumpToIndexInternal(index)
        }

        fun cycleSpeed(ctx: Context? = null): Float {
            val appCtx = ctx?.applicationContext ?: instance?.applicationContext
            val cur = if (instance != null && !_snapshot.value.isLive) {
                _snapshot.value.speed
            } else {
                appCtx?.let { SettingsManager.getInstance(it).getDefaultSpeed() } ?: _snapshot.value.speed
            }
            val next = nextSpeedAfter(cur)
            setSpeed(next, ctx)
            return next
        }

        fun setSpeed(newSpeed: Float, ctx: Context? = null) {
            val safe = newSpeed.coerceIn(0.5f, 2.5f)
            val appCtx = ctx?.applicationContext ?: instance?.applicationContext
            appCtx?.let { SettingsManager.getInstance(it).setDefaultSpeed(safe) }
            if (!_snapshot.value.isLive) {
                player?.setPlaybackSpeed(safe)
                _snapshot.update { it.copy(speed = safe) }
            }
        }

        fun toggleRepeatOne(ctx: Context): Boolean {
            val enabled = SettingsManager.getInstance(ctx).toggleRepeatOne()
            _snapshot.update { it.copy(repeatOne = enabled) }
            return enabled
        }

        fun setRepeatOne(ctx: Context, enabled: Boolean) {
            SettingsManager.getInstance(ctx).setRepeatOne(enabled)
            _snapshot.update { it.copy(repeatOne = enabled) }
        }

        fun setSleepTimerMinutes(ctx: Context, minutes: Int) {
            if (minutes <= 0) {
                cancelSleepTimer()
                return
            }
            val durationSec = minutes * 60L
            // Update snapshot immediately so rapid preset taps advance cleanly before service onCreate runs
            _snapshot.update { it.copy(sleepTimerRemainingSec = durationSec) }
            dispatchOrEnqueue(
                ctx = ctx,
                key = PENDING_KEY_SLEEP,
                onStartFailed = { _snapshot.update { it.copy(sleepTimerRemainingSec = 0L) } }
            ) { svc ->
                svc.startSleepTimerInternal(durationSec)
            }
        }

        fun cycleSleepTimer(ctx: Context): Int {
            val remainingMin = ((_snapshot.value.sleepTimerRemainingSec + 59L) / 60L).toInt()
            val nextPreset = SLEEP_TIMER_PRESETS_MIN.firstOrNull { it > remainingMin } ?: 0
            setSleepTimerMinutes(ctx, nextPreset)
            return nextPreset
        }

        fun cancelSleepTimer() {
            synchronized(pendingLock) {
                pendingActions.remove(PENDING_KEY_SLEEP)
            }
            instance?.cancelSleepTimerInternal()
            _snapshot.update { it.copy(sleepTimerRemainingSec = 0L) }
        }

        fun switchQuality(ctx: Context, newQuality: SettingsManager.StreamQuality) {
            SettingsManager.getInstance(ctx).setQuality(newQuality)
            instance?.reloadCurrentWithQuality(newQuality)
        }

        /** Toggles live HLS video track on/off instantly without re-buffering or clobbering VOD quality. */
        fun toggleLiveAudioOnly(): Boolean? = instance?.toggleLiveAudioOnlyInternal()

        fun retryCurrent() {
            instance?.retryCurrentInternal()
        }

        fun playOfflineFallback(ctx: Context) {
            val snap = _snapshot.value
            val path = snap.offlineFallbackPath ?: return
            playSingle(
                ctx = ctx,
                url = toLocalFileUriString(path),
                title = snap.title,
                channel = snap.channel,
                thumbnailUrl = snap.thumbnailUrl,
                playbackContext = PlaybackContext.DOWNLOADS
            )
        }

        fun onLocalFileDeleted(filePath: String) {
            val snap = _snapshot.value
            if (!snap.isLocal || snap.currentUrl.isBlank()) return
            val activePath = HistoryManager.normalizeLocalKey(snap.currentUrl)
            val deletedPath = HistoryManager.normalizeLocalKey(filePath)
            if (activePath == deletedPath) {
                val svc = instance ?: return
                svc.serviceScope.launch {
                    val latest = _snapshot.value
                    if (latest.isLocal && HistoryManager.normalizeLocalKey(latest.currentUrl) == deletedPath) {
                        svc.stopAndClearInternal(persistPosition = false)
                    }
                }
            }
        }

        fun stopAndClear() {
            synchronized(pendingLock) {
                pendingActions.clear()
            }
            val svc = instance
            if (svc == null) {
                _snapshot.value = PlaybackSnapshot()
                return
            }
            svc.serviceScope.launch {
                svc.stopAndClearInternal(persistPosition = true)
            }
        }

        private fun dispatchOrEnqueue(
            ctx: Context,
            key: String,
            onStartFailed: (() -> Unit)? = null,
            block: (PlaybackService) -> Unit
        ) {
            val svc = instance
            if (svc != null && player != null) {
                block(svc)
            } else {
                synchronized(pendingLock) {
                    pendingActions[key] = block
                }
                runCatching {
                    ctx.applicationContext.startService(Intent(ctx.applicationContext, PlaybackService::class.java))
                }.onFailure { err ->
                    Log.e(TAG, "Could not start PlaybackService", err)
                    synchronized(pendingLock) {
                        pendingActions.remove(key)
                    }
                    onStartFailed?.invoke()
                }
            }
        }

        internal fun friendlyPlaybackError(error: PlaybackException): String = when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                "Network error. Check watch Wi-Fi or Bluetooth."
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                "Stream link expired or restricted."
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                "Unsupported video format on this watch. Try 360p or Audio Only."
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                "Offline file not found."
            else -> error.localizedMessage?.take(90) ?: "Playback error"
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this

        val settings = SettingsManager.getInstance(this)
        _snapshot.update {
            it.copy(
                speed = settings.getDefaultSpeed(),
                repeatOne = settings.isRepeatOneEnabled()
            )
        }

        httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(DownloaderImpl.USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)

        dataSourceFactory = DefaultDataSource.Factory(this, httpDataSourceFactory)
        mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 15_000,
                /* maxBufferMs = */ 40_000,
                /* bufferForPlaybackMs = */ 800,
                /* bufferForPlaybackAfterRebufferMs = */ 1_500
            )
            .setBackBuffer(/* backBufferDurationMs = */ 10_000, /* retainBackBufferFromKeyframe = */ true)
            .build()

        val exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(10_000L)
            .setSeekForwardIncrementMs(10_000L)
            .setLoadControl(loadControl)
            .build()

        exoPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _snapshot.update { it.copy(isPlaying = isPlaying) }
                if (!isPlaying) {
                    persistCurrentPositionNow()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val buffering = playbackState == Player.STATE_BUFFERING
                _snapshot.update { it.copy(isBuffering = buffering) }
                if (playbackState == Player.STATE_ENDED) {
                    handleTrackEnded()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e(TAG, "ExoPlayer playback error (code=${error.errorCode})", error)
                val snap = _snapshot.value
                val savedPos = exoPlayer.currentPosition.coerceAtLeast(0L)

                // Bounded error recovery (at most 1 URL refresh + 1 safe muxed fallback; never loops infinitely!)
                if (!snap.isLocal && snap.currentUrl.isNotBlank() && extractionJob?.isActive != true) {
                    val wasAdaptive = !snap.resolvedStream?.secondaryAudioUrl.isNullOrBlank()
                    val isDecoderError = error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED

                    if (wasAdaptive && isDecoderError && !muxedFallbackAttempted) {
                        muxedFallbackAttempted = true
                        autoRefreshAttempted = true
                        reloadStreamOnError(savedPos, error, forceMuxed = true)
                        return
                    }
                    if (!autoRefreshAttempted) {
                        autoRefreshAttempted = true
                        reloadStreamOnError(savedPos, error, forceMuxed = false)
                        return
                    }
                    if (wasAdaptive && !muxedFallbackAttempted) {
                        muxedFallbackAttempted = true
                        reloadStreamOnError(savedPos, error, forceMuxed = true)
                        return
                    }
                }

                val targetUrl = snap.currentUrl
                _snapshot.update {
                    it.copy(
                        isLoading = false,
                        isBuffering = false,
                        errorMsg = friendlyPlaybackError(error),
                        offlineFallbackPath = null
                    )
                }
                if (!snap.isLocal && targetUrl.isNotBlank()) {
                    serviceScope.launch {
                        val offlinePath = withContext(Dispatchers.IO) {
                            DownloadManager.getInstance(this@PlaybackService).findBySourceUrl(targetUrl)?.filePath
                        }
                        if (!offlinePath.isNullOrBlank()) {
                            _snapshot.update { cur ->
                                if (cur.currentUrl == targetUrl && cur.errorMsg != null) {
                                    cur.copy(offlineFallbackPath = offlinePath)
                                } else {
                                    cur
                                }
                            }
                        }
                    }
                }
            }
        })

        player = exoPlayer

        // Wrap ExoPlayer in QueueForwardingPlayer so Wear OS system media controls & Bluetooth earbuds
        // get accurate, live-updated Next / Previous commands across TicTube queues & Up Next related videos!
        val qForwarder = QueueForwardingPlayer(exoPlayer)
        forwardingPlayer = qForwarder

        val sessionIntent = Intent(this, PlayerActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(PlayerActivity.EXTRA_FROM_NOTIFICATION, true)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            sessionIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSession.Builder(this, qForwarder)
            .setSessionActivity(pendingIntent)
            .build()

        startHistoryTracker()

        val actions = synchronized(pendingLock) {
            val copy = pendingActions.values.toList()
            pendingActions.clear()
            copy
        }
        actions.forEach { it.invoke(this) }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        persistCurrentPositionNow(synchronous = true)
        val p = player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        persistCurrentPositionNow(synchronous = true)
        extractionJob?.cancel()
        historyTrackerJob?.cancel()
        sleepTimerJob?.cancel()
        serviceScope.cancel()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        forwardingPlayer = null
        player = null
        instance = null
        _snapshot.value = PlaybackSnapshot()
        super.onDestroy()
    }

    private fun notifyMediaCommandsChanged() {
        serviceScope.launch {
            forwardingPlayer?.notifyCommandsChanged()
        }
    }

    /**
     * Custom [ForwardingPlayer] that intercepts listener [Player.Listener.onAvailableCommandsChanged]
     * callbacks (Media3's default ForwardingListener forwards the underlying 1-item ExoPlayer commands
     * verbatim, stripping our custom queue/Up-Next Next & Previous commands) and supports explicit
     * re-notification whenever TicTube's queue or Up Next metadata changes.
     */
    private inner class QueueForwardingPlayer(private val exo: ExoPlayer) : ForwardingPlayer(exo) {
        private val wrappedListeners = LinkedHashMap<Player.Listener, Player.Listener>()
        private var lastNotifiedCommands: Player.Commands? = null

        override fun addListener(listener: Player.Listener) {
            if (wrappedListeners.containsKey(listener)) return
            val wrapper = object : Player.Listener by listener {
                override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                    val augmented = this@QueueForwardingPlayer.availableCommands
                    lastNotifiedCommands = augmented
                    listener.onAvailableCommandsChanged(augmented)
                }
            }
            wrappedListeners[listener] = wrapper
            super.addListener(wrapper)
        }

        override fun removeListener(listener: Player.Listener) {
            val wrapper = wrappedListeners.remove(listener) ?: listener
            super.removeListener(wrapper)
        }

        fun notifyCommandsChanged() {
            val augmented = availableCommands
            if (augmented == lastNotifiedCommands) return
            lastNotifiedCommands = augmented
            val events = Player.Events(
                FlagSet.Builder().add(Player.EVENT_AVAILABLE_COMMANDS_CHANGED).build()
            )
            for (listener in wrappedListeners.keys.toList()) {
                listener.onAvailableCommandsChanged(augmented)
                listener.onEvents(this, events)
            }
        }

        override fun hasNextMediaItem(): Boolean = canAdvanceNext(_snapshot.value) || super.hasNextMediaItem()
        override fun hasPreviousMediaItem(): Boolean = _snapshot.value.hasPrevious || super.hasPreviousMediaItem()

        override fun getAvailableCommands(): Player.Commands {
            val snap = _snapshot.value
            return super.getAvailableCommands().buildUpon().apply {
                if (canAdvanceNext(snap)) {
                    add(Player.COMMAND_SEEK_TO_NEXT)
                    add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                }
                if (canSeekPreviousInTrack(snap, exo.currentPosition)) {
                    add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                }
            }.build()
        }

        override fun isCommandAvailable(command: Int): Boolean {
            val snap = _snapshot.value
            return when (command) {
                Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM ->
                    canAdvanceNext(snap) || super.isCommandAvailable(command)
                Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM ->
                    canSeekPreviousInTrack(snap, exo.currentPosition) || super.isCommandAvailable(command)
                else -> super.isCommandAvailable(command)
            }
        }

        override fun seekToNext() = playNextOrRelatedInternal()
        override fun seekToNextMediaItem() = playNextOrRelatedInternal()
        override fun seekToPrevious() = playPreviousSmartInternal()
        override fun seekToPreviousMediaItem() = playPreviousInternal()
    }

    private fun startQueueInternal(
        tracks: List<QueueTrack>,
        startIndex: Int,
        playbackContext: PlaybackContext
    ) {
        persistCurrentPositionNow()
        _snapshot.update {
            it.copy(
                queue = tracks,
                currentIndex = startIndex,
                playbackContext = playbackContext
            )
        }
        loadCurrentTrackInternal(resumeFromHistory = true, explicitPositionMs = -1L, forceRefresh = false)
    }

    private fun jumpToIndexInternal(index: Int, persistPrevious: Boolean = true) {
        val q = _snapshot.value.queue
        if (index !in q.indices) return
        if (persistPrevious) {
            persistCurrentPositionNow()
        }
        _snapshot.update { it.copy(currentIndex = index) }
        loadCurrentTrackInternal(resumeFromHistory = true, explicitPositionMs = -1L, forceRefresh = false)
    }

    private fun playNextInternal(persistPrevious: Boolean = true) {
        val snap = _snapshot.value
        if (snap.currentIndex < snap.queue.size - 1) {
            jumpToIndexInternal(snap.currentIndex + 1, persistPrevious = persistPrevious)
        }
    }

    private fun playNextOrRelatedInternal() {
        val snap = _snapshot.value
        if (snap.hasNext) {
            playNextInternal()
            return
        }
        if (snap.isLocal) return
        appendAndPlayRelatedInternal(snap, persistPrevious = true)
    }

    private fun appendAndPlayRelatedInternal(snap: PlaybackSnapshot, persistPrevious: Boolean = true) {
        val related = snap.resolvedStream?.relatedVideos.orEmpty()
        val nextUp = StreamResolver.selectUnseenRelated(related, snap.queue.map { it.url }) ?: return
        if (persistPrevious) {
            persistCurrentPositionNow()
        }
        val track = QueueTrack(nextUp.videoUrl, nextUp.title, nextUp.channel, nextUp.thumbnailUrl)
        val newQueue = snap.queue + track
        _snapshot.update {
            it.copy(queue = newQueue, currentIndex = newQueue.lastIndex)
        }
        loadCurrentTrackInternal(resumeFromHistory = true, explicitPositionMs = -1L, forceRefresh = false)
    }

    private fun playPreviousSmartInternal() {
        val p = player ?: return
        val snap = _snapshot.value
        if (!snap.isLive && snap.playbackContext != PlaybackContext.SHORTS && p.currentPosition > 5_000L) {
            p.seekTo(0L)
        } else {
            playPreviousInternal()
        }
    }

    private fun playPreviousInternal() {
        val snap = _snapshot.value
        if (snap.currentIndex > 0) {
            jumpToIndexInternal(snap.currentIndex - 1)
        } else if (!snap.isLive) {
            player?.seekTo(0L)
        }
    }

    private fun retryCurrentInternal() {
        loadCurrentTrackInternal(resumeFromHistory = true, explicitPositionMs = -1L, forceRefresh = true)
    }

    private fun toggleLiveAudioOnlyInternal(): Boolean? {
        val p = player ?: return null
        val snap = _snapshot.value
        if (!snap.isLive || snap.isLocal || snap.isLoading || snap.errorMsg != null) return null
        val nextAudioOnly = !snap.isAudioOnly
        // Non-HLS live stream loaded as audio-only has no video track: reload a video stream instead of showing black!
        if (shouldReloadForLiveAudioToggle(snap)) {
            loadCurrentTrackInternal(
                resumeFromHistory = false,
                explicitPositionMs = -1L,
                forceRefresh = false,
                overrideQuality = SettingsManager.StreamQuality.Q360P,
                autoPlay = p.playWhenReady,
                preserveLiveAudioOverride = false
            )
            return false
        }
        liveAudioOnlyOverride = nextAudioOnly
        applyVideoTrackEnabled(p, enabled = !nextAudioOnly)
        _snapshot.update {
            it.copy(
                isAudioOnly = nextAudioOnly,
                qualityLabel = if (nextAudioOnly) "LIVE \uD83C\uDFA7" else "LIVE"
            )
        }
        return nextAudioOnly
    }

    private fun reloadCurrentWithQuality(newQuality: SettingsManager.StreamQuality) {
        val snap = _snapshot.value
        if (snap.isLocal || snap.currentUrl.isBlank()) return
        val p = player
        // Healthy Live HLS stream: toggle video track directly with zero re-buffering!
        if (snap.isLive && !snap.isLoading && snap.errorMsg == null && snap.resolvedStream?.isHls == true && p != null) {
            val nextAudioOnly = newQuality == SettingsManager.StreamQuality.AUDIO_ONLY
            liveAudioOnlyOverride = null
            applyVideoTrackEnabled(p, enabled = !nextAudioOnly)
            _snapshot.update {
                it.copy(
                    isAudioOnly = nextAudioOnly,
                    qualityLabel = if (nextAudioOnly) "LIVE \uD83C\uDFA7" else "LIVE"
                )
            }
            return
        }
        val hasPendingForUrl = snap.isLoading && pendingReloadUrl == snap.currentUrl
        val params = computeQualityReloadParams(
            hasError = snap.errorMsg != null,
            isLoading = snap.isLoading,
            currentPositionMs = p?.currentPosition ?: 0L,
            playWhenReady = p?.playWhenReady ?: true,
            pendingPositionMs = if (hasPendingForUrl) pendingReloadPosMs else -1L,
            pendingAutoPlay = if (hasPendingForUrl) pendingReloadAutoPlay else null
        )
        loadCurrentTrackInternal(
            resumeFromHistory = params.resumeFromHistory,
            explicitPositionMs = params.explicitPositionMs,
            forceRefresh = false,
            overrideQuality = newQuality,
            autoPlay = params.autoPlay
        )
    }

    private fun reloadStreamOnError(
        savedPos: Long,
        originalError: PlaybackException,
        forceMuxed: Boolean
    ) {
        val snap = _snapshot.value
        val targetUrl = snap.currentUrl
        val savedLiveAudioOverride = liveAudioOnlyOverride
        pendingReloadUrl = targetUrl
        pendingReloadPosMs = savedPos
        pendingReloadAutoPlay = true
        extractionJob?.cancel()
        _snapshot.update {
            it.copy(
                isLoading = true,
                isBuffering = false,
                errorMsg = null,
                offlineFallbackPath = null
            )
        }
        extractionJob = serviceScope.launch {
            try {
                val baseQuality = SettingsManager.getInstance(this@PlaybackService).getQuality()
                val quality = when (savedLiveAudioOverride) {
                    true -> SettingsManager.StreamQuality.AUDIO_ONLY
                    false -> if (baseQuality == SettingsManager.StreamQuality.AUDIO_ONLY) {
                        SettingsManager.StreamQuality.Q360P
                    } else {
                        baseQuality
                    }
                    null -> baseQuality
                }
                val refreshed = StreamResolver.resolve(
                    ytUrl = targetUrl,
                    quality = quality,
                    forceRefresh = !forceMuxed,
                    forceMuxedFallback = forceMuxed
                )
                if (_snapshot.value.currentUrl == targetUrl) {
                    applyResolvedStream(refreshed, snap.title, savedPos, autoPlay = true)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (_snapshot.value.currentUrl != targetUrl) return@launch
                val offlinePath = withContext(Dispatchers.IO) {
                    DownloadManager.getInstance(this@PlaybackService)
                        .findBySourceUrl(targetUrl)?.filePath
                }
                if (_snapshot.value.currentUrl != targetUrl) return@launch
                clearPendingReloadState()
                _snapshot.update {
                    it.copy(
                        isLoading = false,
                        isBuffering = false,
                        errorMsg = friendlyPlaybackError(originalError),
                        offlineFallbackPath = offlinePath
                    )
                }
            }
        }
    }

    private fun startSleepTimerInternal(durationSeconds: Long) {
        sleepTimerJob?.cancel()
        if (durationSeconds <= 0L) {
            _snapshot.update { it.copy(sleepTimerRemainingSec = 0L) }
            return
        }
        val deadlineElapsedMs = SystemClock.elapsedRealtime() + durationSeconds * 1_000L
        _snapshot.update { it.copy(sleepTimerRemainingSec = durationSeconds) }
        sleepTimerJob = serviceScope.launch {
            while (isActive) {
                val remaining = computeSleepRemainingSec(deadlineElapsedMs, SystemClock.elapsedRealtime())
                if (remaining <= 0L) break
                _snapshot.update { it.copy(sleepTimerRemainingSec = remaining) }
                delay(1_000L)
            }
            if (isActive) {
                persistCurrentPositionNow()
                player?.pause()
                _snapshot.update { it.copy(sleepTimerRemainingSec = 0L) }
            }
        }
    }

    private fun cancelSleepTimerInternal() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _snapshot.update { it.copy(sleepTimerRemainingSec = 0L) }
    }

    private fun clearPendingReloadState() {
        pendingReloadUrl = ""
        pendingReloadPosMs = -1L
        pendingReloadAutoPlay = null
    }

    private fun stopAndClearInternal(persistPosition: Boolean = true) {
        if (persistPosition) {
            persistCurrentPositionNow()
        }
        cancelSleepTimerInternal()
        extractionJob?.cancel()
        liveAudioOnlyOverride = null
        clearPendingReloadState()
        val settings = SettingsManager.getInstance(this)
        // Reset snapshot BEFORE player.stop() so synchronous onIsPlayingChanged(false) never
        // re-persists a deleted offline file's resume position or double-persists the stopped track.
        _snapshot.value = PlaybackSnapshot(
            speed = settings.getDefaultSpeed(),
            repeatOne = settings.isRepeatOneEnabled()
        )
        player?.stop()
        player?.clearMediaItems()
        forwardingPlayer?.notifyCommandsChanged()
    }

    private fun handleTrackEnded() {
        val snap = _snapshot.value
        val p = player ?: return

        val dur = p.duration.takeIf { it > 0L } ?: ((snap.resolvedStream?.durationSec ?: 0L) * 1000L)
        if (snap.isLocal && snap.currentUrl.isNotBlank()) {
            persistPositionData(
                isLocal = true,
                url = snap.currentUrl,
                title = snap.title,
                channel = snap.channel,
                thumbnailUrl = snap.thumbnailUrl,
                positionMs = dur,
                durationMs = dur,
                synchronous = false
            )
        } else if (!snap.isLocal && !snap.isLive && snap.currentUrl.isNotBlank()) {
            persistPositionData(
                isLocal = false,
                url = snap.currentUrl,
                title = snap.title,
                channel = snap.channel,
                thumbnailUrl = snap.thumbnailUrl,
                positionMs = dur,
                durationMs = dur,
                synchronous = false
            )
        }

        if (snap.playbackContext == PlaybackContext.SHORTS || snap.repeatOne) {
            p.seekTo(0L)
            p.playWhenReady = true
            p.play()
        } else if (snap.hasNext) {
            playNextInternal(persistPrevious = false)
        } else if (!snap.isLocal && SettingsManager.getInstance(this).isAutoplayNextEnabled()) {
            appendAndPlayRelatedInternal(snap, persistPrevious = false)
        }
    }

    private fun loadCurrentTrackInternal(
        resumeFromHistory: Boolean,
        explicitPositionMs: Long,
        forceRefresh: Boolean,
        overrideQuality: SettingsManager.StreamQuality? = null,
        autoPlay: Boolean = true,
        preserveLiveAudioOverride: Boolean? = null
    ) {
        val snap = _snapshot.value
        val track = snap.queue.getOrNull(snap.currentIndex) ?: return
        val url = track.url
        if (url.isBlank()) return

        autoRefreshAttempted = false
        muxedFallbackAttempted = false
        liveAudioOnlyOverride = preserveLiveAudioOverride
        pendingReloadUrl = url
        pendingReloadPosMs = if (explicitPositionMs >= 0L) explicitPositionMs else -1L
        pendingReloadAutoPlay = autoPlay

        val isLocal = url.startsWith("file://") || url.startsWith("/")
        extractionJob?.cancel()

        // Mark isLoading=true and clear previous track's channel/stream metadata BEFORE player.stop()
        // so synchronous onIsPlayingChanged(false) does not race with history persistence.
        _snapshot.update {
            loadingSnapshotForTrack(it, track)
        }
        player?.stop()
        player?.clearMediaItems()
        forwardingPlayer?.notifyCommandsChanged()

        extractionJob = serviceScope.launch {
            try {
                val p = player ?: return@launch
                if (isLocal) {
                    val uri = toLocalFileUriString(url)
                    val isM4a = uri.endsWith(".m4a", ignoreCase = true)
                    val startPosMs = when {
                        explicitPositionMs >= 0L -> explicitPositionMs
                        resumeFromHistory -> withContext(Dispatchers.IO) {
                            HistoryManager.getInstance(this@PlaybackService).getLocalPosition(url)
                        }
                        else -> 0L
                    }
                    if (_snapshot.value.currentUrl != url) return@launch
                    val meta = buildMediaMetadata(track.title, track.channel.ifBlank { "Offline" }, track.thumbnailUrl)
                    val mediaItem = MediaItem.Builder()
                        .setUri(uri)
                        .setMediaMetadata(meta)
                        .build()
                    applyVideoTrackEnabled(p, enabled = !isM4a)
                    p.setMediaItem(mediaItem)
                    p.prepare()
                    if (startPosMs > 0L) {
                        p.seekTo(startPosMs)
                    }
                    val targetSpeed = SettingsManager.getInstance(this@PlaybackService).getDefaultSpeed()
                    p.setPlaybackSpeed(targetSpeed)
                    p.playWhenReady = autoPlay
                    clearPendingReloadState()

                    _snapshot.update {
                        it.copy(
                            isLoading = false,
                            isLocal = true,
                            isAudioOnly = isM4a,
                            speed = targetSpeed,
                            qualityLabel = if (isM4a) "Offline \uD83C\uDFA7" else "Offline"
                        )
                    }
                    forwardingPlayer?.notifyCommandsChanged()
                } else {
                    val quality = overrideQuality ?: SettingsManager.getInstance(this@PlaybackService).getQuality()
                    val resolved = StreamResolver.resolve(url, quality, forceRefresh = forceRefresh)
                    if (_snapshot.value.currentUrl != url) return@launch
                    val startPosMs = when {
                        explicitPositionMs >= 0L -> explicitPositionMs
                        resumeFromHistory && !resolved.isLive && _snapshot.value.playbackContext != PlaybackContext.SHORTS ->
                            withContext(Dispatchers.IO) {
                                HistoryManager.getInstance(this@PlaybackService).getSavedPosition(url)
                            }
                        else -> 0L
                    }
                    if (_snapshot.value.currentUrl != url) return@launch
                    applyResolvedStream(resolved, track.title, startPosMs, autoPlay = autoPlay)

                    // Record initial visit in Watch History off the Main thread
                    persistPositionData(
                        isLocal = false,
                        url = url,
                        title = resolved.title.ifBlank { track.title },
                        channel = resolved.uploaderName.ifBlank { track.channel },
                        thumbnailUrl = resolved.thumbnailUrl.ifBlank { track.thumbnailUrl },
                        positionMs = startPosMs,
                        durationMs = resolved.durationSec * 1000L,
                        synchronous = false
                    )

                    // Background prefetch the next track in queue for near-instant transitions!
                    val curSnap = _snapshot.value
                    val nextTrack = curSnap.queue.getOrNull(curSnap.currentIndex + 1)
                    if (nextTrack != null) {
                        StreamResolver.prefetch(nextTrack.url, quality)
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (_snapshot.value.currentUrl != url) return@launch
                Log.e(TAG, "Stream resolution failed for $url", e)
                val offlinePath = if (!isLocal) {
                    withContext(Dispatchers.IO) {
                        DownloadManager.getInstance(this@PlaybackService).findBySourceUrl(url)?.filePath
                    }
                } else {
                    null
                }
                if (_snapshot.value.currentUrl != url) return@launch
                clearPendingReloadState()
                _snapshot.update {
                    it.copy(
                        isLoading = false,
                        isBuffering = false,
                        errorMsg = e.localizedMessage?.take(90) ?: "Could not load video",
                        offlineFallbackPath = offlinePath
                    )
                }
            }
        }
    }

    private fun applyResolvedStream(
        resolved: ResolvedStream,
        fallbackTitle: String,
        seekPosMs: Long,
        autoPlay: Boolean
    ) {
        val p = player ?: return
        val finalTitle = resolved.title.ifBlank { fallbackTitle }.ifBlank { "TicTube" }
        val finalChannel = resolved.uploaderName
        val finalThumb = resolved.thumbnailUrl
        val metadata = buildMediaMetadata(finalTitle, finalChannel, finalThumb)

        // Disable video decoding entirely in Audio-Only mode (even for live HLS!) to save battery & bandwidth
        applyVideoTrackEnabled(p, enabled = !resolved.isAudioOnly)

        val primaryItemBuilder = MediaItem.Builder()
            .setUri(resolved.primaryUrl)
            .setMediaMetadata(metadata)
        if (resolved.isHls) {
            primaryItemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
        }
        val primaryItem = primaryItemBuilder.build()

        if (!resolved.secondaryAudioUrl.isNullOrBlank() && !resolved.isHls) {
            // True 480p / 720p / 1080p adaptive playback via MergingMediaSource with clipped duration sync!
            val videoSource = ProgressiveMediaSource.Factory(dataSourceFactory)
                .createMediaSource(primaryItem)
            val audioSource = ProgressiveMediaSource.Factory(dataSourceFactory)
                .createMediaSource(MediaItem.fromUri(resolved.secondaryAudioUrl))
            val merged = MergingMediaSource(
                /* adjustPeriodTimeOffsets = */ true,
                /* clipDurations = */ true,
                videoSource,
                audioSource
            )
            p.setMediaSource(merged)
        } else {
            p.setMediaItem(primaryItem)
        }

        p.prepare()
        if (seekPosMs > 0L && !resolved.isLive) {
            p.seekTo(seekPosMs)
        }

        val currentSpeed = if (resolved.isLive) 1.0f else SettingsManager.getInstance(this).getDefaultSpeed()
        p.setPlaybackSpeed(currentSpeed)
        p.playWhenReady = autoPlay
        clearPendingReloadState()

        _snapshot.update {
            it.copy(
                isLoading = false,
                errorMsg = null,
                offlineFallbackPath = null,
                title = finalTitle,
                channel = finalChannel,
                uploaderUrl = resolved.uploaderUrl,
                uploaderAvatarUrl = resolved.uploaderAvatarUrl,
                subscriberCount = resolved.subscriberCount,
                thumbnailUrl = finalThumb,
                isLocal = false,
                isLive = resolved.isLive,
                isAudioOnly = resolved.isAudioOnly,
                isShort = it.playbackContext == PlaybackContext.SHORTS || resolved.isShort,
                qualityLabel = resolved.resolvedQualityLabel,
                speed = currentSpeed,
                resolvedStream = resolved
            )
        }
        forwardingPlayer?.notifyCommandsChanged()
    }

    private fun applyVideoTrackEnabled(p: ExoPlayer, enabled: Boolean) {
        p.trackSelectionParameters = p.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !enabled)
            .build()
    }

    private fun buildMediaMetadata(title: String, channel: String, thumbnailUrl: String): MediaMetadata {
        val builder = MediaMetadata.Builder()
            .setTitle(title.ifBlank { "TicTube" })
        if (channel.isNotBlank()) {
            builder.setArtist(channel)
            builder.setDisplayTitle(title)
            builder.setSubtitle(channel)
        }
        if (thumbnailUrl.isNotBlank() && thumbnailUrl.startsWith("http")) {
            runCatching { builder.setArtworkUri(Uri.parse(thumbnailUrl)) }
        }
        return builder.build()
    }

    private fun startHistoryTracker() {
        historyTrackerJob?.cancel()
        historyTrackerJob = serviceScope.launch {
            while (isActive) {
                delay(5_000L)
                val p = player ?: continue
                if (p.isPlaying) {
                    persistCurrentPositionNow(synchronous = false)
                    forwardingPlayer?.notifyCommandsChanged()
                }
            }
        }
    }

    private fun persistCurrentPositionNow(synchronous: Boolean = false) {
        val p = player ?: return
        val snap = _snapshot.value
        if (!shouldPersistPosition(snap)) return
        val pos = p.currentPosition
        if (pos <= 1_000L) return
        val dur = p.duration.takeIf { it > 0L } ?: ((snap.resolvedStream?.durationSec ?: 0L) * 1000L)
        persistPositionData(
            isLocal = snap.isLocal,
            url = snap.currentUrl,
            title = snap.title,
            channel = snap.channel,
            thumbnailUrl = snap.thumbnailUrl,
            positionMs = pos,
            durationMs = dur,
            synchronous = synchronous
        )
    }

    private fun persistPositionData(
        isLocal: Boolean,
        url: String,
        title: String,
        channel: String,
        thumbnailUrl: String,
        positionMs: Long,
        durationMs: Long,
        synchronous: Boolean
    ) {
        val appCtx = applicationContext
        val writeBlock = {
            val hist = HistoryManager.getInstance(appCtx)
            if (isLocal) {
                hist.saveLocalPosition(url, positionMs, durationMs)
            } else {
                hist.add(
                    url = url,
                    title = title,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    channel = channel,
                    thumbnailUrl = thumbnailUrl
                )
            }
        }
        if (synchronous) {
            writeBlock()
        } else {
            serviceScope.launch(Dispatchers.IO) { writeBlock() }
        }
    }
}
