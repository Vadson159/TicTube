package com.tictube

import android.content.Context
import android.graphics.Outline
import android.media.AudioManager
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.FileDownloadDone
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.comments.CommentsExtractor
import java.util.Date
import kotlin.math.abs

private const val SEEK_STEP_MS = 10_000L

private class JobHolder {
    var job: Job? = null
}

private fun Player.seekByMs(deltaMs: Long) {
    val upperBound = duration.takeIf { it > 0L } ?: Long.MAX_VALUE
    seekTo((currentPosition + deltaMs).coerceIn(0L, upperBound))
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun PlayerScreen(onExit: () -> Unit = {}) {
    val ctx = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val isRoundScreen = LocalConfiguration.current.isScreenRound
    val scope = rememberCoroutineScope()

    val audioMgr = remember { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val dlMgr = remember { DownloadManager.getInstance(ctx.applicationContext) }
    val favMgr = remember { FavoritesManager.getInstance(ctx.applicationContext) }
    val subMgr = remember { SubscriptionManager.getInstance(ctx.applicationContext) }
    val settMgr = remember { SettingsManager.getInstance(ctx.applicationContext) }

    val snap by PlaybackService.snapshot.collectAsState()
    val favorites by favMgr.favoritesFlow.collectAsState()
    val subscriptions by subMgr.subscriptionsFlow.collectAsState()
    val downloadEntries by dlMgr.entriesFlow.collectAsState()
    val activeDownloads by dlMgr.activeDownloadsFlow.collectAsState()
    val downloadError by dlMgr.lastErrorFlow.collectAsState()
    val activeQuality by settMgr.qualityFlow.collectAsState()

    LaunchedEffect(downloadError) {
        if (!downloadError.isNullOrBlank()) {
            Toast.makeText(ctx, downloadError, Toast.LENGTH_SHORT).show()
            dlMgr.clearError()
        }
    }

    var exoPlayer by remember { mutableStateOf(PlaybackService.player) }
    LaunchedEffect(snap.hasMedia, snap.isLoading) {
        exoPlayer = PlaybackService.player
        while (exoPlayer == null && isActive) {
            delay(60L)
            exoPlayer = PlaybackService.player
        }
    }

    val isShorts = snap.playbackContext == PlaybackContext.SHORTS
    // Always keep 2 pages so users can access Queue, Repeat, Sleep Timer even for offline downloads
    val pageCount = 2
    var isZoomed by remember(snap.currentUrl) { mutableStateOf(false) }

    val pagerState = rememberPagerState(pageCount = { pageCount })
    val volFocus = remember { FocusRequester() }
    val infoFocus = remember { FocusRequester() }

    // Transient feedback badge shown at top of player for Quality / Speed / Bookmark / Repeat / Timer
    var feedbackBadge by remember { mutableStateOf<String?>(null) }
    var feedbackTick by remember { mutableIntStateOf(0) }
    fun showFeedback(msg: String) {
        feedbackBadge = msg
        feedbackTick++
    }
    LaunchedEffect(feedbackTick) {
        if (feedbackBadge != null) {
            delay(1100L)
            feedbackBadge = null
        }
    }

    // If user is on InfoPage (page 1), pressing Back returns to Video (page 0) instead of exiting Activity
    BackHandler(enabled = pagerState.currentPage > 0) {
        scope.launch { pagerState.animateScrollToPage(0) }
    }

    // Reset pager to page 0 when switching tracks
    LaunchedEffect(snap.currentUrl) {
        if (pagerState.currentPage != 0) {
            pagerState.scrollToPage(0)
        }
    }

    // Background Shorts replenishment decoupled from currentIndex changes so rapid swiping never aborts the fetch
    val shortsFetchHolder = remember { JobHolder() }
    LaunchedEffect(isShorts) {
        if (!isShorts) {
            shortsFetchHolder.job?.cancel()
            shortsFetchHolder.job = null
        }
    }
    LaunchedEffect(isShorts, snap.currentIndex, snap.queue.size) {
        if (isShorts &&
            snap.queue.isNotEmpty() &&
            snap.currentIndex >= snap.queue.size - 3 &&
            shortsFetchHolder.job?.isActive != true
        ) {
            val existingUrls = snap.queue.mapTo(HashSet()) { it.url }
            shortsFetchHolder.job = scope.launch {
                val freshShorts = MainViewModel.fetchMoreShortsExternal(existingUrls, targetCount = 8)
                if (freshShorts.isNotEmpty()) {
                    PlaybackService.appendQueueTracks(
                        moreTracks = freshShorts.map { QueueTrack(it.videoUrl, it.title, it.channel, it.thumbnailUrl) },
                        expectedContext = PlaybackContext.SHORTS
                    )
                }
            }
        }
    }

    // Lazy comments loading with proper state machine & cancellation recovery
    var comments by remember(snap.currentUrl) { mutableStateOf<List<CommentItem>>(emptyList()) }
    var commentsExtractor by remember(snap.currentUrl) { mutableStateOf<CommentsExtractor?>(null) }
    var nextCommentsPage by remember(snap.currentUrl) { mutableStateOf<Page?>(null) }
    var commentsState by remember(snap.currentUrl) { mutableStateOf(CommentsUiState.IDLE) }
    var commentsRetryTick by remember(snap.currentUrl) { mutableIntStateOf(0) }
    var isLoadingMoreComments by remember(snap.currentUrl) { mutableStateOf(false) }
    var pendingChaptersScroll by remember(snap.currentUrl) { mutableStateOf(false) }

    val wantsComments = !snap.isLocal &&
        snap.currentUrl.isNotBlank() &&
        !snap.isLoading &&
        snap.errorMsg == null &&
        (!isShorts || pagerState.currentPage == 1)

    LaunchedEffect(snap.currentUrl, wantsComments, commentsRetryTick) {
        if (wantsComments && commentsState == CommentsUiState.IDLE) {
            try {
                // Brief yield so initial ExoPlayer media chunks arrive first
                if (pagerState.currentPage == 0) delay(900L)
                commentsState = CommentsUiState.LOADING
                val res = StreamResolver.loadInitialComments(snap.currentUrl)
                comments = res.comments
                commentsExtractor = res.extractor
                nextCommentsPage = res.nextPage
                commentsState = when (res.status) {
                    CommentsStatus.DISABLED -> CommentsUiState.DISABLED
                    CommentsStatus.ERROR -> CommentsUiState.ERROR
                    CommentsStatus.LOADED -> CommentsUiState.LOADED
                }
            } catch (e: CancellationException) {
                if (commentsState == CommentsUiState.LOADING) {
                    commentsState = CommentsUiState.IDLE
                }
                throw e
            }
        }
    }

    // Controls visibility & interaction-reset timer
    var showCtrls by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(showCtrls, interactionTick, snap.isPlaying) {
        if (showCtrls && snap.isPlaying) {
            delay(4500L)
            showCtrls = false
        }
    }

    // Download state lookup via app-scoped DownloadManager
    val resolved = snap.resolvedStream
    val dlUrl = resolved?.downloadUrl.orEmpty()
    val dlIsAudio = resolved?.isDownloadAudioOnly == true
    val dlFileNameKey = remember(snap.currentUrl, snap.title, dlIsAudio) {
        if (snap.currentUrl.isNotBlank()) dlMgr.keyFor(snap.currentUrl, snap.title, dlIsAudio) else ""
    }
    val activeDl = remember(activeDownloads, snap.currentUrl, dlFileNameKey) {
        activeDownloads[dlFileNameKey] ?: activeDownloads.values.firstOrNull {
            DownloadManager.matchesSource(it.sourceUrl, snap.currentUrl)
        }
    }
    val activeDlProgress = activeDl?.progressPct
    val isAlreadyDownloaded = remember(downloadEntries, snap.currentUrl, dlFileNameKey) {
        val currentId = FormatUtils.extractVideoId(snap.currentUrl)
        downloadEntries.any { entry ->
            entry.fileName == dlFileNameKey ||
                (snap.currentUrl.isNotBlank() && entry.sourceUrl == snap.currentUrl) ||
                (currentId.isNotEmpty() && FormatUtils.extractVideoId(entry.sourceUrl) == currentId)
        }
    }

    val isBookmarked = remember(favorites, snap.currentUrl) {
        val vId = FormatUtils.extractVideoId(snap.currentUrl).ifEmpty { snap.currentUrl }
        vId.isNotBlank() && favorites.any { (FormatUtils.extractVideoId(it.videoUrl).ifEmpty { it.videoUrl }) == vId }
    }

    val isChannelSubscribed = remember(subscriptions, snap.uploaderUrl) {
        snap.uploaderUrl.isNotBlank() && subscriptions.any {
            SubscriptionManager.normalizeUrl(it.url) == SubscriptionManager.normalizeUrl(snap.uploaderUrl)
        }
    }

    LaunchedEffect(pagerState.currentPage) {
        delay(50L)
        runCatching {
            if (pagerState.currentPage == 0) volFocus.requestFocus() else infoFocus.requestFocus()
        }
    }

    val canAdvanceNext = PlaybackService.canAdvanceNext(snap)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(if (isRoundScreen) CircleShape else RectangleShape)
            .background(Color.Black)
    ) {
        VerticalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            userScrollEnabled = !isShorts && !isZoomed && pageCount > 1
        ) { page ->
            when (page) {
                0 -> PlayerPage(
                    player = exoPlayer,
                    snap = snap,
                    isRoundScreen = isRoundScreen,
                    activeQuality = activeQuality,
                    isBookmarked = isBookmarked,
                    isDownloaded = isAlreadyDownloaded,
                    downloadProgress = activeDlProgress,
                    canAdvanceNext = canAdvanceNext,
                    showCtrls = showCtrls,
                    externalBadge = feedbackBadge,
                    audioMgr = audioMgr,
                    focusReq = volFocus,
                    onZoomStateChanged = { zoomed -> isZoomed = zoomed },
                    onToggleCtrls = {
                        showCtrls = !showCtrls
                        interactionTick++
                    },
                    onTouchInteraction = { interactionTick++ },
                    onPlayPause = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        PlaybackService.togglePlayPause()
                        interactionTick++
                    },
                    onPrev = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        PlaybackService.playPreviousSmart()
                        interactionTick++
                    },
                    onNext = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        PlaybackService.playNextOrRelated()
                        interactionTick++
                    },
                    onToggleBookmark = {
                        if (snap.currentUrl.isNotBlank() && !snap.isLocal) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val saved = favMgr.toggle(
                                VideoItem(
                                    id = FormatUtils.extractVideoId(snap.currentUrl).ifEmpty { snap.currentUrl },
                                    title = snap.title,
                                    channel = snap.channel,
                                    durationText = FormatUtils.formatDuration(resolved?.durationSec ?: 0L),
                                    thumbnailUrl = snap.thumbnailUrl,
                                    videoUrl = snap.currentUrl,
                                    isLive = snap.isLive,
                                    durationSec = resolved?.durationSec ?: 0L,
                                    isShort = snap.isShort,
                                    uploaderUrl = snap.uploaderUrl
                                )
                            )
                            showFeedback(if (saved) "Saved" else "Removed")
                        }
                        interactionTick++
                    },
                    onDownloadToggle = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        interactionTick++
                        when {
                            activeDl != null -> {
                                dlMgr.cancelDownload(activeDl.fileName)
                                showFeedback("Download cancelled")
                            }
                            isAlreadyDownloaded -> {
                                val targetUrl = snap.currentUrl
                                val targetTitle = snap.title
                                scope.launch(Dispatchers.IO) {
                                    dlMgr.deleteBySource(targetUrl, targetTitle, dlIsAudio)
                                }
                                showFeedback("Offline copy deleted")
                            }
                            dlUrl.isNotBlank() -> {
                                dlMgr.startDownload(
                                    streamUrl = dlUrl,
                                    title = snap.title,
                                    sourceUrl = snap.currentUrl,
                                    channel = snap.channel,
                                    thumbnailUrl = snap.thumbnailUrl,
                                    isAudioOnly = dlIsAudio
                                )
                                showFeedback(if (dlIsAudio) "Saving Audio\u2026" else "Saving Offline\u2026")
                            }
                        }
                    },
                    onCycleSpeed = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val next = PlaybackService.cycleSpeed(ctx)
                        showFeedback("Speed ${fmtSpeed(next)}")
                        interactionTick++
                    },
                    onCycleQuality = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val values = SettingsManager.StreamQuality.entries
                        val nextQ = values[(values.indexOf(activeQuality) + 1) % values.size]
                        PlaybackService.switchQuality(ctx, nextQ)
                        showFeedback(nextQ.shortLabel)
                        interactionTick++
                    },
                    onToggleLiveAudioOnly = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val nowAudioOnly = PlaybackService.toggleLiveAudioOnly()
                        if (nowAudioOnly != null) {
                            showFeedback(if (nowAudioOnly) "\uD83C\uDFA7 Live Audio" else "Live Video")
                        }
                        interactionTick++
                    },
                    onOpenInfo = {
                        if (pageCount > 1) {
                            pendingChaptersScroll = false
                            scope.launch { pagerState.animateScrollToPage(1) }
                        }
                    },
                    onOpenChapters = {
                        if (pageCount > 1) {
                            pendingChaptersScroll = true
                            scope.launch {
                                try {
                                    pagerState.animateScrollToPage(1)
                                } finally {
                                    if (pagerState.currentPage == 0) {
                                        pendingChaptersScroll = false
                                    }
                                }
                            }
                        }
                    },
                    onShortSwipeNext = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        PlaybackService.playNext()
                    },
                    onShortSwipePrev = {
                        if (snap.hasPrevious) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            PlaybackService.playPrevious()
                        }
                    },
                    onRetry = { PlaybackService.retryCurrent() },
                    onPlayOfflineFallback = { PlaybackService.playOfflineFallback(ctx) },
                    onFinish = onExit
                )

                1 -> InfoPage(
                    player = exoPlayer,
                    snap = snap,
                    isSubscribed = isChannelSubscribed,
                    comments = comments,
                    commentsState = commentsState,
                    hasMoreComments = nextCommentsPage != null,
                    isLoadingMoreComments = isLoadingMoreComments,
                    scrollToChapters = pendingChaptersScroll,
                    onChaptersScrollConsumed = { pendingChaptersScroll = false },
                    focusReq = infoFocus,
                    onBackToVideo = { scope.launch { pagerState.animateScrollToPage(0) } },
                    onToggleRepeat = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val on = PlaybackService.toggleRepeatOne(ctx)
                        showFeedback(if (on) "Repeat On" else "Repeat Off")
                    },
                    onCycleSleepTimer = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val mins = PlaybackService.cycleSleepTimer(ctx)
                        showFeedback(if (mins > 0) "Sleep ${mins}m" else "Sleep Off")
                    },
                    onJumpToQueueIndex = { index ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        PlaybackService.jumpToIndex(index)
                        scope.launch { pagerState.animateScrollToPage(0) }
                    },
                    onToggleSubscribe = {
                        if (snap.uploaderUrl.isNotBlank()) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            subMgr.toggle(snap.uploaderUrl, snap.channel, snap.uploaderAvatarUrl)
                        }
                    },
                    onOpenChannel = {
                        if (snap.uploaderUrl.isNotBlank()) {
                            ctx.startActivity(MainActivity.createOpenChannelIntent(ctx, snap.uploaderUrl, snap.channel))
                            onExit()
                        }
                    },
                    onSeekToChapter = { seconds ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        exoPlayer?.seekTo(seconds * 1000L)
                        scope.launch { pagerState.animateScrollToPage(0) }
                    },
                    onPlayRelated = { vid ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val related = snap.resolvedStream?.relatedVideos.orEmpty()
                        val idx = related.indexOfFirst { it.videoUrl == vid.videoUrl }.coerceAtLeast(0)
                        if (related.size > 1) {
                            PlaybackService.playQueue(
                                ctx = ctx,
                                tracks = related.map { QueueTrack(it.videoUrl, it.title, it.channel, it.thumbnailUrl) },
                                startIndex = idx,
                                playbackContext = PlaybackContext.FEED
                            )
                        } else {
                            PlaybackService.playSingle(ctx, vid.videoUrl, vid.title, vid.channel, vid.thumbnailUrl)
                        }
                        scope.launch { pagerState.animateScrollToPage(0) }
                    },
                    onRetryComments = {
                        commentsState = CommentsUiState.IDLE
                        commentsRetryTick++
                    },
                    onLoadMoreComments = {
                        val ext = commentsExtractor
                        val np = nextCommentsPage
                        val targetUrl = snap.currentUrl
                        if (ext != null && np != null && !isLoadingMoreComments) {
                            isLoadingMoreComments = true
                            scope.launch {
                                try {
                                    val more = StreamResolver.loadMoreComments(ext, np)
                                    if (PlaybackService.snapshot.value.currentUrl != targetUrl) return@launch
                                    if (more.status == CommentsStatus.ERROR) {
                                        Toast.makeText(ctx, "Could not load more comments", Toast.LENGTH_SHORT).show()
                                    } else {
                                        if (more.comments.isNotEmpty()) {
                                            comments = comments + more.comments
                                        }
                                        nextCommentsPage = more.nextPage
                                    }
                                } finally {
                                    isLoadingMoreComments = false
                                }
                            }
                        }
                    }
                )
            }
        }

        // Subtle vertical pager dots on right edge
        if (!isShorts && pageCount > 1) {
            Column(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 3.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                repeat(pageCount) { idx ->
                    Box(
                        modifier = Modifier
                            .size(4.dp)
                            .clip(CircleShape)
                            .background(if (idx == pagerState.currentPage) Color.White else Color.Gray.copy(alpha = 0.4f))
                    )
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun PlayerPage(
    player: ExoPlayer?,
    snap: PlaybackSnapshot,
    isRoundScreen: Boolean,
    activeQuality: SettingsManager.StreamQuality,
    isBookmarked: Boolean,
    isDownloaded: Boolean,
    downloadProgress: Int?,
    canAdvanceNext: Boolean,
    showCtrls: Boolean,
    externalBadge: String?,
    audioMgr: AudioManager,
    focusReq: FocusRequester,
    onZoomStateChanged: (Boolean) -> Unit,
    onToggleCtrls: () -> Unit,
    onTouchInteraction: () -> Unit,
    onPlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onToggleBookmark: () -> Unit,
    onDownloadToggle: () -> Unit,
    onCycleSpeed: () -> Unit,
    onCycleQuality: () -> Unit,
    onToggleLiveAudioOnly: () -> Unit,
    onOpenInfo: () -> Unit,
    onOpenChapters: () -> Unit,
    onShortSwipeNext: () -> Unit,
    onShortSwipePrev: () -> Unit,
    onRetry: () -> Unit,
    onPlayOfflineFallback: () -> Unit,
    onFinish: () -> Unit
) {
    val ctx = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val isShorts = snap.playbackContext == PlaybackContext.SHORTS
    val isQueue = snap.queue.size > 1

    // Rotary Volume Control (re-reads maxVol dynamically to handle speaker <-> Bluetooth switches)
    var curVol by remember { mutableIntStateOf(audioMgr.getStreamVolume(AudioManager.STREAM_MUSIC)) }
    var maxVol by remember { mutableIntStateOf(audioMgr.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)) }
    var showVolIndicator by remember { mutableStateOf(false) }
    var volTick by remember { mutableIntStateOf(0) }
    var scrollAccum by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(volTick) {
        if (showVolIndicator) {
            delay(1400L)
            showVolIndicator = false
        }
    }

    // Pinch-to-Zoom & Clamped Pan State (strictly on Video container, never on UI overlay)
    var zoomScale by remember(snap.currentUrl) { mutableFloatStateOf(1f) }
    var panOffset by remember(snap.currentUrl) { mutableStateOf(Offset.Zero) }
    var resizeMode by remember(isShorts, snap.isShort) {
        mutableIntStateOf(
            if (isShorts || snap.isShort) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
        )
    }
    var modeBadgeText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(snap.isAudioOnly) {
        if (snap.isAudioOnly) {
            zoomScale = 1f
            panOffset = Offset.Zero
        }
    }

    val isZoomedNow = !snap.isAudioOnly && zoomScale > 1.02f
    val currentOnToggleCtrls by rememberUpdatedState(onToggleCtrls)
    val currentOnPlayPause by rememberUpdatedState(onPlayPause)
    val currentOnShortSwipeNext by rememberUpdatedState(onShortSwipeNext)
    val currentOnShortSwipePrev by rememberUpdatedState(onShortSwipePrev)

    LaunchedEffect(isZoomedNow) {
        onZoomStateChanged(isZoomedNow)
    }

    LaunchedEffect(modeBadgeText) {
        if (modeBadgeText != null) {
            delay(950L)
            modeBadgeText = null
        }
    }

    // Accumulating Double-Tap Seek Feedback (-10s, -20s / +10s, +20s)
    var seekAccumSec by remember { mutableIntStateOf(0) }
    var seekTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(seekTick) {
        if (seekAccumSec != 0) {
            delay(850L)
            seekAccumSec = 0
        }
    }

    // Glanceable local clock time updated only while controls overlay is visible
    var clockText by remember { mutableStateOf(DateFormat.getTimeFormat(ctx).format(Date())) }
    LaunchedEffect(showCtrls) {
        if (!showCtrls) return@LaunchedEffect
        val fmt = DateFormat.getTimeFormat(ctx)
        while (isActive) {
            clockText = fmt.format(Date())
            delay(15_000L)
        }
    }

    // Scrubber Position & Duration Polling ONLY while controls are visible (0% CPU overhead while hidden)
    var posMs by remember(snap.currentUrl) { mutableLongStateOf(0L) }
    var durMs by remember(snap.currentUrl) { mutableLongStateOf(0L) }
    var isScrubbing by remember(snap.currentUrl) { mutableStateOf(false) }

    LaunchedEffect(showCtrls) {
        if (!showCtrls) isScrubbing = false
    }

    LaunchedEffect(showCtrls, player, snap.currentUrl, isScrubbing) {
        if (!showCtrls) return@LaunchedEffect
        while (isActive) {
            val p = player
            if (p != null && !isScrubbing) {
                posMs = p.currentPosition.coerceAtLeast(0L)
                durMs = p.duration.takeIf { it > 0L }
                    ?: ((snap.resolvedStream?.durationSec ?: 0L) * 1000L)
            }
            delay(400L)
        }
    }

    val activeChapterTitle = remember(posMs, snap.resolvedStream?.chapters) {
        val chs = snap.resolvedStream?.chapters.orEmpty()
        if (chs.isEmpty()) "" else {
            val posSec = (posMs / 1000L).toInt()
            chs.lastOrNull { it.startSeconds <= posSec }?.title.orEmpty()
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onRotaryScrollEvent { ev ->
                scrollAccum += ev.verticalScrollPixels
                maxVol = audioMgr.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                if (abs(scrollAccum) >= 65f) {
                    val dir = if (scrollAccum > 0f) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                    audioMgr.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0)
                    curVol = audioMgr.getStreamVolume(AudioManager.STREAM_MUSIC)
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    scrollAccum = 0f
                } else {
                    curVol = audioMgr.getStreamVolume(AudioManager.STREAM_MUSIC)
                }
                showVolIndicator = true
                volTick++
                true
            }
            .focusRequester(focusReq)
            .focusable()
            .pointerInput(player, snap.isLive, snap.isLoading, snap.errorMsg, snap.isAudioOnly, snap.hasMedia) {
                detectTapGestures(
                    onTap = {
                        if (snap.hasMedia && !snap.isLoading && snap.errorMsg == null) {
                            currentOnToggleCtrls()
                        }
                    },
                    onDoubleTap = { tap ->
                        if (!snap.hasMedia || snap.isLoading || snap.errorMsg != null) return@detectTapGestures
                        val third = size.width / 3f
                        when {
                            !snap.isLive && tap.x < third -> {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                player?.seekByMs(-SEEK_STEP_MS)
                                seekAccumSec = if (seekAccumSec < 0) seekAccumSec - 10 else -10
                                seekTick++
                            }
                            !snap.isLive && tap.x > third * 2f -> {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                player?.seekByMs(SEEK_STEP_MS)
                                seekAccumSec = if (seekAccumSec > 0) seekAccumSec + 10 else 10
                                seekTick++
                            }
                            snap.isAudioOnly -> {
                                currentOnPlayPause()
                            }
                            else -> {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (zoomScale > 1.02f) {
                                    zoomScale = 1f
                                    panOffset = Offset.Zero
                                    modeBadgeText = "1.0x"
                                } else {
                                    resizeMode = if (resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FIT) {
                                        modeBadgeText = "Fill"
                                        AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                    } else {
                                        modeBadgeText = "Fit"
                                        AspectRatioFrameLayout.RESIZE_MODE_FIT
                                    }
                                }
                            }
                        }
                    }
                )
            }
            .pointerInput(isShorts, isZoomedNow) {
                if (!isShorts || isZoomedNow) return@pointerInput
                var dragY = 0f
                detectVerticalDragGestures(
                    onDragStart = { dragY = 0f },
                    onVerticalDrag = { change, amount ->
                        dragY += amount
                        change.consume()
                    },
                    onDragEnd = {
                        val threshold = size.height * 0.16f
                        when {
                            -dragY > threshold -> currentOnShortSwipeNext()
                            dragY > threshold -> currentOnShortSwipePrev()
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        val boxWidthPx = with(LocalDensity.current) { maxWidth.toPx() }
        val boxHeightPx = with(LocalDensity.current) { maxHeight.toPx() }

        val transformState = rememberTransformableState { zoomChange, panChange, _ ->
            val newScale = (zoomScale * zoomChange).coerceIn(1f, 3.2f)
            zoomScale = newScale
            if (newScale > 1.01f) {
                val maxX = (boxWidthPx * (newScale - 1f)) / 2f
                val maxY = (boxHeightPx * (newScale - 1f)) / 2f
                panOffset = Offset(
                    x = (panOffset.x + panChange.x).coerceIn(-maxX, maxX),
                    y = (panOffset.y + panChange.y).coerceIn(-maxY, maxY)
                )
            } else {
                panOffset = Offset.Zero
            }
        }

        // 1. Video Surface (TextureView-backed for round clipping, zoom/pan transforms & pager smoothness)
        // OR Audio-Only Artwork View OR Empty Fallback
        if (!snap.hasMedia && !snap.isLoading && snap.errorMsg == null) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 20.dp)
            ) {
                Text(
                    text = "Nothing playing",
                    color = Color.LightGray,
                    style = MaterialTheme.typography.caption2,
                    textAlign = TextAlign.Center
                )
                CompactChip(
                    onClick = onFinish,
                    label = { Text("Back") },
                    colors = ChipDefaults.secondaryChipColors()
                )
            }
        } else if (!snap.isLoading && snap.errorMsg == null) {
            if (snap.isAudioOnly) {
                AudioArtworkStage(
                    title = snap.title,
                    channel = snap.channel,
                    thumbnailUrl = snap.thumbnailUrl
                )
            } else if (player != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .transformable(
                            state = transformState,
                            canPan = { zoomScale > 1.02f },
                            lockRotationOnZoomPan = true
                        )
                        .graphicsLayer {
                            scaleX = zoomScale
                            scaleY = zoomScale
                            translationX = panOffset.x
                            translationY = panOffset.y
                        }
                ) {
                    AndroidView(
                        factory = { c ->
                            (LayoutInflater.from(c).inflate(R.layout.view_player_texture, FrameLayout(c), false) as PlayerView).apply {
                                this.player = player
                                useController = false
                                isClickable = false
                                isFocusable = false
                                keepScreenOn = snap.isPlaying || snap.isBuffering
                                this.resizeMode = resizeMode
                                if (isRoundScreen) {
                                    clipToOutline = true
                                    outlineProvider = object : ViewOutlineProvider() {
                                        override fun getOutline(view: View, outline: Outline) {
                                            outline.setOval(0, 0, view.width, view.height)
                                        }
                                    }
                                }
                            }
                        },
                        update = { view ->
                            if (view.player !== player) view.player = player
                            if (view.resizeMode != resizeMode) view.resizeMode = resizeMode
                            val shouldKeepOn = snap.isPlaying || snap.isBuffering
                            if (view.keepScreenOn != shouldKeepOn) view.keepScreenOn = shouldKeepOn
                        },
                        onRelease = { view ->
                            view.player = null
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }

        // 2. Mid-playback Buffering Spinner
        if (snap.isBuffering && !snap.isLoading && snap.errorMsg == null) {
            CircularProgressIndicator(
                indicatorColor = BrandRed,
                trackColor = Color.Transparent,
                strokeWidth = 3.dp,
                modifier = Modifier.size(34.dp)
            )
        }

        // 3. Double-Tap Seek Feedback Overlay
        if (seekAccumSec != 0) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.28f))) {
                val isRewind = seekAccumSec < 0
                val align = if (isRewind) Alignment.CenterStart else Alignment.CenterEnd
                val icon = if (isRewind) Icons.Rounded.FastRewind else Icons.Rounded.FastForward
                val label = if (isRewind) "${seekAccumSec}s" else "+${seekAccumSec}s"
                Column(
                    modifier = Modifier.align(align).padding(horizontal = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(icon, null, tint = Color.White, modifier = Modifier.size(28.dp))
                    Text(label, color = Color.White, style = MaterialTheme.typography.caption2)
                }
            }
        }

        // 4. Resize / Action Feedback / Live / Sleep Timer Top Badge
        val topBadge = modeBadgeText ?: externalBadge
        if (topBadge != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 16.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(topBadge, color = Color.White, style = MaterialTheme.typography.caption3)
            }
        } else if (!snap.isLoading && snap.errorMsg == null && !showCtrls) {
            val statusTop = buildString {
                if (snap.isLive) append("\uD83D\uDD34 LIVE")
                if (snap.sleepTimerRemainingSec > 0L) {
                    if (isNotEmpty()) append(" \u2022 ")
                    append("\uD83C\uDF19 ${FormatUtils.formatTimerBadge(snap.sleepTimerRemainingSec)}")
                }
            }
            if (statusTop.isNotBlank()) {
                Text(
                    text = statusTop,
                    color = if (snap.isLive) Color(0xFFFF4444) else Color(0xFF90CAF9),
                    style = MaterialTheme.typography.caption3,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 14.dp)
                )
            }
        }

        // 5. Rotary Volume Ring
        if (showVolIndicator) {
            CircularProgressIndicator(
                progress = curVol.toFloat() / maxVol.toFloat(),
                modifier = Modifier.fillMaxSize(),
                strokeWidth = 3.dp,
                indicatorColor = BrandRed,
                trackColor = Color.White.copy(alpha = 0.15f)
            )
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 10.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black.copy(alpha = 0.7f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, tint = Color.White, modifier = Modifier.size(13.dp))
                Text("${(curVol * 100) / maxVol}%", color = Color.White, style = MaterialTheme.typography.caption3)
            }
        }

        // 6. Initial Stream Loading State
        if (snap.isLoading) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 20.dp)
            ) {
                CircularProgressIndicator(
                    indicatorColor = BrandRed,
                    trackColor = Color.DarkGray,
                    modifier = Modifier.size(44.dp)
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = snap.title.ifBlank { "Loading\u2026" },
                    color = Color.White,
                    style = MaterialTheme.typography.caption2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
                if (snap.channel.isNotBlank()) {
                    Text(
                        text = snap.channel,
                        color = Color.Gray,
                        style = MaterialTheme.typography.caption3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // 7. Error State with Retry, Offline Fallback (if downloaded), & Back
        if (snap.errorMsg != null && !snap.isLoading) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.padding(horizontal = 18.dp)
            ) {
                Icon(Icons.Rounded.Warning, null, tint = Color(0xFFFF6B6B), modifier = Modifier.size(24.dp))
                Text(
                    text = snap.errorMsg,
                    color = Color.White,
                    style = MaterialTheme.typography.caption3,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
                if (!snap.offlineFallbackPath.isNullOrBlank()) {
                    CompactChip(
                        onClick = onPlayOfflineFallback,
                        label = { Text("Play Offline") },
                        colors = ChipDefaults.chipColors(backgroundColor = Color(0xFF2E7D32))
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CompactChip(
                        onClick = onRetry,
                        label = { Text("Retry") },
                        colors = ChipDefaults.chipColors(backgroundColor = BrandRed)
                    )
                    CompactChip(
                        onClick = onFinish,
                        label = { Text("Back") },
                        colors = ChipDefaults.secondaryChipColors()
                    )
                }
            }
        }

        // 8. Interactive Player Controls Overlay
        if (showCtrls && !snap.isLoading && snap.errorMsg == null && player != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.66f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            start = if (isRoundScreen) 18.dp else 14.dp,
                            end = if (isRoundScreen) 18.dp else 14.dp,
                            top = if (isRoundScreen) 18.dp else 12.dp,
                            bottom = if (isRoundScreen) 24.dp else 12.dp
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    // Top Clock, Queue Counter, Quality, Repeat & Sleep Indicators + Title
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val metaParts = buildList {
                            if (clockText.isNotBlank()) add(clockText)
                            if (snap.isLive) add(if (snap.isAudioOnly) "\uD83D\uDD34 LIVE \uD83C\uDFA7" else "\uD83D\uDD34 LIVE")
                            if (isQueue) add("${snap.currentIndex + 1}/${snap.queue.size}")
                            if (!snap.isLive && snap.qualityLabel.isNotBlank()) add(snap.qualityLabel)
                            if (snap.repeatOne) add("\uD83D\uDD02")
                            if (snap.sleepTimerRemainingSec > 0L) {
                                add("\uD83C\uDF19 ${FormatUtils.formatTimerBadge(snap.sleepTimerRemainingSec)}")
                            }
                        }
                        if (metaParts.isNotEmpty()) {
                            Text(
                                text = metaParts.joinToString(" \u2022 "),
                                color = Color(0xFFCCCCCC),
                                style = MaterialTheme.typography.caption3.copy(fontSize = 9.sp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = if (isRoundScreen) 24.dp else 6.dp)
                            )
                        }
                        Text(
                            text = snap.title,
                            color = Color.White,
                            style = MaterialTheme.typography.caption2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = if (isRoundScreen) 14.dp else 6.dp)
                        )
                    }

                    // Center Transport Row: Prev | Play/Pause | Next
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onPrev,
                            modifier = Modifier.size(34.dp),
                            colors = ButtonDefaults.buttonColors(backgroundColor = Color.White.copy(alpha = 0.18f))
                        ) {
                            Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous", tint = Color.White, modifier = Modifier.size(18.dp))
                        }

                        Button(
                            onClick = onPlayPause,
                            modifier = Modifier.size(48.dp),
                            colors = ButtonDefaults.buttonColors(backgroundColor = BrandRed)
                        ) {
                            Icon(
                                imageVector = if (snap.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = "Play/Pause",
                                tint = Color.White,
                                modifier = Modifier.size(26.dp)
                            )
                        }

                        Button(
                            onClick = onNext,
                            enabled = canAdvanceNext,
                            modifier = Modifier.size(34.dp),
                            colors = ButtonDefaults.buttonColors(
                                backgroundColor = if (canAdvanceNext) Color.White.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.06f)
                            )
                        ) {
                            Icon(
                                Icons.Rounded.SkipNext,
                                contentDescription = "Next",
                                tint = if (canAdvanceNext) Color.White else Color.Gray,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    // Scrubber + Clickable Active Chapter + Action Strip
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (activeChapterTitle.isNotBlank() && !snap.isLive) {
                            Text(
                                text = "\uD83D\uDCD1 $activeChapterTitle",
                                style = MaterialTheme.typography.caption3.copy(fontSize = 9.sp),
                                color = Color(0xFF81D4FA),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .padding(horizontal = 12.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.White.copy(alpha = 0.12f))
                                    .clickable {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onOpenChapters()
                                    }
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }

                        if (!snap.isLive && durMs > 0L) {
                            PlayerSeekBar(
                                positionMs = posMs,
                                durationMs = durMs,
                                onScrubMove = { target ->
                                    isScrubbing = true
                                    posMs = target
                                    onTouchInteraction()
                                },
                                onScrubCommit = { target ->
                                    player.seekTo(target)
                                    posMs = target
                                    isScrubbing = false
                                    onTouchInteraction()
                                },
                                onScrubCancel = {
                                    isScrubbing = false
                                }
                            )
                        }

                        // Compact Circular Action Strip (Bookmark, Download, Speed, Quality/Live Audio, Info/Queue)
                        Row(
                            modifier = Modifier
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = if (isRoundScreen) 16.dp else 0.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (!snap.isLocal) {
                                SmallControlPill(
                                    onClick = onToggleBookmark,
                                    active = isBookmarked
                                ) {
                                    Icon(
                                        imageVector = if (isBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                                        contentDescription = "Save",
                                        tint = if (isBookmarked) Color(0xFFFFD54F) else Color.White,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }

                            if (!snap.isLocal && !snap.isLive && snap.resolvedStream?.downloadUrl?.isNotBlank() == true) {
                                SmallControlPill(
                                    onClick = onDownloadToggle,
                                    active = downloadProgress != null || isDownloaded
                                ) {
                                    when {
                                        downloadProgress != null && downloadProgress >= 0 -> Text(
                                            text = "$downloadProgress%",
                                            style = MaterialTheme.typography.caption3.copy(fontSize = 9.sp),
                                            color = Color(0xFF69F0AE)
                                        )
                                        downloadProgress != null -> Text(
                                            text = "\u2026",
                                            style = MaterialTheme.typography.caption3.copy(fontSize = 9.sp),
                                            color = Color(0xFF69F0AE)
                                        )
                                        isDownloaded -> Icon(
                                            Icons.Rounded.FileDownloadDone,
                                            contentDescription = "Downloaded",
                                            tint = Color(0xFF69F0AE),
                                            modifier = Modifier.size(14.dp)
                                        )
                                        else -> Icon(
                                            Icons.Rounded.Download,
                                            contentDescription = "Download",
                                            tint = Color.White,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }

                            if (!snap.isLive) {
                                SmallControlPill(onClick = onCycleSpeed, active = snap.speed != 1.0f) {
                                    Text(
                                        text = fmtSpeed(snap.speed),
                                        style = MaterialTheme.typography.caption3.copy(fontSize = 10.sp),
                                        color = Color.White
                                    )
                                }
                            }

                            if (!snap.isLocal && !snap.isLive) {
                                SmallControlPill(
                                    onClick = onCycleQuality,
                                    active = activeQuality == SettingsManager.StreamQuality.AUDIO_ONLY
                                ) {
                                    if (activeQuality == SettingsManager.StreamQuality.AUDIO_ONLY) {
                                        Icon(Icons.Rounded.MusicNote, null, tint = Color(0xFF81D4FA), modifier = Modifier.size(14.dp))
                                    } else {
                                        Text(
                                            text = activeQuality.shortLabel,
                                            style = MaterialTheme.typography.caption3.copy(fontSize = 9.sp),
                                            color = Color.White
                                        )
                                    }
                                }
                            } else if (!snap.isLocal && snap.isLive) {
                                SmallControlPill(
                                    onClick = onToggleLiveAudioOnly,
                                    active = snap.isAudioOnly
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.MusicNote,
                                            contentDescription = if (snap.isAudioOnly) "Switch to Live Video" else "Switch to Live Audio",
                                            tint = if (snap.isAudioOnly) Color(0xFF81D4FA) else Color.White,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = if (snap.isAudioOnly) "Audio" else "Video",
                                            style = MaterialTheme.typography.caption3.copy(fontSize = 9.sp),
                                            color = if (snap.isAudioOnly) Color(0xFF81D4FA) else Color.White
                                        )
                                    }
                                }
                            }

                            SmallControlPill(onClick = onOpenInfo, active = false) {
                                Icon(
                                    imageVector = if (snap.isLocal) Icons.AutoMirrored.Rounded.QueueMusic else Icons.Rounded.Info,
                                    contentDescription = "Info & Queue",
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallControlPill(
    onClick: () -> Unit,
    active: Boolean,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .height(30.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(if (active) Color(0xFF383842) else Color.White.copy(alpha = 0.16f))
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
private fun PlayerSeekBar(
    positionMs: Long,
    durationMs: Long,
    onScrubMove: (Long) -> Unit,
    onScrubCommit: (Long) -> Unit,
    onScrubCancel: () -> Unit
) {
    val safeDur = durationMs.coerceAtLeast(1L)
    val fraction = (positionMs.toFloat() / safeDur.toFloat()).coerceIn(0f, 1f)
    val currentOnScrubMove by rememberUpdatedState(onScrubMove)
    val currentOnScrubCommit by rememberUpdatedState(onScrubCommit)
    val currentOnScrubCancel by rememberUpdatedState(onScrubCancel)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(18.dp)
                .pointerInput(safeDur) {
                    detectTapGestures { offset ->
                        if (size.width <= 0) return@detectTapGestures
                        val f = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        currentOnScrubCommit((f * safeDur).toLong())
                    }
                }
                .pointerInput(safeDur) {
                    var targetMs = positionMs
                    var dragActive = false
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            if (size.width <= 0) return@detectHorizontalDragGestures
                            dragActive = true
                            val f = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            targetMs = (f * safeDur).toLong()
                            currentOnScrubMove(targetMs)
                        },
                        onHorizontalDrag = { change, _ ->
                            if (size.width <= 0) return@detectHorizontalDragGestures
                            dragActive = true
                            val f = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                            targetMs = (f * safeDur).toLong()
                            currentOnScrubMove(targetMs)
                            change.consume()
                        },
                        onDragEnd = {
                            if (dragActive) currentOnScrubCommit(targetMs) else currentOnScrubCancel()
                            dragActive = false
                        },
                        onDragCancel = {
                            dragActive = false
                            currentOnScrubCancel()
                        }
                    )
                },
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.28f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction)
                        .fillMaxHeight()
                        .background(BrandRed)
                )
            }
        }
        Text(
            text = "${FormatUtils.formatMillis(positionMs)} / ${FormatUtils.formatMillis(safeDur)}",
            style = MaterialTheme.typography.caption3.copy(fontSize = 9.sp),
            color = Color(0xFFDDDDDD)
        )
    }
}

@Composable
private fun AudioArtworkStage(
    title: String,
    channel: String,
    thumbnailUrl: String
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF101216)),
        contentAlignment = Alignment.Center
    ) {
        if (thumbnailUrl.isNotBlank()) {
            AsyncImage(
                model = thumbnailUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(0.22f)
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 22.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF24262E)),
                contentAlignment = Alignment.Center
            ) {
                if (thumbnailUrl.isNotBlank()) {
                    AsyncImage(
                        model = thumbnailUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(Icons.Rounded.MusicNote, null, tint = BrandRed, modifier = Modifier.size(30.dp))
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.caption2,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Text(
                text = if (channel.isNotBlank()) "\uD83C\uDFA7 $channel" else "\uD83C\uDFA7 Audio Mode",
                style = MaterialTheme.typography.caption3,
                color = Color(0xFF81D4FA),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
