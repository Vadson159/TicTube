package com.tictube

import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import java.util.Locale

class ModelsAndManagersTest {

    @Test
    fun videoItemEffectiveIsShort_handlesBoundariesAndTypes() {
        val live = VideoItem("1", "Live", "Ch", "LIVE", isLive = true, durationSec = 30)
        assertFalse(live.effectiveIsShort())

        val playlist = VideoItem("2", "PL", "Ch", "10 videos", type = ItemType.PLAYLIST, durationSec = 30)
        assertFalse(playlist.effectiveIsShort())

        val channel = VideoItem("2b", "Channel", "10K subs", "Channel", type = ItemType.CHANNEL, durationSec = 30)
        assertFalse(channel.effectiveIsShort())

        val shortsUrl = VideoItem("3", "S", "Ch", "", videoUrl = "https://www.youtube.com/shorts/abc")
        assertTrue(shortsUrl.effectiveIsShort())

        val short62 = VideoItem("4", "S", "Ch", "1:02", durationSec = 62)
        assertTrue(short62.effectiveIsShort())

        val regular63 = VideoItem("5", "R", "Ch", "1:03", durationSec = 63)
        assertFalse(regular63.effectiveIsShort())

        val textOnlyShort = VideoItem("6", "T", "Ch", "0:45", durationSec = 0)
        assertTrue(textOnlyShort.effectiveIsShort())

        val textOnlyLong = VideoItem("7", "L", "Ch", "1:05:00", durationSec = 0)
        assertFalse(textOnlyLong.effectiveIsShort())

        val malformedText = VideoItem("8", "M", "Ch", "invalid", durationSec = 0)
        assertFalse(malformedText.effectiveIsShort())
    }

    @Test
    fun downloadManagerFileNameFor_doesNotMisclassifyVideoIdsContainingM4aOrAudio() {
        // Regression: video ID containing "m4a" or "audio" must remain .mp4 when isAudioOnly=false!
        val videoName = DownloadManager.fileNameFor(
            identity = "https://www.youtube.com/watch?v=xM4aAuDiO99",
            title = "Great Video!",
            isAudioOnly = false
        )
        assertTrue("Expected .mp4, got $videoName", videoName.endsWith(".mp4"))

        val audioName = DownloadManager.fileNameFor(
            identity = "https://www.youtube.com/watch?v=xM4aAuDiO99",
            title = "Great Video!",
            isAudioOnly = true
        )
        assertTrue("Expected .m4a, got $audioName", audioName.endsWith(".m4a"))

        // Different YouTube URL formats for the same video should hash to identical filenames
        val fromWatch = DownloadManager.fileNameFor("https://www.youtube.com/watch?v=dQw4w9WgXcQ", "Song", false)
        val fromShortDomain = DownloadManager.fileNameFor("https://youtu.be/dQw4w9WgXcQ", "Song", false)
        assertEquals(fromWatch, fromShortDomain)
    }

    @Test
    fun downloadManagerIsAudioStreamUrl_matchesMimeOnly() {
        assertTrue(DownloadManager.isAudioStreamUrl("https://rr1.googlevideo.com/videoplayback?mime=audio%2Fmp4"))
        assertTrue(DownloadManager.isAudioStreamUrl("https://rr1.googlevideo.com/videoplayback?mime%3Daudio%2Fwebm"))
        assertFalse(DownloadManager.isAudioStreamUrl("https://rr1.googlevideo.com/videoplayback?mime=video%2Fmp4"))
    }

    @Test
    fun subscriptionManagerNormalizeUrl_unifiesHttpMobileAndTrailingSlashes() {
        val a = SubscriptionManager.normalizeUrl("http://m.youtube.com/channel/UC12345/?si=1#tab")
        val b = SubscriptionManager.normalizeUrl("https://www.youtube.com/channel/UC12345/")
        val c = SubscriptionManager.normalizeUrl("https://youtube.com/channel/UC12345")
        assertEquals(b, a)
        assertEquals(b, c)
    }

    @Test
    fun historyManagerSanitizeResumeAndLegacyParsing() {
        // Completed video (>15s, within last 4s) resets resume pos to 0 and marks completed
        val (posDone, completed) = HistoryManager.sanitizeResumePosition(
            positionMs = 117_000L,
            durationMs = 120_000L,
            previousPositionMs = 50_000L
        )
        assertEquals(0L, posDone)
        assertTrue(completed)

        // Mid-video preserves position and is not completed
        val (posMid, notCompleted) = HistoryManager.sanitizeResumePosition(
            positionMs = 45_000L,
            durationMs = 120_000L,
            previousPositionMs = 10_000L
        )
        assertEquals(45_000L, posMid)
        assertFalse(notCompleted)

        // Legacy string with "||" inside video title parses cleanly without truncation
        val parsed = HistoryManager.parseLegacyEntry(
            "1700000000||https://youtu.be/abc12345678||Part 1 || Epic Remix||42000"
        )
        assertNotNull(parsed)
        assertEquals(1700000000L, parsed!!.timestamp)
        assertEquals("https://youtu.be/abc12345678", parsed.url)
        assertEquals("Part 1 || Epic Remix", parsed.title)
        assertEquals(42000L, parsed.positionMs)

        // Malformed legacy entry safely returns null
        assertNull(HistoryManager.parseLegacyEntry("corrupted_without_separators"))

        // HistoryEntry progressFraction shows 1f when completed
        val doneEntry = HistoryEntry("u", "t", 1L, positionMs = 0L, durationMs = 120_000L, completed = true)
        assertEquals(1f, doneEntry.progressFraction, 0.001f)
    }

    @Test
    fun historyManagerSanitizeResume_preservesUnspecifiedAndHandlesShortVideosAndEncodedLocalUris() {
        // Regression: unspecified (0, 0) call on existing entry with known duration must NOT wipe resume pos!
        val (keptPos, keptDone) = HistoryManager.sanitizeResumePosition(
            positionMs = 0L,
            durationMs = 600_000L,
            previousPositionMs = 300_000L,
            preservePreviousWhenUnspecified = true
        )
        assertEquals(300_000L, keptPos)
        assertFalse(keptDone)

        // Regression: short 12s video at 12s must mark completed and reset to 0L (avoid instant-end on replay!)
        val (shortEndPos, shortEndDone) = HistoryManager.sanitizeResumePosition(
            positionMs = 12_000L,
            durationMs = 12_000L,
            previousPositionMs = 0L,
            preservePreviousWhenUnspecified = false
        )
        assertEquals(0L, shortEndPos)
        assertTrue(shortEndDone)

        // Boundary: 3s video at 0ms must NOT falsely complete!
        val (shortStartPos, shortStartDone) = HistoryManager.sanitizeResumePosition(
            positionMs = 0L,
            durationMs = 3_000L,
            previousPositionMs = 0L,
            preservePreviousWhenUnspecified = false
        )
        assertEquals(0L, shortStartPos)
        assertFalse(shortStartDone)

        // Percent-encoded file URI matches decoded raw file path
        assertEquals(
            "/data/user/0/com.tictube/files/downloads/my video#1.mp4",
            HistoryManager.normalizeLocalKey("file:///data/user/0/com.tictube/files/downloads/my%20video%231.mp4")
        )
    }

    @Test
    fun subscriptionManagerNormalizeUrl_handlesTurkishLocaleAndTabSuffixes() {
        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale("tr", "TR"))
            val a = SubscriptionManager.normalizeUrl("HTTPS://M.YOUTUBE.COM/CHANNEL/UCII12345/VIDEOS?si=1")
            val b = SubscriptionManager.normalizeUrl("https://www.youtube.com/channel/ucii12345/featured/")
            val c = SubscriptionManager.normalizeUrl("https://www.youtube.com/channel/ucii12345")
            assertEquals("https://www.youtube.com/channel/ucii12345", a)
            assertEquals(c, a)
            assertEquals(c, b)
        } finally {
            Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun downloadManagerFileNameFor_collapsesUnderscoresAndHandlesNonAscii() {
        val clean = DownloadManager.fileNameFor("https://youtu.be/abc12345678", "Hello   !!!   World", false)
        assertFalse("Unexpected repeated underscores in $clean", clean.contains("__"))
        assertTrue(clean.startsWith("Hello_World_"))

        val cyrillic = DownloadManager.fileNameFor("https://youtu.be/abc12345678", "Музыка для бега", true)
        assertTrue(cyrillic.startsWith("video_"))
        assertTrue(cyrillic.endsWith(".m4a"))
    }

    @Test
    fun playbackServiceSleepTimer_deadlineMathRoundsUpAndHandlesDozeOvershoot() {
        assertEquals(60L, PlaybackService.computeSleepRemainingSec(deadlineElapsedMs = 70_000L, nowElapsedMs = 10_000L))
        assertEquals(1L, PlaybackService.computeSleepRemainingSec(deadlineElapsedMs = 10_001L, nowElapsedMs = 10_000L))
        assertEquals(0L, PlaybackService.computeSleepRemainingSec(deadlineElapsedMs = 10_000L, nowElapsedMs = 10_000L))
        // After deep Doze wakeup past deadline
        assertEquals(0L, PlaybackService.computeSleepRemainingSec(deadlineElapsedMs = 10_000L, nowElapsedMs = 95_000L))
    }

    @Test
    fun playbackServiceQualityReload_resumesFromHistoryDuringInitialLoadAndErrorOnly() {
        // Switching quality while still loading at 0ms must resume from history & auto-play
        val duringLoad = PlaybackService.computeQualityReloadParams(
            hasError = false,
            isLoading = true,
            currentPositionMs = 0L,
            playWhenReady = false
        )
        assertTrue(duringLoad.resumeFromHistory)
        assertEquals(-1L, duringLoad.explicitPositionMs)
        assertTrue(duringLoad.autoPlay)

        // Switching quality after an error at 500ms resumes from history
        val afterError = PlaybackService.computeQualityReloadParams(
            hasError = true,
            isLoading = false,
            currentPositionMs = 500L,
            playWhenReady = false
        )
        assertTrue(afterError.resumeFromHistory)
        assertEquals(-1L, afterError.explicitPositionMs)
        assertTrue(afterError.autoPlay)

        // Switching quality mid-playback while paused preserves exact timestamp and pause state
        val midPaused = PlaybackService.computeQualityReloadParams(
            hasError = false,
            isLoading = false,
            currentPositionMs = 45_000L,
            playWhenReady = false
        )
        assertFalse(midPaused.resumeFromHistory)
        assertEquals(45_000L, midPaused.explicitPositionMs)
        assertFalse(midPaused.autoPlay)

        // Switching quality during active playback near start (500ms) keeps exact position
        val activeStart = PlaybackService.computeQualityReloadParams(
            hasError = false,
            isLoading = false,
            currentPositionMs = 500L,
            playWhenReady = true
        )
        assertFalse(activeStart.resumeFromHistory)
        assertEquals(500L, activeStart.explicitPositionMs)
        assertTrue(activeStart.autoPlay)
    }

    @Test
    fun playbackServiceSpeedCyclingAndFormatting() {
        assertEquals(1.0f, PlaybackService.nextSpeedAfter(0.75f), 0.001f)
        assertEquals(1.25f, PlaybackService.nextSpeedAfter(1.0f), 0.001f)
        assertEquals(1.5f, PlaybackService.nextSpeedAfter(1.25f), 0.001f)
        assertEquals(2.0f, PlaybackService.nextSpeedAfter(1.5f), 0.001f)
        assertEquals(0.75f, PlaybackService.nextSpeedAfter(2.0f), 0.001f)
        // Unknown custom speed falls back to index 0 (0.75f)
        assertEquals(0.75f, PlaybackService.nextSpeedAfter(1.8f), 0.001f)

        assertEquals("1x", fmtSpeed(1.0f))
        assertEquals("2x", fmtSpeed(2.0f))
        assertEquals("0.75x", fmtSpeed(0.75f))
        assertEquals("1.25x", fmtSpeed(1.25f))
    }

    @Test
    fun downloadManagerActiveJobRegistry_maintainsKeyConsistencyAcrossAudioFallback() {
        val registry = DownloadManager.ActiveJobRegistry()
        val job = Job()
        val mp4Key = DownloadManager.fileNameFor("https://youtu.be/abc12345678", "Podcast", isAudioOnly = false)
        val m4aKey = DownloadManager.fileNameFor("https://youtu.be/abc12345678", "Podcast", isAudioOnly = true)

        assertTrue(registry.register(mp4Key, job))
        // Duplicate active registration must be rejected
        assertFalse(registry.register(mp4Key, Job()))

        // 403 refresh switches download from .mp4 -> .m4a
        assertTrue(registry.rebind(mp4Key, m4aKey, job))
        assertFalse(registry.containsKey(mp4Key))
        assertTrue(registry.containsKey(m4aKey))

        // Cancelling under the rebound .m4a key cancels the running job cleanly
        val cancelled = registry.cancel(m4aKey)
        assertEquals(job, cancelled)
        assertTrue(job.isCancelled)
        assertFalse(registry.containsKey(m4aKey))

        // Regression: cancelling BEFORE rebind must prevent zombie rebind
        val job2 = Job()
        assertTrue(registry.register(mp4Key, job2))
        assertNotNull(registry.cancel(mp4Key))
        assertFalse(registry.rebind(mp4Key, m4aKey, job2))
        assertFalse(registry.containsKey(m4aKey))
    }

    @Test
    fun mainViewModelInterleaveLists_balancesUnevenAndEmptyInputs() {
        assertEquals(emptyList<String>(), MainViewModel.interleaveLists<String>(emptyList()))
        assertEquals(emptyList<String>(), MainViewModel.interleaveLists<String>(listOf(emptyList(), emptyList())))
        assertEquals(
            listOf("a1", "b1", "c1", "a2", "c2", "c3"),
            MainViewModel.interleaveLists(
                listOf(
                    listOf("a1", "a2"),
                    listOf("b1"),
                    emptyList(),
                    listOf("c1", "c2", "c3")
                )
            )
        )
    }

    @Test
    fun searchFilter_mapsToNewPipeYoutubeContentFilters() {
        assertEquals(emptyList<String>(), SearchFilter.ALL.contentFilters)
        assertEquals(listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), SearchFilter.VIDEOS.contentFilters)
        assertEquals(listOf(YoutubeSearchQueryHandlerFactory.CHANNELS), SearchFilter.CHANNELS.contentFilters)
        assertEquals(listOf(YoutubeSearchQueryHandlerFactory.PLAYLISTS), SearchFilter.PLAYLISTS.contentFilters)
    }

    @Test
    fun playbackServiceQualityReload_preservesPendingStateDuringRapidQualitySwitches() {
        // Rapidly cycling quality twice while paused at 150s (second tap arrives while first reload is still loading)
        val rapidWhilePaused = PlaybackService.computeQualityReloadParams(
            hasError = false,
            isLoading = true,
            currentPositionMs = 0L,
            playWhenReady = true,
            pendingPositionMs = 150_000L,
            pendingAutoPlay = false
        )
        assertFalse(rapidWhilePaused.resumeFromHistory)
        assertEquals(150_000L, rapidWhilePaused.explicitPositionMs)
        assertFalse(rapidWhilePaused.autoPlay)

        // Rapidly cycling quality during error recovery preserves saved error timestamp and auto-plays
        val duringErrorRecovery = PlaybackService.computeQualityReloadParams(
            hasError = false,
            isLoading = true,
            currentPositionMs = 0L,
            playWhenReady = false,
            pendingPositionMs = 88_000L,
            pendingAutoPlay = true
        )
        assertFalse(duringErrorRecovery.resumeFromHistory)
        assertEquals(88_000L, duringErrorRecovery.explicitPositionMs)
        assertTrue(duringErrorRecovery.autoPlay)
    }

    @Test
    fun playbackServiceShouldPersistPosition_excludesLiveLoadingAndBlankUrls() {
        assertFalse(PlaybackService.shouldPersistPosition(PlaybackSnapshot(currentUrl = "")))
        assertFalse(PlaybackService.shouldPersistPosition(PlaybackSnapshot(currentUrl = "https://youtu.be/abc", isLive = true)))
        assertFalse(PlaybackService.shouldPersistPosition(PlaybackSnapshot(currentUrl = "https://youtu.be/abc", isLoading = true)))
        assertTrue(PlaybackService.shouldPersistPosition(PlaybackSnapshot(currentUrl = "https://youtu.be/abc")))
        assertTrue(PlaybackService.shouldPersistPosition(PlaybackSnapshot(currentUrl = "file:///downloads/a.mp4", isLocal = true)))
    }

    @Test
    fun downloadManagerActiveJobRegistry_deduplicatesBySourceAndCancelsBySource() {
        val registry = DownloadManager.ActiveJobRegistry()
        val job1 = Job()
        val mp4Key = DownloadManager.fileNameFor("https://www.youtube.com/watch?v=abc12345678", "Song", isAudioOnly = false)
        val m4aKey = DownloadManager.fileNameFor("https://youtu.be/abc12345678", "Song", isAudioOnly = true)
        val sourceId = DownloadManager.normalizeSourceId("https://www.youtube.com/watch?v=abc12345678")

        assertEquals("abc12345678", sourceId)
        assertTrue(registry.register(mp4Key, job1, sourceId))
        assertTrue(registry.isRegistered(mp4Key, job1))
        // Different format for the same video ID must be blocked while first download is active
        assertFalse(registry.register(m4aKey, Job(), sourceId))

        // cancelBySource cancels active job under its current key
        val cancelledKeys = registry.cancelBySource(sourceId)
        assertEquals(listOf(mp4Key), cancelledKeys)
        assertTrue(job1.isCancelled)
        assertFalse(registry.containsKey(mp4Key))

        // After completion, same key/source can be registered again cleanly
        val completedJob = Job().apply { complete() }
        assertTrue(registry.register(mp4Key, completedJob, sourceId))
        val freshJob = Job()
        assertTrue(registry.register(mp4Key, freshJob, sourceId))
        assertTrue(registry.isRegistered(mp4Key, freshJob))
        registry.remove(mp4Key, freshJob)
        assertFalse(registry.containsKey(mp4Key))
    }

    @Test
    fun downloadManagerMatchesSource_unifiesVideoIdAcrossUrlFormats() {
        assertTrue(
            DownloadManager.matchesSource(
                "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
                "https://youtu.be/dQw4w9WgXcQ?si=abc"
            )
        )
        assertTrue(
            DownloadManager.matchesSource(
                "https://www.youtube.com/shorts/shortId1234",
                "https://www.youtube.com/watch?v=shortId1234"
            )
        )
        assertFalse(DownloadManager.matchesSource("https://youtu.be/aaa11111111", "https://youtu.be/bbb22222222"))
        assertFalse(DownloadManager.matchesSource("", "https://youtu.be/aaa11111111"))
        assertFalse(DownloadManager.matchesSource("https://youtu.be/aaa11111111", "   "))
    }

    @Test
    fun mainViewModelNavigationHelpers_coverBackStackAndRetryTargets() {
        val loadedVideos = UiState.Videos(emptyList())
        assertFalse(MainViewModel.shouldPushSnapshot(ScreenMode.SEARCH, loadedVideos))
        assertFalse(MainViewModel.shouldPushSnapshot(ScreenMode.TAGS, loadedVideos))
        assertFalse(MainViewModel.shouldPushSnapshot(ScreenMode.SETTINGS, loadedVideos))
        assertFalse(MainViewModel.shouldPushSnapshot(ScreenMode.FEED, UiState.Loading))
        assertTrue(MainViewModel.shouldPushSnapshot(ScreenMode.FEED, loadedVideos))
        assertTrue(MainViewModel.shouldPushSnapshot(ScreenMode.CHANNEL, loadedVideos))

        assertEquals(RetryTarget.MIXED_FEED, MainViewModel.resolveRetryTarget(ScreenMode.FEED, "", "", false))
        assertEquals(RetryTarget.SEARCH, MainViewModel.resolveRetryTarget(ScreenMode.FEED, "kotlin", "", false))
        assertEquals(RetryTarget.SHORTS, MainViewModel.resolveRetryTarget(ScreenMode.SHORTS, "", "", false))
        assertEquals(RetryTarget.SUBSCRIPTIONS, MainViewModel.resolveRetryTarget(ScreenMode.SUBSCRIPTIONS, "", "", false))
        assertEquals(RetryTarget.SUBS_FEED, MainViewModel.resolveRetryTarget(ScreenMode.SUBS_FEED, "", "", false))
        assertEquals(RetryTarget.FAVORITES, MainViewModel.resolveRetryTarget(ScreenMode.FAVORITES, "", "", false))
        assertEquals(RetryTarget.HISTORY, MainViewModel.resolveRetryTarget(ScreenMode.HISTORY, "", "", false))
        assertEquals(RetryTarget.DOWNLOADS, MainViewModel.resolveRetryTarget(ScreenMode.DOWNLOADS, "", "", false))
        assertEquals(RetryTarget.PLAYLIST, MainViewModel.resolveRetryTarget(ScreenMode.PLAYLIST, "", "https://yt/pl", false))
        assertEquals(RetryTarget.MIXED_FEED, MainViewModel.resolveRetryTarget(ScreenMode.PLAYLIST, "", "", false))
        assertEquals(RetryTarget.CHANNEL, MainViewModel.resolveRetryTarget(ScreenMode.CHANNEL, "", "", true))
        assertEquals(RetryTarget.MIXED_FEED, MainViewModel.resolveRetryTarget(ScreenMode.CHANNEL, "", "", false))
        assertEquals(RetryTarget.MIXED_FEED, MainViewModel.resolveRetryTarget(ScreenMode.SETTINGS, "", "", false))
    }

    @Test
    fun computeChaptersHeaderIndex_matchesInfoPageItemLayout() {
        // Minimal: back + title + quick_toggles = 3
        assertEquals(
            3,
            computeChaptersHeaderIndex(
                hasStats = false,
                queueSize = 1,
                currentIndex = 0,
                queueExpanded = false,
                showChannelCard = false,
                hasDescription = false
            )
        )
        // With stats + collapsed queue + channel + description: 3 + 1 + 1 + 1 + 1 = 7
        assertEquals(
            7,
            computeChaptersHeaderIndex(
                hasStats = true,
                queueSize = 5,
                currentIndex = 1,
                queueExpanded = false,
                showChannelCard = true,
                hasDescription = true
            )
        )
        // With expanded large queue (20 items -> clamped to 12-item slice): 3 + 1 + 1 + 12 + 1 + 1 = 19
        assertEquals(
            19,
            computeChaptersHeaderIndex(
                hasStats = true,
                queueSize = 20,
                currentIndex = 5,
                queueExpanded = true,
                showChannelCard = true,
                hasDescription = true
            )
        )
    }

    @Test
    fun playbackServiceLoadingSnapshot_clearsStaleChannelAndStreamMetadata() {
        val dummyResolved = ResolvedStream(
            sourceUrl = "https://youtu.be/oldVid12345",
            primaryUrl = "https://stream/old",
            secondaryAudioUrl = null,
            downloadUrl = "",
            isDownloadAudioOnly = false,
            isHls = false,
            isAudioOnly = false,
            isLive = false,
            isShort = false,
            resolvedQualityLabel = "720p",
            title = "Old",
            uploaderName = "Channel A",
            uploaderUrl = "https://www.youtube.com/channel/UCold",
            uploaderAvatarUrl = "https://img/old.jpg",
            subscriberCount = 500_000L,
            thumbnailUrl = "",
            durationSec = 100L,
            viewCount = 1L,
            likeCount = 1L,
            uploadDate = "",
            description = "",
            chapters = emptyList(),
            relatedVideos = emptyList()
        )
        val stale = PlaybackSnapshot(
            hasMedia = true,
            isPlaying = true,
            isLoading = false,
            errorMsg = "Previous error",
            offlineFallbackPath = "/old/file.mp4",
            currentUrl = "https://youtu.be/oldVid12345",
            title = "Old Video",
            channel = "Channel A",
            uploaderUrl = "https://www.youtube.com/channel/UCold",
            uploaderAvatarUrl = "https://img/old.jpg",
            subscriberCount = 500_000L,
            isLive = true,
            resolvedStream = dummyResolved
        )

        val nextTrack = QueueTrack("https://youtu.be/newVid67890", "New Video", "Channel B", "https://img/new.jpg")
        val loadingOnline = PlaybackService.loadingSnapshotForTrack(
            base = stale,
            track = nextTrack,
            tracks = listOf(nextTrack),
            currentIndex = 0,
            playbackContext = PlaybackContext.FEED
        )
        assertTrue(loadingOnline.hasMedia)
        assertTrue(loadingOnline.isLoading)
        assertFalse(loadingOnline.isPlaying)
        assertFalse(loadingOnline.isLive)
        assertNull(loadingOnline.errorMsg)
        assertNull(loadingOnline.offlineFallbackPath)
        assertNull(loadingOnline.resolvedStream)
        assertEquals("", loadingOnline.uploaderUrl)
        assertEquals("", loadingOnline.uploaderAvatarUrl)
        assertEquals(-1L, loadingOnline.subscriberCount)
        assertEquals("New Video", loadingOnline.title)
        assertEquals("Channel B", loadingOnline.channel)

        val offlineAudio = QueueTrack("file:///downloads/pod.m4a", "Podcast", "Offline")
        val loadingLocal = PlaybackService.loadingSnapshotForTrack(
            base = stale,
            track = offlineAudio,
            tracks = listOf(offlineAudio),
            currentIndex = 0,
            playbackContext = PlaybackContext.DOWNLOADS
        )
        assertTrue(loadingLocal.isLocal)
        assertTrue(loadingLocal.isAudioOnly)
        assertEquals("", loadingLocal.uploaderUrl)
        assertEquals(-1L, loadingLocal.subscriberCount)
    }

    @Test
    fun playbackServiceCommandHelpers_handleQueueUpNextLiveAndPreviousBoundaries() {
        val relatedVideo = VideoItem("rel1", "Next", "Ch", "1:00", videoUrl = "https://youtu.be/rel12345678")
        val resolvedWithRelated = ResolvedStream(
            sourceUrl = "https://youtu.be/cur12345678",
            primaryUrl = "https://stream",
            secondaryAudioUrl = null,
            downloadUrl = "",
            isDownloadAudioOnly = false,
            isHls = false,
            isAudioOnly = true,
            isLive = true,
            isShort = false,
            resolvedQualityLabel = "LIVE \uD83C\uDFA7",
            title = "Live",
            uploaderName = "Ch",
            uploaderUrl = "",
            uploaderAvatarUrl = "",
            subscriberCount = -1L,
            thumbnailUrl = "",
            durationSec = 0L,
            viewCount = -1L,
            likeCount = -1L,
            uploadDate = "",
            description = "",
            chapters = emptyList(),
            relatedVideos = listOf(relatedVideo)
        )

        // canAdvanceNext
        val twoTracks = listOf(QueueTrack("u1", "1"), QueueTrack("u2", "2"))
        assertTrue(PlaybackService.canAdvanceNext(PlaybackSnapshot(queue = twoTracks, currentIndex = 0)))
        assertTrue(PlaybackService.canAdvanceNext(PlaybackSnapshot(isLocal = false, resolvedStream = resolvedWithRelated)))
        assertFalse(PlaybackService.canAdvanceNext(PlaybackSnapshot(isLocal = true, resolvedStream = resolvedWithRelated)))
        assertFalse(PlaybackService.canAdvanceNext(PlaybackSnapshot(isLocal = false, resolvedStream = null)))

        // canSeekPreviousInTrack: never rewind Live streams when no previous track exists
        assertTrue(PlaybackService.canSeekPreviousInTrack(PlaybackSnapshot(queue = twoTracks, currentIndex = 1, isLive = true), 0L))
        assertFalse(PlaybackService.canSeekPreviousInTrack(PlaybackSnapshot(isLive = true), 60_000L))
        assertFalse(PlaybackService.canSeekPreviousInTrack(PlaybackSnapshot(isLive = false), 4_000L))
        assertTrue(PlaybackService.canSeekPreviousInTrack(PlaybackSnapshot(isLive = false), 4_001L))

        // shouldReloadForLiveAudioToggle
        assertTrue(
            PlaybackService.shouldReloadForLiveAudioToggle(
                PlaybackSnapshot(isLive = true, isLocal = false, isAudioOnly = true, resolvedStream = resolvedWithRelated)
            )
        )
        assertFalse(
            PlaybackService.shouldReloadForLiveAudioToggle(
                PlaybackSnapshot(
                    isLive = true,
                    isLocal = false,
                    isAudioOnly = true,
                    resolvedStream = resolvedWithRelated.copy(isHls = true)
                )
            )
        )
        assertFalse(
            PlaybackService.shouldReloadForLiveAudioToggle(
                PlaybackSnapshot(isLive = true, isLocal = false, isAudioOnly = false, resolvedStream = resolvedWithRelated)
            )
        )
    }

    @Test
    fun mainViewModelExtractYouTubeChannelId_preservesCaseAndStripsTabAndQueryParams() {
        assertEquals(
            "UC_x5XG1OV2P6uZZ5FSM9Ttw",
            MainViewModel.extractYouTubeChannelId("https://www.youtube.com/channel/UC_x5XG1OV2P6uZZ5FSM9Ttw/videos?si=abc#top")
        )
        assertEquals(
            "UC_x5XG1OV2P6uZZ5FSM9Ttw",
            MainViewModel.extractYouTubeChannelId("https://m.youtube.com/channel/UC_x5XG1OV2P6uZZ5FSM9Ttw/SHORTS/")
        )
        assertEquals(
            "UC_x5XG1OV2P6uZZ5FSM9Ttw",
            MainViewModel.extractYouTubeChannelId("https://www.youtube.com/channel/UC_x5XG1OV2P6uZZ5FSM9Ttw")
        )
        assertNull(MainViewModel.extractYouTubeChannelId("https://www.youtube.com/@mkbhd"))
        assertNull(MainViewModel.extractYouTubeChannelId("https://www.youtube.com/channel/UCshort"))
        assertNull(MainViewModel.extractYouTubeChannelId("   "))
    }

    @Test
    fun computeQueueWindow_clampsOutOfBoundsAndEmptyQueuesSafely() {
        assertTrue(computeQueueWindow(queueSize = 0, currentIndex = 0).isEmpty())
        assertEquals(2..4, computeQueueWindow(queueSize = 5, currentIndex = 99))
        assertEquals(0..4, computeQueueWindow(queueSize = 5, currentIndex = -3))
        assertEquals(3..14, computeQueueWindow(queueSize = 20, currentIndex = 5))
        // Clamped out-of-bounds index still produces exact chapters header index (3 + 1 queue_hdr + 3 slice items = 7)
        assertEquals(
            7,
            computeChaptersHeaderIndex(
                hasStats = false,
                queueSize = 5,
                currentIndex = 99,
                queueExpanded = true,
                showChannelCard = false,
                hasDescription = false
            )
        )
    }
}
