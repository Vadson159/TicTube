package com.tictube

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subscriptions
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.foundation.rotary.rotaryScrollable
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.material.Vignette
import androidx.wear.compose.material.VignettePosition
import coil.compose.AsyncImage
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun MainScreen(
    viewModel: MainViewModel = viewModel(),
    channelDeepLink: ChannelDeepLink? = null,
    onDeepLinkConsumed: () -> Unit = {}
) {
    val ui by viewModel.ui.collectAsState()
    val mode by viewModel.mode.collectAsState()
    val header by viewModel.header.collectAsState()
    val channelInfo by viewModel.channelInfo.collectAsState()
    val activeTags by viewModel.activeTags.collectAsState()
    val canGoBack by viewModel.canGoBack.collectAsState()
    val activeQuery by viewModel.activeQuery.collectAsState()
    val searchFilter by viewModel.searchFilter.collectAsState()
    val searchDraft by viewModel.searchDraft.collectAsState()
    val suggestions by viewModel.suggestions.collectAsState()
    val isPaging by viewModel.isPagingFlow.collectAsState()
    val scrollTarget by viewModel.scrollTarget.collectAsState()
    val vmToast by viewModel.toastMessage.collectAsState()

    val quality by viewModel.settingsMgr.qualityFlow.collectAsState()
    val account by viewModel.settingsMgr.accountFlow.collectAsState()
    val recentSearches by viewModel.settingsMgr.recentSearchesFlow.collectAsState()
    val autoplayNext by viewModel.settingsMgr.autoplayNextFlow.collectAsState()
    val repeatOne by viewModel.settingsMgr.repeatOneFlow.collectAsState()
    val defaultSpeed by viewModel.settingsMgr.defaultSpeedFlow.collectAsState()

    val playbackSnap by PlaybackService.snapshot.collectAsState()
    val subscriptions by viewModel.subMgr.subscriptionsFlow.collectAsState()
    val favorites by viewModel.favMgr.favoritesFlow.collectAsState()
    val historyEntries by viewModel.histMgr.historyFlow.collectAsState()
    val downloadEntries by viewModel.dlMgr.entriesFlow.collectAsState()
    val activeDownloads by viewModel.dlMgr.activeDownloadsFlow.collectAsState()
    val downloadError by viewModel.dlMgr.lastErrorFlow.collectAsState()

    val bookmarkedIds = remember(favorites) {
        favorites.mapTo(HashSet()) { FormatUtils.extractVideoId(it.videoUrl).ifEmpty { it.videoUrl } }
    }
    val downloadedIds = remember(downloadEntries) {
        downloadEntries.mapNotNullTo(HashSet()) { entry ->
            FormatUtils.extractVideoId(entry.sourceUrl).takeIf { it.isNotEmpty() }
                ?: entry.sourceUrl.takeIf { it.isNotBlank() }
        }
    }
    val historyProgressById = remember(historyEntries) {
        historyEntries.associate { FormatUtils.extractVideoId(it.url).ifEmpty { it.url } to it.progressFraction }
    }
    val subscribedNormUrls = remember(subscriptions) {
        subscriptions.mapTo(HashSet()) { SubscriptionManager.normalizeUrl(it.url) }
    }

    val listState = rememberScalingLazyListState()
    val focus = remember { FocusRequester() }
    val ctx = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val keyboardController = LocalSoftwareKeyboardController.current

    // Native Android 13+ POST_NOTIFICATIONS permission check
    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // Available watch storage queried off Main thread whenever Offline screen opens or files change
    var availableStorageBytes by remember { mutableLongStateOf(0L) }
    LaunchedEffect(mode, downloadEntries) {
        if (mode == ScreenMode.DOWNLOADS) {
            availableStorageBytes = withContext(Dispatchers.IO) {
                viewModel.dlMgr.availableStorageBytes()
            }
        }
    }

    // 2-tap safety confirmations for destructive actions on small watch screens
    var confirmLogout by remember { mutableStateOf(false) }
    LaunchedEffect(confirmLogout) {
        if (confirmLogout) {
            delay(3500L)
            confirmLogout = false
        }
    }
    var confirmClearHistory by remember { mutableStateOf(false) }
    LaunchedEffect(confirmClearHistory) {
        if (confirmClearHistory) {
            delay(3500L)
            confirmClearHistory = false
        }
    }
    var confirmClearFavorites by remember { mutableStateOf(false) }
    LaunchedEffect(confirmClearFavorites) {
        if (confirmClearFavorites) {
            delay(3500L)
            confirmClearFavorites = false
        }
    }
    var confirmDeleteFileName by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(confirmDeleteFileName) {
        if (confirmDeleteFileName != null) {
            delay(3500L)
            confirmDeleteFileName = null
        }
    }

    LaunchedEffect(downloadError) {
        if (!downloadError.isNullOrBlank()) {
            Toast.makeText(ctx, downloadError, Toast.LENGTH_SHORT).show()
            viewModel.dlMgr.clearError()
        }
    }

    LaunchedEffect(vmToast) {
        if (!vmToast.isNullOrBlank()) {
            Toast.makeText(ctx, vmToast, Toast.LENGTH_SHORT).show()
            viewModel.clearToastMessage()
        }
    }

    // Track scroll position smoothly without triggering recompositions so Back restores exact feed offset
    LaunchedEffect(listState) {
        snapshotFlow { listState.centerItemIndex to listState.centerItemScrollOffset }
            .collect { (idx, off) ->
                viewModel.updateScrollPosition(idx, off)
            }
    }

    BackHandler(enabled = canGoBack) {
        viewModel.goBack()
    }

    LaunchedEffect(scrollTarget) {
        if (scrollTarget.epoch > 0) {
            runCatching { listState.scrollToItem(scrollTarget.index, scrollTarget.offset) }
        }
    }

    LaunchedEffect(channelDeepLink) {
        if (channelDeepLink != null) {
            viewModel.loadChannel(channelDeepLink.url, channelDeepLink.name)
            onDeepLinkConsumed()
        }
    }

    val speechLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { viewModel.search(it) }
        }
    }

    fun launchVoiceSearch() {
        try {
            speechLauncher.launch(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Search YouTube")
                }
            )
        } catch (_: Exception) {
            viewModel.openSearchScreen()
        }
    }

    val gso = remember {
        GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(AuthManager.YOUTUBE_READONLY_SCOPE))
            .build()
    }
    val googleSignInClient = remember { GoogleSignIn.getClient(ctx, gso) }
    val authLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        try {
            val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
            val acc = task.getResult(ApiException::class.java)
            val accountName = acc?.account?.name ?: acc?.email
            if (!accountName.isNullOrBlank()) {
                viewModel.handleSignIn(accountName)
                Toast.makeText(ctx, "Connected: $accountName", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(ctx, "Sign-in cancelled", Toast.LENGTH_SHORT).show()
            }
        } catch (e: ApiException) {
            val msg = when (e.statusCode) {
                12501 -> "Sign-in cancelled"
                10, 12500 -> "Auth error (${e.statusCode}): check SHA-1 in Cloud Console"
                else -> "Sign-in error (${e.statusCode})"
            }
            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(ctx, "Auth error: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // Reactive UI resolution for local library screens so edits in PlayerScreen reflect immediately
    val effectiveUi: UiState = when (mode) {
        ScreenMode.FAVORITES -> if (favorites.isEmpty()) {
            UiState.Error("No saved videos yet.\nTap bookmark on any video to save.")
        } else {
            UiState.Videos(favorites)
        }
        ScreenMode.HISTORY -> if (historyEntries.isEmpty()) {
            UiState.Error("No watch history yet.")
        } else {
            UiState.History(historyEntries)
        }
        ScreenMode.DOWNLOADS -> if (downloadEntries.isEmpty() && activeDownloads.isEmpty()) {
            UiState.Error("No offline downloads yet.")
        } else {
            UiState.Downloads(downloadEntries)
        }
        ScreenMode.SUBSCRIPTIONS -> when {
            ui is UiState.Loading -> ui
            subscriptions.isNotEmpty() -> UiState.Channels(subscriptions)
            ui is UiState.Error -> ui
            else -> UiState.Error("No subscriptions yet.\nSign in or subscribe from any video/channel.")
        }
        else -> ui
    }

    val loadedVideoCount = (effectiveUi as? UiState.Videos)?.videos?.size ?: 0
    val isAtBottom by remember {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            val lastVisibleItem = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisibleItem >= totalItems - 4 && totalItems > 2
        }
    }
    LaunchedEffect(isAtBottom, mode, loadedVideoCount) {
        if (isAtBottom && mode.canPageVideos() && loadedVideoCount > 0) {
            viewModel.loadMore()
        }
    }

    val versionName = remember(ctx) {
        runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "2.1"
    }

    Scaffold(
        timeText = { TimeText() },
        vignette = { Vignette(vignettePosition = VignettePosition.TopAndBottom) },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) }
    ) {
        ScalingLazyColumn(
            state = listState,
            rotaryScrollableBehavior = null,
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0F0F0F))
                .rotaryScrollable(
                    behavior = RotaryScrollableDefaults.behavior(listState),
                    focusRequester = focus
                )
        ) {
            when (mode) {
                ScreenMode.TAGS -> topicsSection(
                    activeTags = activeTags,
                    haptics = haptics,
                    onApply = { viewModel.loadMixedFeed(true) },
                    onToggleTag = { viewModel.toggleTag(it) }
                )

                ScreenMode.SEARCH -> searchSection(
                    searchDraft = searchDraft,
                    suggestions = suggestions,
                    recentSearches = recentSearches,
                    keyboardController = keyboardController,
                    onBack = { viewModel.goBack() },
                    onDraftChange = { viewModel.updateSearchDraft(it) },
                    onSubmitSearch = { viewModel.search(it) },
                    onVoiceSearch = { launchVoiceSearch() },
                    onRemoveRecent = { viewModel.settingsMgr.removeRecentSearch(it) },
                    onClearRecent = { viewModel.settingsMgr.clearRecentSearches() }
                )

                ScreenMode.SETTINGS -> settingsSection(
                    quality = quality,
                    autoplayNext = autoplayNext,
                    repeatOne = repeatOne,
                    defaultSpeed = defaultSpeed,
                    sleepTimerRemainingSec = playbackSnap.sleepTimerRemainingSec,
                    activeTagsCount = activeTags.size,
                    account = account,
                    confirmLogout = confirmLogout,
                    versionName = versionName,
                    haptics = haptics,
                    onBack = { viewModel.goBack() },
                    onSelectQuality = { PlaybackService.switchQuality(ctx, it) },
                    onToggleAutoplay = { viewModel.settingsMgr.toggleAutoplayNext() },
                    onToggleRepeat = { PlaybackService.toggleRepeatOne(ctx) },
                    onCycleSpeed = {
                        val next = PlaybackService.cycleSpeed(ctx)
                        Toast.makeText(ctx, "Speed: ${fmtSpeed(next)}", Toast.LENGTH_SHORT).show()
                    },
                    onCycleSleepTimer = {
                        val mins = PlaybackService.cycleSleepTimer(ctx)
                        val label = if (mins > 0) "Sleep timer: ${mins}m" else "Sleep timer off"
                        Toast.makeText(ctx, label, Toast.LENGTH_SHORT).show()
                    },
                    onOpenTopics = { viewModel.showTags() },
                    onSignIn = { authLauncher.launch(googleSignInClient.signInIntent) },
                    onLogoutClick = {
                        if (!confirmLogout) {
                            confirmLogout = true
                        } else {
                            confirmLogout = false
                            googleSignInClient.signOut()
                            viewModel.logout()
                            Toast.makeText(ctx, "Logged out", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onClearCaches = {
                        viewModel.clearAllCaches(ctx)
                        Toast.makeText(ctx, "Streams & image cache cleared", Toast.LENGTH_SHORT).show()
                    }
                )

                else -> {
                    // Top Search + Voice Bar on FEED, or Back Chip on sub-screens
                    if (mode == ScreenMode.FEED && activeQuery.isBlank()) {
                        item(key = "home_search_bar") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Chip(
                                    onClick = { viewModel.openSearchScreen() },
                                    label = { Text("Search", maxLines = 1) },
                                    icon = { Icon(Icons.Rounded.Search, null, tint = Color.White, modifier = Modifier.size(18.dp)) },
                                    colors = ChipDefaults.chipColors(backgroundColor = BrandRed),
                                    modifier = Modifier.weight(1f).height(42.dp)
                                )
                                Button(
                                    onClick = { launchVoiceSearch() },
                                    modifier = Modifier.size(42.dp),
                                    colors = ButtonDefaults.buttonColors(backgroundColor = SurfaceElevated)
                                ) {
                                    Icon(Icons.Rounded.Mic, contentDescription = "Voice Search", tint = Color.White, modifier = Modifier.size(20.dp))
                                }
                            }
                        }

                        if (playbackSnap.hasMedia) {
                            item(key = "now_playing_card") {
                                NowPlayingCard(
                                    playbackSnap = playbackSnap,
                                    onOpenPlayer = { ctx.startActivity(PlayerActivity.newResumeIntent(ctx)) },
                                    onPrimaryAction = {
                                        when {
                                            playbackSnap.isLoading -> ctx.startActivity(PlayerActivity.newResumeIntent(ctx))
                                            playbackSnap.errorMsg != null -> PlaybackService.retryCurrent()
                                            else -> PlaybackService.togglePlayPause()
                                        }
                                    },
                                    onStop = { PlaybackService.stopAndClear() }
                                )
                            }
                        }

                        // Compact 2x3 Wear OS Quick-Dock
                        item(key = "quick_dock_row_1") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly
                            ) {
                                QuickNavButton(Icons.Rounded.Bolt, "Shorts", tint = Color(0xFFFFD54F)) { viewModel.showShorts() }
                                QuickNavButton(Icons.Rounded.Favorite, "Subs", tint = Color(0xFFFF6B6B)) { viewModel.showSubscriptions() }
                                QuickNavButton(Icons.Rounded.Bookmark, "Saved", tint = Color(0xFF81D4FA)) { viewModel.showFavorites() }
                            }
                        }
                        item(key = "quick_dock_row_2") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly
                            ) {
                                QuickNavButton(Icons.Rounded.History, "History") { viewModel.showHistory() }
                                QuickNavButton(Icons.Rounded.Download, "Offline") { viewModel.showDownloads() }
                                QuickNavButton(Icons.Rounded.Settings, quality.shortLabel) { viewModel.showSettings() }
                            }
                        }
                    } else {
                        item(key = "subscreen_nav_row") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Chip(
                                    onClick = { viewModel.goBack() },
                                    label = { Text("Back") },
                                    icon = { Icon(Icons.AutoMirrored.Rounded.ArrowBack, null) },
                                    colors = ChipDefaults.secondaryChipColors(),
                                    modifier = Modifier.weight(1f).height(40.dp)
                                )
                                if (mode == ScreenMode.FEED && activeQuery.isNotBlank()) {
                                    Button(
                                        onClick = { viewModel.openSearchScreen() },
                                        modifier = Modifier.size(40.dp),
                                        colors = ButtonDefaults.buttonColors(backgroundColor = BrandRed)
                                    ) {
                                        Icon(Icons.Rounded.Search, null, tint = Color.White, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }

                    // Channel Header or Section Header
                    val chInfo = channelInfo
                    if (mode == ScreenMode.CHANNEL && chInfo != null) {
                        val isSub = subscribedNormUrls.contains(SubscriptionManager.normalizeUrl(chInfo.url))
                        channelHeaderSection(
                            channelInfo = chInfo,
                            isSubscribed = isSub,
                            haptics = haptics,
                            onToggleSubscribe = { viewModel.subMgr.toggle(chInfo.url, chInfo.name, chInfo.avatarUrl) },
                            onSelectTab = { viewModel.switchChannelTab(it) }
                        )
                    } else {
                        item(key = "section_header") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = header,
                                    style = MaterialTheme.typography.caption1,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (mode == ScreenMode.FEED && activeQuery.isBlank()) {
                                    Spacer(Modifier.width(4.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .clickable { viewModel.showTags() },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Rounded.Tune, contentDescription = "Topics", tint = Color.LightGray, modifier = Modifier.size(16.dp))
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .clickable { viewModel.loadMixedFeed(true) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = Color.LightGray, modifier = Modifier.size(16.dp))
                                    }
                                } else if (mode == ScreenMode.SUBS_FEED) {
                                    Spacer(Modifier.width(4.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .clickable { viewModel.retry() },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh", tint = Color.LightGray, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                    }

                    // Search Result Filter Chips (All | Videos | Channels | Playlists)
                    if (mode == ScreenMode.FEED && activeQuery.isNotBlank()) {
                        item(key = "search_filter_chips") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                SearchFilter.entries.forEach { filter ->
                                    val selected = searchFilter == filter
                                    CompactChip(
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            viewModel.setSearchFilter(filter)
                                        },
                                        label = { Text(filter.label) },
                                        colors = if (selected) {
                                            ChipDefaults.chipColors(backgroundColor = BrandRed)
                                        } else {
                                            ChipDefaults.secondaryChipColors()
                                        }
                                    )
                                }
                            }
                        }
                    }

                    // Library & Subscriptions Screen Actions
                    libraryActionsSection(
                        mode = mode,
                        account = account,
                        subscriptionsCount = subscriptions.size,
                        favorites = favorites,
                        historyNotEmpty = historyEntries.isNotEmpty(),
                        downloadEntries = downloadEntries,
                        activeDownloads = activeDownloads,
                        availableStorageBytes = availableStorageBytes,
                        confirmClearFavorites = confirmClearFavorites,
                        confirmClearHistory = confirmClearHistory,
                        haptics = haptics,
                        onOpenSubsFeed = { viewModel.showSubscriptionsFeed() },
                        onSyncOrConnectSubs = {
                            if (account.isBlank()) {
                                authLauncher.launch(googleSignInClient.signInIntent)
                            } else {
                                viewModel.showSubscriptions(forceApiSync = true)
                            }
                        },
                        onPlayFavoritesQueue = { tracks ->
                            PlaybackService.playQueue(ctx, tracks, 0, PlaybackContext.FAVORITES)
                            ctx.startActivity(PlayerActivity.newResumeIntent(ctx))
                        },
                        onClearFavoritesClick = {
                            if (!confirmClearFavorites) {
                                confirmClearFavorites = true
                            } else {
                                confirmClearFavorites = false
                                viewModel.clearFavorites()
                            }
                        },
                        onClearHistoryClick = {
                            if (!confirmClearHistory) {
                                confirmClearHistory = true
                            } else {
                                confirmClearHistory = false
                                viewModel.clearHistory()
                            }
                        },
                        onPlayDownloadsQueue = { tracks ->
                            PlaybackService.playQueue(ctx, tracks, 0, PlaybackContext.DOWNLOADS)
                            ctx.startActivity(PlayerActivity.newResumeIntent(ctx))
                        },
                        onCancelActiveDownload = { fileName -> viewModel.dlMgr.cancelDownload(fileName) }
                    )

                    // Main Content Body
                    when (val s = effectiveUi) {
                        is UiState.Loading -> item(key = "state_loading") {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(
                                    indicatorColor = BrandRed,
                                    trackColor = Color.DarkGray,
                                    strokeWidth = 3.dp,
                                    modifier = Modifier.size(30.dp)
                                )
                                Text("Loading\u2026", style = MaterialTheme.typography.caption2, color = Color.LightGray)
                            }
                        }

                        is UiState.Error -> item(key = "state_error") {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = s.message,
                                    style = MaterialTheme.typography.caption2,
                                    color = Color.LightGray,
                                    textAlign = TextAlign.Center,
                                    maxLines = 5,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (mode != ScreenMode.FAVORITES && mode != ScreenMode.HISTORY && mode != ScreenMode.DOWNLOADS) {
                                    CompactChip(
                                        onClick = { viewModel.retry() },
                                        label = { Text("Retry") },
                                        colors = ChipDefaults.chipColors(backgroundColor = BrandRed)
                                    )
                                }
                            }
                        }

                        is UiState.Channels -> items(
                            count = s.subs.size,
                            key = { i -> "sub_${i}_${s.subs[i].url}" }
                        ) { i ->
                            val sub = s.subs[i]
                            Chip(
                                onClick = { viewModel.loadChannel(sub.url, sub.name) },
                                label = { Text(sub.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                icon = {
                                    if (sub.avatarUrl.isNotEmpty()) {
                                        AsyncImage(
                                            model = sub.avatarUrl,
                                            contentDescription = null,
                                            modifier = Modifier.size(26.dp).clip(CircleShape),
                                            contentScale = ContentScale.Crop
                                        )
                                    } else {
                                        Icon(Icons.Rounded.PlayArrow, null)
                                    }
                                },
                                colors = ChipDefaults.secondaryChipColors(),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        is UiState.History -> items(
                            count = s.entries.size,
                            key = { i -> "hist_${i}_${s.entries[i].url}" }
                        ) { i ->
                            val e = s.entries[i]
                            val vId = FormatUtils.extractVideoId(e.url).ifEmpty { e.url }
                            val resumeLabel = when {
                                e.completed -> "Watched \u2713"
                                e.positionMs > 0L -> "Resume ${FormatUtils.formatMillis(e.positionMs)}"
                                e.durationMs > 0L -> FormatUtils.formatMillis(e.durationMs)
                                else -> ""
                            }
                            val cardItem = VideoItem(
                                id = vId,
                                title = e.title,
                                channel = e.channel.ifBlank { "Watched" },
                                durationText = resumeLabel,
                                thumbnailUrl = e.thumbnailUrl.ifBlank { FormatUtils.optimizeThumbnail("", e.url) },
                                videoUrl = e.url,
                                type = ItemType.VIDEO,
                                durationSec = (e.durationMs / 1000L).coerceAtLeast(0L)
                            )
                            val bookmarkItem = cardItem.copy(
                                channel = e.channel,
                                durationText = FormatUtils.formatDuration((e.durationMs / 1000L).coerceAtLeast(0L))
                            )
                            VideoCard(
                                video = cardItem,
                                watchProgress = e.progressFraction,
                                isBookmarked = bookmarkedIds.contains(vId),
                                isDownloaded = downloadedIds.contains(vId),
                                onToggleBookmark = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.favMgr.toggle(bookmarkItem)
                                }
                            ) {
                                val tracks = s.entries.map { h ->
                                    QueueTrack(
                                        url = h.url,
                                        title = h.title,
                                        channel = h.channel,
                                        thumbnailUrl = h.thumbnailUrl.ifBlank { FormatUtils.optimizeThumbnail("", h.url) }
                                    )
                                }
                                PlaybackService.playQueue(ctx, tracks, i, PlaybackContext.HISTORY)
                                ctx.startActivity(PlayerActivity.newResumeIntent(ctx))
                            }
                        }

                        is UiState.Downloads -> items(
                            count = s.entries.size,
                            key = { i -> "dl_${i}_${s.entries[i].fileName}" }
                        ) { i ->
                            val e = s.entries[i]
                            val sizeLabel = FormatUtils.formatBytes(e.sizeBytes)
                            val isPendingDelete = confirmDeleteFileName == e.fileName
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Chip(
                                    onClick = {
                                        val tracks = s.entries.map { d ->
                                            QueueTrack(
                                                url = PlaybackService.toLocalFileUriString(d.filePath),
                                                title = d.title,
                                                channel = d.channel,
                                                thumbnailUrl = d.thumbnailUrl
                                            )
                                        }
                                        PlaybackService.playQueue(ctx, tracks, i, PlaybackContext.DOWNLOADS)
                                        ctx.startActivity(PlayerActivity.newResumeIntent(ctx))
                                    },
                                    label = { Text(e.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    secondaryLabel = if (sizeLabel.isNotBlank()) ({ Text(sizeLabel) }) else null,
                                    icon = {
                                        Icon(
                                            imageVector = if (e.isAudioOnly) Icons.Rounded.MusicNote else Icons.Rounded.PlayArrow,
                                            contentDescription = null
                                        )
                                    },
                                    colors = ChipDefaults.secondaryChipColors(),
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = {
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        if (!isPendingDelete) {
                                            confirmDeleteFileName = e.fileName
                                            Toast.makeText(ctx, "Tap again to delete", Toast.LENGTH_SHORT).show()
                                        } else {
                                            confirmDeleteFileName = null
                                            viewModel.deleteDownload(e.fileName)
                                        }
                                    },
                                    modifier = Modifier.size(44.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        backgroundColor = if (isPendingDelete) BrandRed else SurfaceElevated
                                    )
                                ) {
                                    Icon(
                                        imageVector = if (isPendingDelete) Icons.Rounded.DeleteSweep else Icons.Rounded.Close,
                                        contentDescription = if (isPendingDelete) "Confirm Delete" else "Delete",
                                        tint = if (isPendingDelete) Color.White else Color(0xFFFF8A80),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        is UiState.Videos -> if (mode.canShowVideos()) {
                            items(
                                count = s.videos.size,
                                key = { i -> "vid_${i}_${s.videos[i].type.name}_${s.videos[i].videoUrl}" }
                            ) { i ->
                                val v = s.videos[i]
                                if (v.type == ItemType.CHANNEL) {
                                    val chUrl = v.uploaderUrl.ifBlank { v.videoUrl }
                                    val isSub = subscribedNormUrls.contains(SubscriptionManager.normalizeUrl(chUrl))
                                    ChannelCard(
                                        channel = v,
                                        isSubscribed = isSub,
                                        onToggleSubscribe = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            viewModel.subMgr.toggle(chUrl, v.title, v.thumbnailUrl)
                                        },
                                        onClick = { viewModel.loadChannel(chUrl, v.title) }
                                    )
                                } else {
                                    val vKey = FormatUtils.extractVideoId(v.videoUrl).ifEmpty { v.videoUrl }
                                    VideoCard(
                                        video = v,
                                        watchProgress = historyProgressById[vKey] ?: 0f,
                                        isBookmarked = bookmarkedIds.contains(vKey),
                                        isDownloaded = downloadedIds.contains(vKey),
                                        onToggleBookmark = if (v.type == ItemType.VIDEO) {
                                            {
                                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                viewModel.favMgr.toggle(v)
                                            }
                                        } else null
                                    ) {
                                        if (v.type == ItemType.PLAYLIST) {
                                            viewModel.loadPlaylist(v.videoUrl)
                                        } else {
                                            val allVids = s.videos.filter { it.type == ItemType.VIDEO }
                                            val playbackContext = when (mode) {
                                                ScreenMode.SHORTS -> PlaybackContext.SHORTS
                                                ScreenMode.CHANNEL -> PlaybackContext.CHANNEL
                                                ScreenMode.PLAYLIST -> PlaybackContext.PLAYLIST
                                                ScreenMode.FAVORITES -> PlaybackContext.FAVORITES
                                                ScreenMode.FEED, ScreenMode.SUBS_FEED -> PlaybackContext.FEED
                                                else -> PlaybackContext.SINGLE
                                            }
                                            val idx = s.videos.take(i).count { it.type == ItemType.VIDEO }
                                                .coerceIn(0, (allVids.size - 1).coerceAtLeast(0))
                                            if (playbackContext != PlaybackContext.SINGLE && allVids.size > 1) {
                                                val tracks = allVids.map {
                                                    QueueTrack(it.videoUrl, it.title, it.channel, it.thumbnailUrl)
                                                }
                                                PlaybackService.playQueue(ctx, tracks, idx, playbackContext)
                                                ctx.startActivity(PlayerActivity.newResumeIntent(ctx))
                                            } else {
                                                PlaybackService.playSingle(
                                                    ctx = ctx,
                                                    url = v.videoUrl,
                                                    title = v.title,
                                                    channel = v.channel,
                                                    thumbnailUrl = v.thumbnailUrl,
                                                    playbackContext = playbackContext
                                                )
                                                ctx.startActivity(PlayerActivity.newResumeIntent(ctx))
                                            }
                                        }
                                    }
                                }
                            }

                            if (isPaging && mode.canPageVideos()) {
                                item(key = "paging_spinner") {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        CircularProgressIndicator(
                                            indicatorColor = BrandRed,
                                            trackColor = Color.DarkGray,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text("Loading more\u2026", style = MaterialTheme.typography.caption3, color = Color.Gray)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(mode) {
        confirmLogout = false
        confirmClearHistory = false
        confirmClearFavorites = false
        confirmDeleteFileName = null
        delay(80L)
        runCatching { focus.requestFocus() }
    }
}

private fun ScalingLazyListScope.topicsSection(
    activeTags: List<String>,
    haptics: HapticFeedback,
    onApply: () -> Unit,
    onToggleTag: (String) -> Unit
) {
    item(key = "tags_back") {
        Chip(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onApply()
            },
            label = { Text("Apply & Refresh") },
            icon = { Icon(Icons.Rounded.Refresh, null) },
            colors = ChipDefaults.chipColors(backgroundColor = BrandRed),
            modifier = Modifier.fillMaxWidth()
        )
    }
    item(key = "tags_title") {
        Text(
            text = "Feed Topics (${activeTags.size})",
            style = MaterialTheme.typography.caption1,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )
    }
    items(
        count = MainViewModel.AVAILABLE_TAGS.size,
        key = { i -> "tag_${MainViewModel.AVAILABLE_TAGS[i]}" }
    ) { i ->
        val tag = MainViewModel.AVAILABLE_TAGS[i]
        val isSelected = activeTags.contains(tag)
        Chip(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onToggleTag(tag)
            },
            label = { Text(tag) },
            secondaryLabel = {
                Text(
                    text = if (isSelected) "Enabled" else "Off",
                    color = if (isSelected) Color(0xFF69F0AE) else Color.Gray
                )
            },
            colors = if (isSelected) ChipDefaults.primaryChipColors() else ChipDefaults.secondaryChipColors(),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

private fun ScalingLazyListScope.searchSection(
    searchDraft: String,
    suggestions: List<String>,
    recentSearches: List<String>,
    keyboardController: SoftwareKeyboardController?,
    onBack: () -> Unit,
    onDraftChange: (String) -> Unit,
    onSubmitSearch: (String) -> Unit,
    onVoiceSearch: () -> Unit,
    onRemoveRecent: (String) -> Unit,
    onClearRecent: () -> Unit
) {
    item(key = "search_back") {
        CompactChip(
            onClick = onBack,
            label = { Text("Back") },
            icon = { Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, modifier = Modifier.size(16.dp)) },
            colors = ChipDefaults.secondaryChipColors()
        )
    }
    item(key = "search_input_box") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(SurfaceElevated)
                .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.Search, null, tint = Color.LightGray, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Box(modifier = Modifier.weight(1f)) {
                if (searchDraft.isEmpty()) {
                    Text("Type query\u2026", color = Color.Gray, style = MaterialTheme.typography.caption2)
                }
                BasicTextField(
                    value = searchDraft,
                    onValueChange = onDraftChange,
                    singleLine = true,
                    textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                    cursorBrush = SolidColor(BrandRed),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = {
                            keyboardController?.hide()
                            onSubmitSearch(searchDraft)
                        }
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (searchDraft.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .clickable { onDraftChange("") },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = "Clear",
                        tint = Color.LightGray,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
    item(key = "search_actions_row") {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CompactChip(
                onClick = {
                    keyboardController?.hide()
                    onSubmitSearch(searchDraft)
                },
                label = { Text("Search") },
                icon = { Icon(Icons.Rounded.Search, null, modifier = Modifier.size(15.dp)) },
                colors = ChipDefaults.chipColors(backgroundColor = BrandRed)
            )
            Button(
                onClick = onVoiceSearch,
                modifier = Modifier.size(36.dp),
                colors = ButtonDefaults.buttonColors(backgroundColor = SurfaceElevated)
            ) {
                Icon(Icons.Rounded.Mic, contentDescription = "Voice", tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
    }

    if (suggestions.isNotEmpty()) {
        item(key = "suggestions_hdr") {
            Text("Suggestions", style = MaterialTheme.typography.caption2, color = Color.Gray)
        }
        items(suggestions.size, key = { i -> "sug_${i}_${suggestions[i]}" }) { i ->
            val sug = suggestions[i]
            Chip(
                onClick = {
                    keyboardController?.hide()
                    onSubmitSearch(sug)
                },
                label = { Text(sug, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                icon = { Icon(Icons.Rounded.Search, null, modifier = Modifier.size(16.dp)) },
                colors = ChipDefaults.secondaryChipColors(),
                modifier = Modifier.fillMaxWidth()
            )
        }
    } else if (recentSearches.isNotEmpty()) {
        item(key = "recent_hdr") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Recent", style = MaterialTheme.typography.caption2, color = Color.Gray)
                Text(
                    "Clear",
                    style = MaterialTheme.typography.caption3,
                    color = BrandRed,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onClearRecent)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        items(recentSearches.size, key = { i -> "rec_${i}_${recentSearches[i]}" }) { i ->
            val rec = recentSearches[i]
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Chip(
                    onClick = { onSubmitSearch(rec) },
                    label = { Text(rec, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    icon = { Icon(Icons.Rounded.History, null, modifier = Modifier.size(15.dp)) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = { onRemoveRecent(rec) },
                    modifier = Modifier.size(34.dp),
                    colors = ButtonDefaults.buttonColors(backgroundColor = SurfaceElevated)
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Remove", tint = Color.Gray, modifier = Modifier.size(14.dp))
                }
            }
        }
    } else {
        item(key = "starter_hdr") {
            Text("Try Searching", style = MaterialTheme.typography.caption2, color = Color.Gray)
        }
        items(MainViewModel.STARTER_SEARCHES.size, key = { i -> "starter_$i" }) { i ->
            val q = MainViewModel.STARTER_SEARCHES[i]
            Chip(
                onClick = { onSubmitSearch(q) },
                label = { Text(q) },
                icon = { Icon(Icons.Rounded.AutoAwesome, null, modifier = Modifier.size(15.dp)) },
                colors = ChipDefaults.secondaryChipColors(),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

private fun ScalingLazyListScope.settingsSection(
    quality: SettingsManager.StreamQuality,
    autoplayNext: Boolean,
    repeatOne: Boolean,
    defaultSpeed: Float,
    sleepTimerRemainingSec: Long,
    activeTagsCount: Int,
    account: String,
    confirmLogout: Boolean,
    versionName: String,
    haptics: HapticFeedback,
    onBack: () -> Unit,
    onSelectQuality: (SettingsManager.StreamQuality) -> Unit,
    onToggleAutoplay: () -> Unit,
    onToggleRepeat: () -> Unit,
    onCycleSpeed: () -> Unit,
    onCycleSleepTimer: () -> Unit,
    onOpenTopics: () -> Unit,
    onSignIn: () -> Unit,
    onLogoutClick: () -> Unit,
    onClearCaches: () -> Unit
) {
    item(key = "settings_back") {
        Chip(
            onClick = onBack,
            label = { Text("Back") },
            icon = { Icon(Icons.AutoMirrored.Rounded.ArrowBack, null) },
            colors = ChipDefaults.secondaryChipColors(),
            modifier = Modifier.fillMaxWidth()
        )
    }
    item(key = "settings_q_hdr") {
        Text("Stream Quality", style = MaterialTheme.typography.caption1, color = Color.LightGray)
    }
    items(
        count = SettingsManager.StreamQuality.entries.size,
        key = { idx -> "q_${SettingsManager.StreamQuality.entries[idx].name}" }
    ) { idx ->
        val q = SettingsManager.StreamQuality.entries[idx]
        val selected = q == quality
        Chip(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onSelectQuality(q)
            },
            label = { Text(q.label) },
            secondaryLabel = if (selected) ({ Text("Active", color = Color(0xFF69F0AE)) }) else null,
            colors = if (selected) ChipDefaults.chipColors(backgroundColor = BrandRed) else ChipDefaults.secondaryChipColors(),
            modifier = Modifier.fillMaxWidth()
        )
    }
    item(key = "settings_playback_hdr") {
        Text("Playback", style = MaterialTheme.typography.caption1, color = Color.LightGray)
    }
    item(key = "settings_autoplay") {
        Chip(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onToggleAutoplay()
            },
            label = { Text("Autoplay Up Next") },
            secondaryLabel = {
                Text(
                    text = if (autoplayNext) "Enabled" else "Off",
                    color = if (autoplayNext) Color(0xFF69F0AE) else Color.Gray
                )
            },
            icon = { Icon(Icons.Rounded.PlayArrow, null) },
            colors = ChipDefaults.secondaryChipColors(),
            modifier = Modifier.fillMaxWidth()
        )
    }
    item(key = "settings_repeat") {
        Chip(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onToggleRepeat()
            },
            label = { Text("Repeat Current") },
            secondaryLabel = {
                Text(
                    text = if (repeatOne) "On" else "Off",
                    color = if (repeatOne) Color(0xFF69F0AE) else Color.Gray
                )
            },
            icon = { Icon(if (repeatOne) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat, null) },
            colors = ChipDefaults.secondaryChipColors(),
            modifier = Modifier.fillMaxWidth()
        )
    }
    item(key = "settings_speed") {
        Chip(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCycleSpeed()
            },
            label = { Text("Playback Speed") },
            secondaryLabel = {
                Text(
                    text = fmtSpeed(defaultSpeed),
                    color = if (defaultSpeed != 1.0f) Color(0xFF81D4FA) else Color.Gray
                )
            },
            icon = { Icon(Icons.Rounded.Speed, null) },
            colors = ChipDefaults.secondaryChipColors(),
            modifier = Modifier.fillMaxWidth()
        )
    }
    item(key = "settings_sleep") {
        Chip(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onCycleSleepTimer()
            },
            label = { Text("Sleep Timer") },
            secondaryLabel = {
                Text(
                    text = if (sleepTimerRemainingSec > 0L) FormatUtils.formatTimestamp(sleepTimerRemainingSec) else "Off",
                    color = if (sleepTimerRemainingSec > 0L) Color(0xFF90CAF9) else Color.Gray
                )
            },
            icon = { Icon(Icons.Rounded.Bedtime, null) },
            colors = ChipDefaults.secondaryChipColors(),
            modifier = Modifier.fillMaxWidth()
        )
    }
    item(key = "settings_topics") {
        Chip(
            onClick = onOpenTopics,
            label = { Text("Feed Topics") },
            secondaryLabel = { Text("$activeTagsCount enabled") },
            icon = { Icon(Icons.Rounded.Tune, null) },
            colors = ChipDefaults.secondaryChipColors(),
            modifier = Modifier.fillMaxWidth()
        )
    }
    item(key = "settings_acc_hdr") {
        Text("Google Account", style = MaterialTheme.typography.caption1, color = Color.LightGray)
    }
    item(key = "settings_auth") {
        if (account.isBlank()) {
            Chip(
                onClick = onSignIn,
                label = { Text("Google Sign-In") },
                secondaryLabel = { Text("Sync YouTube subs") },
                colors = ChipDefaults.primaryChipColors(),
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Chip(
                    onClick = onSignIn,
                    label = { Text("Reconnect / Sync") },
                    secondaryLabel = { Text(account, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    icon = { Icon(Icons.Rounded.Refresh, null) },
                    colors = ChipDefaults.secondaryChipColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                Chip(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onLogoutClick()
                    },
                    label = { Text(if (confirmLogout) "Tap again to Logout" else "Logout") },
                    colors = ChipDefaults.chipColors(
                        backgroundColor = if (confirmLogout) BrandRed else SurfaceElevated
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
    item(key = "settings_cache") {
        CompactChip(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClearCaches()
            },
            label = { Text("Clear Caches") },
            colors = ChipDefaults.secondaryChipColors()
        )
    }
    item(key = "settings_version") {
        Text(
            text = "TicTube v$versionName",
            style = MaterialTheme.typography.caption3,
            color = Color.Gray,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
        )
    }
}

private fun ScalingLazyListScope.channelHeaderSection(
    channelInfo: ChannelInfo,
    isSubscribed: Boolean,
    haptics: HapticFeedback,
    onToggleSubscribe: () -> Unit,
    onSelectTab: (String) -> Unit
) {
    item(key = "channel_profile_card") {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(SurfaceCard)
                .padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (channelInfo.avatarUrl.isNotBlank()) {
                    AsyncImage(
                        model = channelInfo.avatarUrl,
                        contentDescription = null,
                        modifier = Modifier.size(32.dp).clip(CircleShape),
                        contentScale = ContentScale.Crop
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = channelInfo.name,
                        style = MaterialTheme.typography.caption1.copy(fontWeight = FontWeight.Bold),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (channelInfo.subscriberText.isNotBlank()) {
                        Text(channelInfo.subscriberText, style = MaterialTheme.typography.caption3, color = Color.Gray)
                    }
                }
            }
            CompactChip(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggleSubscribe()
                },
                label = { Text(if (isSubscribed) "Subscribed \u2713" else "Subscribe") },
                colors = if (isSubscribed) ChipDefaults.secondaryChipColors() else ChipDefaults.chipColors(backgroundColor = BrandRed)
            )
            if (channelInfo.availableTabs.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    channelInfo.availableTabs.forEach { tab ->
                        val active = channelInfo.selectedTab == tab
                        CompactChip(
                            onClick = { onSelectTab(tab) },
                            label = { Text(tab.replaceFirstChar { it.uppercase(Locale.ROOT) }) },
                            colors = if (active) ChipDefaults.primaryChipColors() else ChipDefaults.secondaryChipColors()
                        )
                    }
                }
            }
        }
    }
}

private fun ScalingLazyListScope.libraryActionsSection(
    mode: ScreenMode,
    account: String,
    subscriptionsCount: Int,
    favorites: List<VideoItem>,
    historyNotEmpty: Boolean,
    downloadEntries: List<DownloadEntry>,
    activeDownloads: Map<String, ActiveDownload>,
    availableStorageBytes: Long,
    confirmClearFavorites: Boolean,
    confirmClearHistory: Boolean,
    haptics: HapticFeedback,
    onOpenSubsFeed: () -> Unit,
    onSyncOrConnectSubs: () -> Unit,
    onPlayFavoritesQueue: (List<QueueTrack>) -> Unit,
    onClearFavoritesClick: () -> Unit,
    onClearHistoryClick: () -> Unit,
    onPlayDownloadsQueue: (List<QueueTrack>) -> Unit,
    onCancelActiveDownload: (String) -> Unit
) {
    if (mode == ScreenMode.SUBSCRIPTIONS) {
        if (subscriptionsCount > 0) {
            item(key = "subs_feed_action") {
                CompactChip(
                    onClick = onOpenSubsFeed,
                    label = { Text("Latest from Subs") },
                    icon = { Icon(Icons.Rounded.Subscriptions, null, modifier = Modifier.size(15.dp)) },
                    colors = ChipDefaults.chipColors(backgroundColor = BrandRed)
                )
            }
        }
        item(key = "subs_sync_action") {
            CompactChip(
                onClick = onSyncOrConnectSubs,
                label = { Text(if (account.isBlank()) "Connect Google" else "Sync Subscriptions") },
                icon = { Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(15.dp)) },
                colors = ChipDefaults.primaryChipColors()
            )
        }
    }

    if (mode == ScreenMode.FAVORITES && favorites.isNotEmpty()) {
        if (favorites.size >= 2) {
            item(key = "fav_play_actions") {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CompactChip(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val tracks = favorites.map { QueueTrack(it.videoUrl, it.title, it.channel, it.thumbnailUrl) }
                            onPlayFavoritesQueue(tracks)
                        },
                        label = { Text("Play All") },
                        icon = { Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(15.dp)) },
                        colors = ChipDefaults.chipColors(backgroundColor = BrandRed)
                    )
                    CompactChip(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val tracks = favorites.shuffled().map { QueueTrack(it.videoUrl, it.title, it.channel, it.thumbnailUrl) }
                            onPlayFavoritesQueue(tracks)
                        },
                        label = { Text("Shuffle") },
                        icon = { Icon(Icons.Rounded.Shuffle, null, modifier = Modifier.size(15.dp)) },
                        colors = ChipDefaults.secondaryChipColors()
                    )
                }
            }
        }
        item(key = "fav_clear_action") {
            CompactChip(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClearFavoritesClick()
                },
                label = { Text(if (confirmClearFavorites) "Tap again to Clear" else "Clear Saved") },
                icon = { Icon(Icons.Rounded.DeleteSweep, null, modifier = Modifier.size(15.dp)) },
                colors = if (confirmClearFavorites) {
                    ChipDefaults.chipColors(backgroundColor = BrandRed)
                } else {
                    ChipDefaults.secondaryChipColors()
                }
            )
        }
    }

    if (mode == ScreenMode.HISTORY && historyNotEmpty) {
        item(key = "history_clear_action") {
            CompactChip(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClearHistoryClick()
                },
                label = { Text(if (confirmClearHistory) "Tap again to Clear" else "Clear History") },
                icon = { Icon(Icons.Rounded.DeleteSweep, null, modifier = Modifier.size(15.dp)) },
                colors = if (confirmClearHistory) {
                    ChipDefaults.chipColors(backgroundColor = BrandRed)
                } else {
                    ChipDefaults.secondaryChipColors()
                }
            )
        }
    }

    if (mode == ScreenMode.DOWNLOADS) {
        val totalBytes = downloadEntries.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        val storageSummary = FormatUtils.formatDownloadsStorageSummary(
            fileCount = downloadEntries.size,
            usedBytes = totalBytes,
            freeBytes = availableStorageBytes
        )
        if (storageSummary.isNotBlank()) {
            item(key = "dl_storage_summary") {
                Text(
                    text = storageSummary,
                    style = MaterialTheme.typography.caption3,
                    color = Color(0xFFAAAAAA),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp)
                )
            }
        }
        if (downloadEntries.size >= 2) {
            item(key = "dl_play_actions") {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CompactChip(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val tracks = downloadEntries.map { d ->
                                QueueTrack(
                                    url = PlaybackService.toLocalFileUriString(d.filePath),
                                    title = d.title,
                                    channel = d.channel,
                                    thumbnailUrl = d.thumbnailUrl
                                )
                            }
                            onPlayDownloadsQueue(tracks)
                        },
                        label = { Text("Play All") },
                        icon = { Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(15.dp)) },
                        colors = ChipDefaults.chipColors(backgroundColor = BrandRed)
                    )
                    CompactChip(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val tracks = downloadEntries.shuffled().map { d ->
                                QueueTrack(
                                    url = PlaybackService.toLocalFileUriString(d.filePath),
                                    title = d.title,
                                    channel = d.channel,
                                    thumbnailUrl = d.thumbnailUrl
                                )
                            }
                            onPlayDownloadsQueue(tracks)
                        },
                        label = { Text("Shuffle") },
                        icon = { Icon(Icons.Rounded.Shuffle, null, modifier = Modifier.size(15.dp)) },
                        colors = ChipDefaults.secondaryChipColors()
                    )
                }
            }
        }
        if (activeDownloads.isNotEmpty()) {
            activeDownloads.values.forEach { dl ->
                item(key = "dl_active_${dl.fileName}") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Chip(
                            onClick = {},
                            label = { Text(dl.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            secondaryLabel = {
                                Text(
                                    text = if (dl.progressPct >= 0) "Downloading ${dl.progressPct}%" else "Downloading\u2026",
                                    color = Color(0xFF69F0AE)
                                )
                            },
                            icon = { Icon(Icons.Rounded.Download, null) },
                            colors = ChipDefaults.secondaryChipColors(),
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = { onCancelActiveDownload(dl.fileName) },
                            modifier = Modifier.size(38.dp),
                            colors = ButtonDefaults.buttonColors(backgroundColor = SurfaceElevated)
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Cancel Download", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}
