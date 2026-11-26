package com.tictube

import android.app.Application
import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import com.tictube.StreamResolver.toVideoItem
import com.tictube.StreamResolver.toVideoItemOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ListExtractor
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

@Immutable
data class ChannelInfo(
    val url: String,
    val name: String,
    val avatarUrl: String = "",
    val subscriberText: String = "",
    val availableTabs: List<String> = listOf("videos"),
    val selectedTab: String = "videos"
)

sealed interface UiState {
    data object Loading : UiState
    data class Videos(val videos: List<VideoItem>) : UiState
    data class Channels(val subs: List<Subscription>) : UiState
    data class History(val entries: List<HistoryEntry>) : UiState
    data class Downloads(val entries: List<DownloadEntry>) : UiState
    data class Error(val message: String) : UiState
}

enum class ScreenMode {
    FEED,
    SEARCH,
    SUBSCRIPTIONS,
    SUBS_FEED,
    CHANNEL,
    FAVORITES,
    HISTORY,
    DOWNLOADS,
    PLAYLIST,
    TAGS,
    SHORTS,
    SETTINGS
}

enum class SearchFilter(val label: String, val contentFilters: List<String>) {
    ALL("All", emptyList()),
    VIDEOS("Videos", listOf(YoutubeSearchQueryHandlerFactory.VIDEOS)),
    CHANNELS("Channels", listOf(YoutubeSearchQueryHandlerFactory.CHANNELS)),
    PLAYLISTS("Playlists", listOf(YoutubeSearchQueryHandlerFactory.PLAYLISTS))
}

@Immutable
data class ScrollTarget(
    val epoch: Int = 0,
    val index: Int = 0,
    val offset: Int = 0
)

internal data class NavBackSnapshot(
    val mode: ScreenMode,
    val header: String,
    val ui: UiState,
    val extractor: ListExtractor<InfoItem>?,
    val nextPage: Page?,
    val isMixedFeed: Boolean,
    val lastQuery: String,
    val searchFilter: SearchFilter = SearchFilter.ALL,
    val lastPlaylistUrl: String = "",
    val channelInfo: ChannelInfo?,
    val channelTabs: Map<String, ListLinkHandler> = emptyMap(),
    val scrollIndex: Int = 0,
    val scrollOffset: Int = 0
)

internal enum class RetryTarget {
    SEARCH,
    MIXED_FEED,
    SHORTS,
    SUBSCRIPTIONS,
    SUBS_FEED,
    FAVORITES,
    HISTORY,
    DOWNLOADS,
    PLAYLIST,
    CHANNEL
}

private data class ChannelLoadResult(
    val info: ChannelInfo,
    val tabs: Map<String, ListLinkHandler>,
    val extractor: ListExtractor<InfoItem>,
    val nextPage: Page?,
    val videos: List<VideoItem>
)

private data class PlaylistLoadResult(
    val extractor: ListExtractor<InfoItem>?,
    val nextPage: Page?,
    val name: String,
    val videos: List<VideoItem>
)

class MainViewModel(app: Application) : AndroidViewModel(app) {

    companion object {
        val AVAILABLE_TAGS = listOf(
            "Tech", "Business", "Travel", "Science", "Music", "Gaming",
            "News", "Sports", "Podcasts", "Comedy", "Cars", "Fitness"
        )
        val STARTER_SEARCHES = listOf("Lo-fi beats", "Tech news", "Podcasts", "Documentary")
        private val SHORTS_QUERIES = listOf(
            "#shorts", "shorts", "youtube shorts", "shorts viral",
            "shorts tech", "shorts music", "shorts comedy"
        )

        /** Pure rule for whether a screen snapshot should be pushed onto the back stack. */
        internal fun shouldPushSnapshot(mode: ScreenMode, ui: UiState): Boolean {
            if (mode == ScreenMode.SEARCH || mode == ScreenMode.TAGS || mode == ScreenMode.SETTINGS) return false
            return ui !is UiState.Loading
        }

        /** Pure retry target resolution matching every [ScreenMode] cleanly. */
        internal fun resolveRetryTarget(
            mode: ScreenMode,
            lastQuery: String,
            lastPlaylistUrl: String,
            hasChannelInfo: Boolean
        ): RetryTarget = when (mode) {
            ScreenMode.FEED -> if (lastQuery.isNotBlank()) RetryTarget.SEARCH else RetryTarget.MIXED_FEED
            ScreenMode.SHORTS -> RetryTarget.SHORTS
            ScreenMode.SUBSCRIPTIONS -> RetryTarget.SUBSCRIPTIONS
            ScreenMode.SUBS_FEED -> RetryTarget.SUBS_FEED
            ScreenMode.FAVORITES -> RetryTarget.FAVORITES
            ScreenMode.HISTORY -> RetryTarget.HISTORY
            ScreenMode.DOWNLOADS -> RetryTarget.DOWNLOADS
            ScreenMode.PLAYLIST -> if (lastPlaylistUrl.isNotBlank()) RetryTarget.PLAYLIST else RetryTarget.MIXED_FEED
            ScreenMode.CHANNEL -> if (hasChannelInfo) RetryTarget.CHANNEL else RetryTarget.MIXED_FEED
            else -> RetryTarget.MIXED_FEED
        }

        private val UC_CHANNEL_ID_REGEX = Regex("^UC[A-Za-z0-9_-]{20,}$")
        private val CHANNEL_TAB_SUFFIXES = listOf("/videos", "/featured", "/shorts", "/streams", "/playlists", "/live")

        /**
         * Extracts a case-preserved `UC...` channel ID from YouTube channel URLs even when
         * trailing tab paths (`/videos`, `/shorts`) or query parameters (`?si=...`) are present.
         */
        internal fun extractYouTubeChannelId(url: String): String? {
            var clean = url.trim()
                .substringBefore("?")
                .substringBefore("#")
                .trimEnd('/')
            if (clean.isEmpty()) return null
            val lower = clean.lowercase(Locale.ROOT)
            for (suffix in CHANNEL_TAB_SUFFIXES) {
                if (lower.endsWith(suffix)) {
                    clean = clean.dropLast(suffix.length)
                    break
                }
            }
            val segment = clean.substringAfterLast("/")
            return segment.takeIf { UC_CHANNEL_ID_REGEX.matches(it) }
        }

        /** Interleaves lists round-robin so multi-channel feeds balance uploads evenly. */
        internal fun <T> interleaveLists(lists: List<List<T>>): List<T> {
            val maxLen = lists.maxOfOrNull { it.size } ?: 0
            val out = ArrayList<T>(lists.sumOf { it.size })
            for (idx in 0 until maxLen) {
                for (list in lists) {
                    if (idx < list.size) out.add(list[idx])
                }
            }
            return out
        }

        /** Shared helper so PlayerScreen can dynamically load more Shorts in-player. */
        suspend fun fetchMoreShortsExternal(excludeUrls: Set<String>, targetCount: Int = 8): List<VideoItem> =
            withContext(Dispatchers.IO) {
                val results = mutableListOf<VideoItem>()
                val seen = excludeUrls.mapTo(HashSet()) { FormatUtils.extractVideoId(it).ifEmpty { it } }
                val queries = SHORTS_QUERIES.shuffled().take(3)
                for (q in queries) {
                    if (results.size >= targetCount) break
                    try {
                        val ext = ServiceList.YouTube.getSearchExtractor(q)
                        ext.fetchPage()
                        ext.initialPage.items
                            .mapNotNull { it.toVideoItemOrNull() }
                            .filter { it.effectiveIsShort() && seen.add(it.id) }
                            .forEach { results.add(it) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                }
                results.take(targetCount)
            }
    }

    val subMgr = SubscriptionManager.getInstance(app)
    val favMgr = FavoritesManager.getInstance(app)
    val histMgr = HistoryManager.getInstance(app)
    val dlMgr = DownloadManager.getInstance(app)
    val settingsMgr = SettingsManager.getInstance(app)
    private val authMgr = AuthManager.getInstance(app)
    private val ytApi = YouTubeApi.getInstance(app)
    private val prefs = app.getSharedPreferences("tictube_tags", Context.MODE_PRIVATE)

    private val _mode = MutableStateFlow(ScreenMode.FEED)
    val mode: StateFlow<ScreenMode> = _mode.asStateFlow()

    private val _ui = MutableStateFlow<UiState>(UiState.Loading)
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    private val _header = MutableStateFlow("\uD83C\uDFB2 Mixed Feed")
    val header: StateFlow<String> = _header.asStateFlow()

    private val _channelInfo = MutableStateFlow<ChannelInfo?>(null)
    val channelInfo: StateFlow<ChannelInfo?> = _channelInfo.asStateFlow()

    private val _activeTags = MutableStateFlow(
        prefs.getStringSet("tags", AVAILABLE_TAGS.toSet())?.toList() ?: AVAILABLE_TAGS
    )
    val activeTags: StateFlow<List<String>> = _activeTags.asStateFlow()

    private val _searchDraft = MutableStateFlow("")
    val searchDraft: StateFlow<String> = _searchDraft.asStateFlow()

    private val _suggestions = MutableStateFlow<List<String>>(emptyList())
    val suggestions: StateFlow<List<String>> = _suggestions.asStateFlow()

    private val _canGoBack = MutableStateFlow(false)
    val canGoBack: StateFlow<Boolean> = _canGoBack.asStateFlow()

    private val _activeQuery = MutableStateFlow("")
    val activeQuery: StateFlow<String> = _activeQuery.asStateFlow()

    private val _searchFilter = MutableStateFlow(SearchFilter.ALL)
    val searchFilter: StateFlow<SearchFilter> = _searchFilter.asStateFlow()

    private val _isPagingFlow = MutableStateFlow(false)
    val isPagingFlow: StateFlow<Boolean> = _isPagingFlow.asStateFlow()

    /** Updated on navigation transitions so UI scrolls to top on forward nav and restores position on Back. */
    private val _scrollTarget = MutableStateFlow(ScrollTarget())
    val scrollTarget: StateFlow<ScrollTarget> = _scrollTarget.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private var lastScrollIndex: Int = 0
    private var lastScrollOffset: Int = 0

    private val backStack = ArrayDeque<NavBackSnapshot>()

    private var primaryJob: Job? = null
    private var pagingJob: Job? = null
    private var suggestionJob: Job? = null

    @Volatile
    private var currentExtractor: ListExtractor<InfoItem>? = null

    @Volatile
    private var nextPageUrl: Page? = null

    private var cachedChannelTabs: Map<String, ListLinkHandler> = emptyMap()
    private var tagsDirty = false

    @Volatile
    private var isPaging = false
        set(value) {
            field = value
            _isPagingFlow.value = value
        }

    private var lastQuery: String = ""
        set(value) {
            field = value
            _activeQuery.value = value
        }
    private var lastPlaylistUrl: String = ""
    private var isMixedFeed = true

    private val seenVideoIds: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val seenShortIds: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val shortsMutex = Mutex()
    private var shortsExtractor: ListExtractor<InfoItem>? = null
    private var shortsNextPage: Page? = null
    private val tagPages = ConcurrentHashMap<String, Page>()
    private val tagEnded = ConcurrentHashMap.newKeySet<String>()
    private val tagExtractors = ConcurrentHashMap<String, ListExtractor<InfoItem>>()
    private val tagMutexes = ConcurrentHashMap<String, Mutex>()
    private var shortsQueryIndex = 0

    init {
        loadMixedFeed(clear = true, resetStack = true)
    }

    fun updateScrollPosition(index: Int, offset: Int) {
        lastScrollIndex = index.coerceAtLeast(0)
        lastScrollOffset = offset
    }

    fun clearToastMessage() {
        _toastMessage.value = null
    }

    private fun requestScrollTop() {
        requestScrollTo(0, 0)
    }

    private fun requestScrollTo(index: Int, offset: Int) {
        _scrollTarget.value = ScrollTarget(
            epoch = _scrollTarget.value.epoch + 1,
            index = index.coerceAtLeast(0),
            offset = offset
        )
    }

    private fun updateBackFlag() {
        _canGoBack.value = backStack.isNotEmpty() ||
            _mode.value != ScreenMode.FEED ||
            lastQuery.isNotBlank()
    }

    private fun pushCurrentToBackStack() {
        val curMode = _mode.value
        val curUi = _ui.value
        if (!shouldPushSnapshot(curMode, curUi)) return
        if (backStack.size >= 8) backStack.removeFirst()
        backStack.addLast(
            NavBackSnapshot(
                mode = curMode,
                header = _header.value,
                ui = curUi,
                extractor = currentExtractor,
                nextPage = nextPageUrl,
                isMixedFeed = isMixedFeed,
                lastQuery = lastQuery,
                searchFilter = _searchFilter.value,
                lastPlaylistUrl = lastPlaylistUrl,
                channelInfo = _channelInfo.value,
                channelTabs = cachedChannelTabs,
                scrollIndex = lastScrollIndex,
                scrollOffset = lastScrollOffset
            )
        )
        updateBackFlag()
    }

    private fun cancelActiveLoads() {
        primaryJob?.cancel()
        pagingJob?.cancel()
        isPaging = false
    }

    fun toggleTag(tag: String) {
        val current = _activeTags.value.toMutableSet()
        if (current.contains(tag)) {
            if (current.size <= 1) {
                _toastMessage.value = "Keep at least 1 topic"
                return
            }
            current.remove(tag)
        } else {
            current.add(tag)
        }
        prefs.edit().putStringSet("tags", current).apply()
        _activeTags.value = current.toList()
        tagsDirty = true
    }

    fun showTags() {
        cancelActiveLoads()
        pushCurrentToBackStack()
        tagsDirty = false
        _mode.value = ScreenMode.TAGS
        _header.value = "\uD83C\uDFF7\uFE0F Feed Topics"
        requestScrollTop()
        updateBackFlag()
    }

    fun showSettings() {
        cancelActiveLoads()
        pushCurrentToBackStack()
        _mode.value = ScreenMode.SETTINGS
        _header.value = "\u2699\uFE0F Settings"
        requestScrollTop()
        updateBackFlag()
    }

    fun openSearchScreen() {
        cancelActiveLoads()
        pushCurrentToBackStack()
        _searchDraft.value = lastQuery
        _suggestions.value = emptyList()
        _mode.value = ScreenMode.SEARCH
        _header.value = "\uD83D\uDD0D Search"
        requestScrollTop()
        updateBackFlag()
    }

    fun updateSearchDraft(query: String) {
        _searchDraft.value = query
        suggestionJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            _suggestions.value = emptyList()
            return
        }
        suggestionJob = viewModelScope.launch {
            delay(260L)
            val result = withContext(Dispatchers.IO) {
                try {
                    ServiceList.YouTube.suggestionExtractor.suggestionList(trimmed)
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                        .distinct()
                        .take(6)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
            }
            if (_searchDraft.value.trim() == trimmed) {
                _suggestions.value = result
            }
        }
    }

    @OptIn(ExperimentalCoilApi::class)
    fun clearAllCaches(ctx: Context) {
        StreamResolver.clearCache()
        val loader = ctx.applicationContext.imageLoader
        loader.memoryCache?.clear()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { loader.diskCache?.clear() }
        }
    }

    fun loadMixedFeed(clear: Boolean = true, resetStack: Boolean = clear) {
        if (!clear && (isPaging || _ui.value !is UiState.Videos || primaryJob?.isActive == true)) return
        val candidateTags = _activeTags.value.ifEmpty { listOf("Tech") }
        val availableTags = if (clear) candidateTags else candidateTags.filterNot { tagEnded.contains(it) }
        if (!clear && availableTags.isEmpty()) return

        if (clear) {
            cancelActiveLoads()
            if (resetStack) backStack.clear()
            tagsDirty = false
            isMixedFeed = true
            lastQuery = ""
            lastPlaylistUrl = ""
            _searchFilter.value = SearchFilter.ALL
            _channelInfo.value = null
            _mode.value = ScreenMode.FEED
            _header.value = "\uD83C\uDFB2 Mixed Feed"
            seenVideoIds.clear()
            tagPages.clear()
            tagEnded.clear()
            tagExtractors.clear()
            _ui.value = UiState.Loading
            requestScrollTop()
            updateBackFlag()
        } else {
            isPaging = true
        }

        val targetJob = viewModelScope.launch {
            try {
                val vids = withContext(Dispatchers.IO) {
                    supervisorScope {
                        // Mix recent uploads from subscriptions on initial/refresh load;
                        // skip redundant subscription refetches on subsequent pagination scrolls.
                        val subTask = if (clear) {
                            async<List<VideoItem>> {
                                try {
                                    fetchRecentFromSubscriptions(maxChannels = 3, perChannel = 3)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    emptyList()
                                }
                            }
                        } else {
                            null
                        }

                        val chosenTags = availableTags.shuffled().take(4)
                        val tagTasks = chosenTags.map { tag ->
                            async {
                                try {
                                    loadTagPageThreadSafe(tag).take(8)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    emptyList()
                                }
                            }
                        }

                        val combined = ArrayList<VideoItem>(40)
                        if (subTask != null) {
                            combined.addAll(subTask.await())
                        }
                        tagTasks.awaitAll().forEach { combined.addAll(it) }
                        combined
                    }
                }

                if (_mode.value != ScreenMode.FEED || !isMixedFeed) return@launch
                val uniqueVids = vids
                    .filter { it.type == ItemType.VIDEO && seenVideoIds.add(it.id) }
                    .shuffled()
                val currentState = _ui.value
                if (clear || currentState !is UiState.Videos) {
                    _ui.value = if (uniqueVids.isEmpty()) {
                        UiState.Error("No videos found. Check connection.")
                    } else {
                        UiState.Videos(uniqueVids)
                    }
                } else if (uniqueVids.isNotEmpty()) {
                    _ui.value = UiState.Videos(currentState.videos + uniqueVids)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (clear && _mode.value == ScreenMode.FEED && isMixedFeed) {
                    _ui.value = UiState.Error(e.localizedMessage ?: "Failed to load feed")
                }
            } finally {
                if (!clear) isPaging = false
            }
        }
        if (clear) primaryJob = targetJob else pagingJob = targetJob
    }

    fun showSubscriptionsFeed(pushStack: Boolean = true) {
        cancelActiveLoads()
        if (pushStack && _mode.value != ScreenMode.SUBS_FEED) {
            pushCurrentToBackStack()
        }
        isMixedFeed = false
        lastQuery = ""
        _channelInfo.value = null
        currentExtractor = null
        nextPageUrl = null
        _mode.value = ScreenMode.SUBS_FEED
        _header.value = "\uD83D\uDD14 Latest from Subs"
        _ui.value = UiState.Loading
        requestScrollTop()
        updateBackFlag()

        primaryJob = viewModelScope.launch {
            try {
                val vids = withContext(Dispatchers.IO) {
                    val seen = HashSet<String>()
                    fetchRecentFromSubscriptions(maxChannels = 6, perChannel = 4)
                        .filter { it.type == ItemType.VIDEO && seen.add(it.id) }
                }
                if (_mode.value == ScreenMode.SUBS_FEED) {
                    _ui.value = if (vids.isEmpty()) {
                        UiState.Error("No recent uploads found from subscriptions.")
                    } else {
                        UiState.Videos(vids)
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (_mode.value == ScreenMode.SUBS_FEED) {
                    _ui.value = UiState.Error(e.localizedMessage ?: "Failed to load subscriptions feed")
                }
            }
        }
    }

    fun search(
        query: String,
        filter: SearchFilter = SearchFilter.ALL,
        pushStack: Boolean = true
    ) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            loadMixedFeed(clear = true, resetStack = true)
            return
        }
        cancelActiveLoads()
        if (pushStack) {
            pushCurrentToBackStack()
            settingsMgr.addRecentSearch(trimmed)
        }
        lastQuery = trimmed
        _searchFilter.value = filter
        isMixedFeed = false
        _channelInfo.value = null
        currentExtractor = null
        nextPageUrl = null
        _mode.value = ScreenMode.FEED
        _header.value = "\uD83D\uDD0D $trimmed"
        _ui.value = UiState.Loading
        requestScrollTop()
        updateBackFlag()

        primaryJob = viewModelScope.launch {
            try {
                val (ext, nextPage, vids) = withContext(Dispatchers.IO) {
                    val extractor = if (filter.contentFilters.isEmpty()) {
                        ServiceList.YouTube.getSearchExtractor(trimmed)
                    } else {
                        ServiceList.YouTube.getSearchExtractor(trimmed, filter.contentFilters, "")
                    }
                    extractor.fetchPage()
                    val page = extractor.initialPage
                    val seenKeys = HashSet<String>()
                    Triple(
                        extractor as ListExtractor<InfoItem>,
                        page.nextPage,
                        page.items
                            .mapNotNull { it.toVideoItemOrNull() }
                            .filter { seenKeys.add("${it.type.name}:${it.id}") }
                    )
                }
                if (_mode.value == ScreenMode.FEED && lastQuery == trimmed && _searchFilter.value == filter) {
                    currentExtractor = ext
                    nextPageUrl = nextPage
                    _ui.value = if (vids.isEmpty()) {
                        UiState.Error("No results for \"$trimmed\"")
                    } else {
                        UiState.Videos(vids)
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (_mode.value == ScreenMode.FEED && lastQuery == trimmed && _searchFilter.value == filter) {
                    _ui.value = UiState.Error(e.localizedMessage ?: "Search failed")
                }
            }
        }
    }

    fun setSearchFilter(filter: SearchFilter) {
        if (_searchFilter.value == filter || lastQuery.isBlank() || _mode.value != ScreenMode.FEED) return
        search(lastQuery, filter = filter, pushStack = false)
    }

    fun loadMore() {
        val curMode = _mode.value
        if (curMode == ScreenMode.FEED && isMixedFeed) {
            loadMixedFeed(clear = false)
            return
        }
        if (curMode == ScreenMode.SHORTS) {
            loadMoreShorts()
            return
        }
        if (!curMode.canPageVideos()) return
        val np = nextPageUrl ?: return
        val ext = currentExtractor ?: return
        if (isPaging || _ui.value !is UiState.Videos || primaryJob?.isActive == true) return

        isPaging = true
        pagingJob = viewModelScope.launch {
            try {
                val (nextPage, moreVids) = withContext(Dispatchers.IO) {
                    val page = ext.getPage(np)
                    page.nextPage to page.items.mapNotNull { it.toVideoItemOrNull() }
                }
                val latestState = _ui.value as? UiState.Videos ?: return@launch
                if (_mode.value == curMode && currentExtractor === ext) {
                    nextPageUrl = nextPage
                    if (moreVids.isNotEmpty()) {
                        val existingKeys = latestState.videos.mapTo(HashSet()) { "${it.type.name}:${it.id}" }
                        val deduped = moreVids.filter { existingKeys.add("${it.type.name}:${it.id}") }
                        if (deduped.isNotEmpty()) {
                            _ui.value = UiState.Videos(latestState.videos + deduped)
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                isPaging = false
            }
        }
    }

    private fun loadMoreShorts() {
        if (isPaging || _ui.value !is UiState.Videos || primaryJob?.isActive == true) return
        isPaging = true
        pagingJob = viewModelScope.launch {
            try {
                val moreVids = withContext(Dispatchers.IO) {
                    shortsMutex.withLock { fetchShortsBatch(targetCount = 8) }
                }
                val latestState = _ui.value as? UiState.Videos ?: return@launch
                if (_mode.value == ScreenMode.SHORTS && moreVids.isNotEmpty()) {
                    _ui.value = UiState.Videos(latestState.videos + moreVids)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            } finally {
                isPaging = false
            }
        }
    }

    fun showSubscriptions(forceApiSync: Boolean = false) {
        cancelActiveLoads()
        pushCurrentToBackStackIfFromFeed()
        _mode.value = ScreenMode.SUBSCRIPTIONS
        _header.value = "\u2764\uFE0F Subscriptions"
        val cachedLocal = subMgr.getAll()
        _ui.value = if (cachedLocal.isNotEmpty() && !forceApiSync) {
            UiState.Channels(cachedLocal)
        } else {
            UiState.Loading
        }
        requestScrollTop()
        updateBackFlag()

        primaryJob = viewModelScope.launch {
            try {
                val merged = withContext(Dispatchers.IO) {
                    if (settingsMgr.accountName.isNotBlank()) {
                        val apiSubs = ytApi.getSubscriptions(forceRefresh = forceApiSync)
                        if (apiSubs.isNotEmpty()) {
                            subMgr.mergeAndSaveRemote(apiSubs)
                        } else {
                            subMgr.getAll()
                        }
                    } else {
                        subMgr.getAll()
                    }
                }
                if (_mode.value == ScreenMode.SUBSCRIPTIONS) {
                    val syncError = ytApi.lastError ?: authMgr.lastError
                    _ui.value = if (merged.isEmpty()) {
                        UiState.Error(syncError ?: "No subscriptions yet.\nSign in or subscribe from any video/channel.")
                    } else {
                        if (forceApiSync && !syncError.isNullOrBlank()) {
                            _toastMessage.value = syncError
                        }
                        UiState.Channels(merged)
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (_mode.value == ScreenMode.SUBSCRIPTIONS && subMgr.getAll().isEmpty()) {
                    _ui.value = UiState.Error("Failed to load subscriptions")
                }
            }
        }
    }

    fun showFavorites() {
        cancelActiveLoads()
        pushCurrentToBackStackIfFromFeed()
        _mode.value = ScreenMode.FAVORITES
        _header.value = "\u2B50 Saved Videos"
        val saved = favMgr.getAll()
        _ui.value = if (saved.isEmpty()) {
            UiState.Error("No saved videos yet.\nTap bookmark on any video to save.")
        } else {
            UiState.Videos(saved)
        }
        requestScrollTop()
        updateBackFlag()
    }

    fun clearFavorites() {
        favMgr.clear()
        if (_mode.value == ScreenMode.FAVORITES) {
            _ui.value = UiState.Error("Saved videos cleared.")
        }
    }

    fun showHistory() {
        cancelActiveLoads()
        pushCurrentToBackStackIfFromFeed()
        _mode.value = ScreenMode.HISTORY
        _header.value = "\uD83D\uDD52 History"
        val h = histMgr.getAll()
        _ui.value = if (h.isEmpty()) UiState.Error("No watch history yet.") else UiState.History(h)
        requestScrollTop()
        updateBackFlag()
    }

    fun clearHistory() {
        histMgr.clear()
        if (_mode.value == ScreenMode.HISTORY) {
            _ui.value = UiState.Error("Watch history cleared.")
        }
    }

    fun showDownloads() {
        cancelActiveLoads()
        pushCurrentToBackStackIfFromFeed()
        _mode.value = ScreenMode.DOWNLOADS
        _header.value = "\uD83D\uDCBE Offline"
        val cached = dlMgr.entriesFlow.value
        _ui.value = if (cached.isEmpty()) UiState.Error("No offline downloads yet.") else UiState.Downloads(cached)
        requestScrollTop()
        updateBackFlag()
        viewModelScope.launch {
            val verified = withContext(Dispatchers.IO) { dlMgr.getAll() }
            if (_mode.value == ScreenMode.DOWNLOADS) {
                _ui.value = if (verified.isEmpty()) UiState.Error("No offline downloads yet.") else UiState.Downloads(verified)
            }
        }
    }

    fun deleteDownload(fileName: String) {
        viewModelScope.launch {
            val d = withContext(Dispatchers.IO) {
                dlMgr.delete(fileName)
                dlMgr.getAll()
            }
            if (_mode.value == ScreenMode.DOWNLOADS) {
                _ui.value = if (d.isEmpty()) UiState.Error("No offline downloads left.") else UiState.Downloads(d)
            }
        }
    }

    fun showShorts() {
        cancelActiveLoads()
        pushCurrentToBackStackIfFromFeed()
        isMixedFeed = false
        lastQuery = ""
        _channelInfo.value = null
        _mode.value = ScreenMode.SHORTS
        _header.value = "\u26A1 Shorts"
        currentExtractor = null
        nextPageUrl = null
        seenShortIds.clear()
        shortsQueryIndex = 0
        _ui.value = UiState.Loading
        requestScrollTop()
        updateBackFlag()

        primaryJob = viewModelScope.launch {
            try {
                val vids = withContext(Dispatchers.IO) {
                    supervisorScope {
                        val subShortsTask = async {
                            try {
                                val subs = subMgr.getAll()
                                if (subs.isEmpty()) return@async emptyList()
                                val randomSub = subs.random()
                                val ce = ServiceList.YouTube.getChannelExtractor(randomSub.url)
                                ce.fetchPage()
                                val shortsTab = ce.tabs.firstOrNull { tab ->
                                    tab.contentFilters.any { f -> f.contains("shorts", true) }
                                } ?: return@async emptyList()
                                val te = ServiceList.YouTube.getChannelTabExtractor(shortsTab)
                                te.fetchPage()
                                te.initialPage.items
                                    .filterIsInstance<StreamInfoItem>()
                                    .filter { !it.url.isNullOrBlank() }
                                    .map { it.toVideoItem() }
                                    .filter { it.effectiveIsShort() && seenShortIds.add(it.id) }
                                    .take(5)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }

                        val batchTask = async {
                            shortsMutex.withLock {
                                shortsExtractor = null
                                shortsNextPage = null
                                fetchShortsBatch(targetCount = 10)
                            }
                        }
                        (subShortsTask.await() + batchTask.await()).shuffled()
                    }
                }
                if (_mode.value == ScreenMode.SHORTS) {
                    _ui.value = if (vids.isEmpty()) UiState.Error("No Shorts found") else UiState.Videos(vids)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (_mode.value == ScreenMode.SHORTS) {
                    _ui.value = UiState.Error(e.localizedMessage ?: "Failed to load Shorts")
                }
            }
        }
    }

    fun loadChannel(url: String, name: String, tabFilter: String = "videos", pushStack: Boolean = true) {
        if (url.isBlank()) return
        cancelActiveLoads()
        val normTarget = SubscriptionManager.normalizeUrl(url)
        val sameChannel = _mode.value == ScreenMode.CHANNEL &&
            _channelInfo.value?.url?.let { SubscriptionManager.normalizeUrl(it) == normTarget } == true
        if (pushStack && !sameChannel) {
            pushCurrentToBackStack()
        }
        _mode.value = ScreenMode.CHANNEL
        _header.value = name
        currentExtractor = null
        nextPageUrl = null
        if (!sameChannel) {
            _channelInfo.value = ChannelInfo(url = url, name = name, selectedTab = tabFilter)
            cachedChannelTabs = emptyMap()
        } else {
            _channelInfo.value = _channelInfo.value?.copy(selectedTab = tabFilter)
        }
        _ui.value = UiState.Loading
        requestScrollTop()
        updateBackFlag()

        primaryJob = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val ce = ServiceList.YouTube.getChannelExtractor(url)
                    ce.fetchPage()
                    val resolvedName = runCatching { ce.name.ifBlank { name } }.getOrDefault(name)
                    val avatar = runCatching {
                        val raw = ce.avatars.maxByOrNull { it.width }?.url ?: ce.avatars.firstOrNull()?.url.orEmpty()
                        FormatUtils.optimizeThumbnail(raw)
                    }.getOrDefault("")
                    val subCount = runCatching { ce.subscriberCount }.getOrDefault(-1L)
                    val subText = if (subCount >= 0) "${FormatUtils.formatCompactCount(subCount)} subs" else ""

                    val tabsMap = LinkedHashMap<String, ListLinkHandler>()
                    for (t in ce.tabs) {
                        val filterName = t.contentFilters.firstOrNull()?.lowercase(Locale.ROOT) ?: continue
                        when {
                            filterName.contains("video") -> tabsMap["videos"] = t
                            filterName.contains("short") -> tabsMap["shorts"] = t
                            filterName.contains("live") || filterName.contains("stream") -> tabsMap["live"] = t
                            filterName.contains("playlist") -> tabsMap["playlists"] = t
                        }
                    }
                    if (tabsMap.isEmpty() && ce.tabs.isNotEmpty()) {
                        tabsMap["videos"] = ce.tabs.first()
                    }

                    val activeTabKey = if (tabsMap.containsKey(tabFilter)) tabFilter else tabsMap.keys.firstOrNull().orEmpty()
                    val tabHandler = tabsMap[activeTabKey] ?: throw IllegalStateException("No content tabs")
                    val te = ServiceList.YouTube.getChannelTabExtractor(tabHandler)
                    te.fetchPage()
                    val initialPage = te.initialPage

                    // Update cached avatar if already subscribed
                    if (subMgr.isSubscribed(url) && avatar.isNotBlank()) {
                        subMgr.subscribe(url, resolvedName, avatar)
                    }

                    val items = initialPage.items.mapNotNull { it.toVideoItemOrNull() }
                    ChannelLoadResult(
                        info = ChannelInfo(
                            url = url,
                            name = resolvedName,
                            avatarUrl = avatar,
                            subscriberText = subText,
                            availableTabs = tabsMap.keys.toList(),
                            selectedTab = activeTabKey
                        ),
                        tabs = tabsMap,
                        extractor = te,
                        nextPage = initialPage.nextPage,
                        videos = items
                    )
                }

                val isStillTarget = _mode.value == ScreenMode.CHANNEL &&
                    _channelInfo.value?.url?.let { SubscriptionManager.normalizeUrl(it) == normTarget } == true
                if (isStillTarget) {
                    cachedChannelTabs = result.tabs
                    currentExtractor = result.extractor
                    nextPageUrl = result.nextPage
                    _channelInfo.value = result.info
                    _header.value = result.info.name
                    _ui.value = if (result.videos.isEmpty()) UiState.Error("No items in this tab") else UiState.Videos(result.videos)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                val isStillTarget = _mode.value == ScreenMode.CHANNEL &&
                    _channelInfo.value?.url?.let { SubscriptionManager.normalizeUrl(it) == normTarget } == true
                if (isStillTarget) {
                    _ui.value = UiState.Error(e.localizedMessage ?: "Failed to load channel")
                }
            }
        }
    }

    fun switchChannelTab(tabKey: String) {
        val info = _channelInfo.value ?: return
        if (info.selectedTab == tabKey) return
        val handler = cachedChannelTabs[tabKey]
        if (handler == null) {
            loadChannel(info.url, info.name, tabKey, pushStack = false)
            return
        }
        cancelActiveLoads()
        currentExtractor = null
        nextPageUrl = null
        _channelInfo.value = info.copy(selectedTab = tabKey)
        _ui.value = UiState.Loading

        val targetChannelNorm = SubscriptionManager.normalizeUrl(info.url)
        primaryJob = viewModelScope.launch {
            try {
                val (te, nextPage, vids) = withContext(Dispatchers.IO) {
                    val extractor = ServiceList.YouTube.getChannelTabExtractor(handler)
                    extractor.fetchPage()
                    val page = extractor.initialPage
                    Triple(extractor as ListExtractor<InfoItem>, page.nextPage, page.items.mapNotNull { it.toVideoItemOrNull() })
                }
                val activeInfo = _channelInfo.value
                val isStillTarget = _mode.value == ScreenMode.CHANNEL &&
                    activeInfo != null &&
                    SubscriptionManager.normalizeUrl(activeInfo.url) == targetChannelNorm &&
                    activeInfo.selectedTab == tabKey
                if (isStillTarget) {
                    currentExtractor = te
                    nextPageUrl = nextPage
                    _ui.value = if (vids.isEmpty()) UiState.Error("No items in $tabKey") else UiState.Videos(vids)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                val activeInfo = _channelInfo.value
                val isStillTarget = _mode.value == ScreenMode.CHANNEL &&
                    activeInfo != null &&
                    SubscriptionManager.normalizeUrl(activeInfo.url) == targetChannelNorm &&
                    activeInfo.selectedTab == tabKey
                if (isStillTarget) {
                    _ui.value = UiState.Error(e.localizedMessage ?: "Failed to load tab")
                }
            }
        }
    }

    fun loadPlaylist(url: String, pushStack: Boolean = true) {
        if (url.isBlank()) return
        cancelActiveLoads()
        if (pushStack) {
            pushCurrentToBackStack()
        }
        lastPlaylistUrl = url
        currentExtractor = null
        nextPageUrl = null
        _mode.value = ScreenMode.PLAYLIST
        _header.value = "\uD83C\uDFB5 Playlist"
        _ui.value = UiState.Loading
        requestScrollTop()
        updateBackFlag()

        primaryJob = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val pe = ServiceList.YouTube.getPlaylistExtractor(url)
                    pe.fetchPage()
                    val page = pe.initialPage
                    @Suppress("UNCHECKED_CAST")
                    PlaylistLoadResult(
                        extractor = pe as? ListExtractor<InfoItem>,
                        nextPage = page.nextPage,
                        name = pe.name.orEmpty(),
                        videos = page.items
                            .filterIsInstance<StreamInfoItem>()
                            .filter { !it.url.isNullOrBlank() }
                            .map { it.toVideoItem() }
                    )
                }
                if (_mode.value == ScreenMode.PLAYLIST && lastPlaylistUrl == url) {
                    currentExtractor = result.extractor
                    nextPageUrl = result.nextPage
                    _header.value = "\uD83C\uDFB5 ${result.name.ifBlank { "Playlist" }}"
                    _ui.value = if (result.videos.isEmpty()) UiState.Error("Empty playlist") else UiState.Videos(result.videos)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (_mode.value == ScreenMode.PLAYLIST && lastPlaylistUrl == url) {
                    _ui.value = UiState.Error(e.localizedMessage ?: "Failed to load playlist")
                }
            }
        }
    }

    fun handleSignIn(accountName: String) {
        authMgr.clearMemoryCache()
        ytApi.invalidateCache()
        settingsMgr.accountName = accountName
        if (_mode.value == ScreenMode.SUBSCRIPTIONS) {
            showSubscriptions(forceApiSync = true)
        } else {
            loadMixedFeed(clear = true, resetStack = true)
        }
    }

    fun logout() {
        authMgr.clearMemoryCache()
        ytApi.invalidateCache()
        settingsMgr.clearAuth()
        loadMixedFeed(clear = true, resetStack = true)
    }

    fun goBack() {
        cancelActiveLoads()
        if (_mode.value == ScreenMode.TAGS && tagsDirty) {
            tagsDirty = false
            loadMixedFeed(clear = true, resetStack = true)
            return
        }
        if (backStack.isNotEmpty()) {
            val prev = backStack.removeLast()
            _mode.value = prev.mode
            _header.value = prev.header
            currentExtractor = prev.extractor
            nextPageUrl = prev.nextPage
            isMixedFeed = prev.isMixedFeed
            lastQuery = prev.lastQuery
            _searchFilter.value = prev.searchFilter
            lastPlaylistUrl = prev.lastPlaylistUrl
            _channelInfo.value = prev.channelInfo
            cachedChannelTabs = prev.channelTabs
            _ui.value = when (prev.mode) {
                ScreenMode.SUBSCRIPTIONS -> {
                    val s = subMgr.getAll()
                    if (s.isEmpty()) {
                        UiState.Error("No subscriptions yet.\nSign in or subscribe from any video/channel.")
                    } else {
                        UiState.Channels(s)
                    }
                }
                ScreenMode.FAVORITES -> {
                    val f = favMgr.getAll()
                    if (f.isEmpty()) UiState.Error("No saved videos yet.") else UiState.Videos(f)
                }
                ScreenMode.HISTORY -> {
                    val h = histMgr.getAll()
                    if (h.isEmpty()) UiState.Error("No watch history yet.") else UiState.History(h)
                }
                ScreenMode.DOWNLOADS -> {
                    val d = dlMgr.entriesFlow.value
                    viewModelScope.launch(Dispatchers.IO) { dlMgr.getAll() }
                    if (d.isEmpty()) UiState.Error("No offline downloads yet.") else UiState.Downloads(d)
                }
                else -> prev.ui
            }
            requestScrollTo(prev.scrollIndex, prev.scrollOffset)
            updateBackFlag()
            return
        }

        if (_mode.value != ScreenMode.FEED || lastQuery.isNotBlank()) {
            loadMixedFeed(clear = true, resetStack = true)
        }
    }

    fun retry() {
        when (resolveRetryTarget(_mode.value, lastQuery, lastPlaylistUrl, _channelInfo.value != null)) {
            RetryTarget.SEARCH -> search(lastQuery, filter = _searchFilter.value, pushStack = false)
            RetryTarget.MIXED_FEED -> loadMixedFeed(true)
            RetryTarget.SHORTS -> showShorts()
            RetryTarget.SUBSCRIPTIONS -> showSubscriptions(forceApiSync = true)
            RetryTarget.SUBS_FEED -> showSubscriptionsFeed(pushStack = false)
            RetryTarget.FAVORITES -> showFavorites()
            RetryTarget.HISTORY -> showHistory()
            RetryTarget.DOWNLOADS -> showDownloads()
            RetryTarget.PLAYLIST -> loadPlaylist(lastPlaylistUrl, pushStack = false)
            RetryTarget.CHANNEL -> _channelInfo.value?.let { loadChannel(it.url, it.name, it.selectedTab, pushStack = false) }
                ?: loadMixedFeed(true)
        }
    }

    private fun pushCurrentToBackStackIfFromFeed() {
        if (_mode.value == ScreenMode.FEED && _ui.value is UiState.Videos) {
            backStack.clear()
            pushCurrentToBackStack()
        }
    }

    /**
     * Fetches latest videos from subscribed channels:
     * - Uses fast batched YouTube Data API v3 when signed into Google
     * - Falls back to parallel NewPipeExtractor channel extraction for local-only subscriptions.
     */
    private suspend fun fetchRecentFromSubscriptions(maxChannels: Int, perChannel: Int): List<VideoItem> {
        val isSignedIn = settingsMgr.accountName.isNotBlank()
        val subs = if (isSignedIn) {
            val remote = ytApi.getSubscriptions()
            if (remote.isNotEmpty()) subMgr.mergeAndSaveRemote(remote) else subMgr.getAll()
        } else {
            subMgr.getAll()
        }
        if (subs.isEmpty()) return emptyList()

        val sampled = subs.shuffled().take(maxChannels)
        if (isSignedIn) {
            val ucIds = sampled.mapNotNull { extractYouTubeChannelId(it.url) }
            if (ucIds.isNotEmpty()) {
                val apiVids = ytApi.getLatestVideosForChannels(ucIds, maxPerChannel = perChannel)
                if (apiVids.isNotEmpty()) return apiVids
            }
        }

        // Local subscription fallback via NewPipeExtractor (interleaved round-robin across channels)
        val perChannelLists = supervisorScope {
            sampled.take(3).map { sub ->
                async {
                    try {
                        val ce = ServiceList.YouTube.getChannelExtractor(sub.url)
                        ce.fetchPage()
                        val tab = ce.tabs.firstOrNull { t ->
                            t.contentFilters.any { f -> f.contains("video", ignoreCase = true) }
                        } ?: ce.tabs.firstOrNull() ?: return@async emptyList()
                        val te = ServiceList.YouTube.getChannelTabExtractor(tab)
                        te.fetchPage()
                        te.initialPage.items
                            .filterIsInstance<StreamInfoItem>()
                            .filter { !it.url.isNullOrBlank() }
                            .take(perChannel)
                            .map { it.toVideoItem() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }.awaitAll()
        }
        return interleaveLists(perChannelLists)
    }

    private suspend fun loadTagPageThreadSafe(tag: String): List<VideoItem> {
        if (tagEnded.contains(tag)) return emptyList()
        val mutex = tagMutexes.getOrPut(tag) { Mutex() }
        return mutex.withLock {
            val existingExt = tagExtractors[tag]
            if (existingExt == null) {
                val ext = ServiceList.YouTube.getSearchExtractor(tag)
                @Suppress("UNCHECKED_CAST")
                val listExt = ext as ListExtractor<InfoItem>
                ext.fetchPage()
                currentCoroutineContext().ensureActive()
                tagExtractors[tag] = listExt
                val next = ext.initialPage.nextPage
                if (next != null) tagPages[tag] = next else tagEnded.add(tag)
                ext.initialPage.items.mapNotNull { it.toVideoItemOrNull() }
            } else {
                val nextPage = tagPages[tag] ?: run {
                    tagEnded.add(tag)
                    return@withLock emptyList()
                }
                val page = existingExt.getPage(nextPage)
                currentCoroutineContext().ensureActive()
                val next = page.nextPage
                if (next != null) tagPages[tag] = next else {
                    tagPages.remove(tag)
                    tagEnded.add(tag)
                }
                page.items.mapNotNull { it.toVideoItemOrNull() }
            }
        }
    }

    private fun fetchShortsBatch(targetCount: Int): List<VideoItem> {
        val batch = mutableListOf<VideoItem>()
        var pagesTried = 0
        while (batch.size < targetCount && pagesTried < 6) {
            batch.addAll(fetchShortsPage())
            pagesTried++
        }
        if (batch.isEmpty()) {
            seenShortIds.clear()
            batch.addAll(fetchShortsPage())
        }
        return batch.shuffled()
    }

    private fun fetchShortsPage(): List<VideoItem> {
        val ext = shortsExtractor
        val np = shortsNextPage
        val items = if (ext == null || np == null) {
            val created = createShortsExtractor()
            created.initialPage.items
        } else {
            val page = ext.getPage(np)
            shortsNextPage = page.nextPage
            page.items
        }
        return items.mapNotNull { it.toVideoItemOrNull() }
            .filter { it.effectiveIsShort() && seenShortIds.add(it.id) }
    }

    private fun createShortsExtractor(): ListExtractor<InfoItem> {
        val query = SHORTS_QUERIES[shortsQueryIndex % SHORTS_QUERIES.size]
        shortsQueryIndex = (shortsQueryIndex + 1) % SHORTS_QUERIES.size
        val ext = ServiceList.YouTube.getSearchExtractor(query)
        @Suppress("UNCHECKED_CAST")
        val listExt = ext as ListExtractor<InfoItem>
        ext.fetchPage()
        shortsExtractor = listExt
        shortsNextPage = ext.initialPage.nextPage
        return listExt
    }
}

internal fun ScreenMode.canPageVideos(): Boolean =
    this == ScreenMode.FEED ||
        this == ScreenMode.CHANNEL ||
        this == ScreenMode.PLAYLIST ||
        this == ScreenMode.SHORTS

internal fun ScreenMode.canShowVideos(): Boolean =
    this == ScreenMode.FEED ||
        this == ScreenMode.SUBS_FEED ||
        this == ScreenMode.CHANNEL ||
        this == ScreenMode.PLAYLIST ||
        this == ScreenMode.SHORTS ||
        this == ScreenMode.FAVORITES
