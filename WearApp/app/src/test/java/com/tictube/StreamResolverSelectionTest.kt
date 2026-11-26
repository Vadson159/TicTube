package com.tictube

import com.tictube.StreamResolver.toVideoItemOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.stream.Description

class StreamResolverSelectionTest {

    private fun sampleData(
        isLive: Boolean = false,
        hlsUrl: String? = null,
        muxed: List<StreamResolver.CandidateVideo> = emptyList(),
        adaptive: List<StreamResolver.CandidateVideo> = emptyList(),
        audios: List<StreamResolver.CandidateAudio> = emptyList()
    ) = StreamResolver.CachedStreamData(
        fetchedAtMs = 1_000L,
        sourceUrl = "https://www.youtube.com/watch?v=testVideo11",
        title = "Test Video",
        uploaderName = "Test Channel",
        uploaderUrl = "https://www.youtube.com/channel/UC123",
        uploaderAvatarUrl = "",
        subscriberCount = 1000L,
        thumbnailUrl = "https://i.ytimg.com/vi/testVideo11/mqdefault.jpg",
        durationSec = 180L,
        viewCount = 5000L,
        likeCount = 200L,
        uploadDate = "2026-01-01",
        description = "Desc",
        isLive = isLive,
        isShort = false,
        hlsUrl = hlsUrl,
        muxedVideos = muxed,
        adaptiveVideos = adaptive,
        audios = audios,
        chapters = emptyList(),
        relatedVideos = emptyList()
    )

    @Test
    fun parseResolutionTier_normalizesVerticalShortsAndLandscape() {
        // Horizontal 16:9
        assertEquals(720, StreamResolver.parseResolutionTier("720p", 1280, 720))
        assertEquals(1080, StreamResolver.parseResolutionTier("1080p60", 1920, 1080))
        // Ultrawide 21:9
        assertEquals(1080, StreamResolver.parseResolutionTier("1080p", 1920, 800))
        // Vertical YouTube Shorts (regression: height=1280 must NOT be treated as >1080p!)
        assertEquals(720, StreamResolver.parseResolutionTier("720p", 720, 1280))
        assertEquals(720, StreamResolver.parseResolutionTier("1280p", 720, 1280))
        assertEquals(360, StreamResolver.parseResolutionTier("640p", 360, 640))
        // Missing dimensions fall back cleanly
        assertEquals(480, StreamResolver.parseResolutionTier("480p", 0, 0))
        assertEquals(360, StreamResolver.parseResolutionTier(null, 0, 0))
    }

    @Test
    fun selectForQuality_360pUsesMuxedFastPath() {
        val data = sampleData(
            muxed = listOf(
                StreamResolver.CandidateVideo("https://mux360", 360, 30, 500, "avc1.42001E", isVideoOnly = false)
            ),
            adaptive = listOf(
                StreamResolver.CandidateVideo("https://ad720", 720, 30, 2000, "avc1.4d401f", isVideoOnly = true)
            ),
            audios = listOf(
                StreamResolver.CandidateAudio("https://audM4a", 128, "mp4a.40.2", isOriginal = true, isM4a = true)
            )
        )

        val res = StreamResolver.selectForQuality(data, SettingsManager.StreamQuality.Q360P)
        assertEquals("https://mux360", res.primaryUrl)
        assertNull(res.secondaryAudioUrl)
        assertFalse(res.isAudioOnly)
        assertEquals("360p", res.resolvedQualityLabel)
    }

    @Test
    fun selectForQuality_720pPrefersH264OverAv1And30fpsOver60fpsAndMergesOriginalM4a() {
        val data = sampleData(
            muxed = listOf(
                StreamResolver.CandidateVideo("https://mux360", 360, 30, 500, "avc1.42001E", isVideoOnly = false)
            ),
            adaptive = listOf(
                StreamResolver.CandidateVideo("https://ad720_av1", 720, 30, 1500, "av01.0.05M.08", isVideoOnly = true),
                StreamResolver.CandidateVideo("https://ad720_vp9", 720, 30, 1800, "vp9", isVideoOnly = true, isMp4 = false),
                StreamResolver.CandidateVideo("https://ad720_h264_60", 720, 60, 2600, "avc1.640020", isVideoOnly = true),
                StreamResolver.CandidateVideo("https://ad720_h264_30", 720, 30, 2000, "avc1.4d401f", isVideoOnly = true),
                StreamResolver.CandidateVideo("https://ad1080_h264", 1080, 30, 4000, "avc1.640028", isVideoOnly = true)
            ),
            audios = listOf(
                StreamResolver.CandidateAudio("https://audDub", 128, "mp4a.40.2", isOriginal = false, isM4a = true),
                StreamResolver.CandidateAudio("https://audOpus", 160, "opus", isOriginal = true, isM4a = false),
                StreamResolver.CandidateAudio("https://audM4a", 128, "mp4a.40.2", isOriginal = true, isM4a = true)
            )
        )

        val res = StreamResolver.selectForQuality(data, SettingsManager.StreamQuality.Q720P)
        assertEquals("https://ad720_h264_30", res.primaryUrl)
        assertEquals("https://audM4a", res.secondaryAudioUrl)
        assertEquals("https://mux360", res.downloadUrl)
        assertFalse(res.isDownloadAudioOnly)
        assertEquals("720p", res.resolvedQualityLabel)
    }

    @Test
    fun selectForQuality_forceMuxedFallbackSkipsAdaptive() {
        val data = sampleData(
            muxed = listOf(
                StreamResolver.CandidateVideo("https://mux360", 360, 30, 500, "avc1.42001E", isVideoOnly = false)
            ),
            adaptive = listOf(
                StreamResolver.CandidateVideo("https://ad1080", 1080, 30, 4000, "avc1.640028", isVideoOnly = true)
            ),
            audios = listOf(
                StreamResolver.CandidateAudio("https://audM4a", 128, "mp4a.40.2", isOriginal = true, isM4a = true)
            )
        )

        val res = StreamResolver.selectForQuality(
            data,
            SettingsManager.StreamQuality.Q1080P,
            forceMuxedFallback = true
        )
        assertEquals("https://mux360", res.primaryUrl)
        assertNull(res.secondaryAudioUrl)
        assertEquals("360p", res.resolvedQualityLabel)
    }

    @Test
    fun selectForQuality_audioOnlyAndLiveHlsModes() {
        val vodData = sampleData(
            audios = listOf(
                StreamResolver.CandidateAudio("https://audM4a", 128, "mp4a.40.2", isOriginal = true, isM4a = true)
            )
        )
        val audioRes = StreamResolver.selectForQuality(vodData, SettingsManager.StreamQuality.AUDIO_ONLY)
        assertEquals("https://audM4a", audioRes.primaryUrl)
        assertNull(audioRes.secondaryAudioUrl)
        assertTrue(audioRes.isAudioOnly)
        assertTrue(audioRes.isDownloadAudioOnly)

        val liveData = sampleData(isLive = true, hlsUrl = "https://live.m3u8")
        val liveVideo = StreamResolver.selectForQuality(liveData, SettingsManager.StreamQuality.Q720P)
        assertTrue(liveVideo.isHls)
        assertFalse(liveVideo.isAudioOnly)
        assertEquals("LIVE", liveVideo.resolvedQualityLabel)

        val liveAudio = StreamResolver.selectForQuality(liveData, SettingsManager.StreamQuality.AUDIO_ONLY)
        assertTrue(liveAudio.isHls)
        assertTrue(liveAudio.isAudioOnly)
    }

    @Test
    fun pickBestDownloadMuxed_prefersMp4OverNonMp4() {
        val muxed = listOf(
            StreamResolver.CandidateVideo("https://webm480", 480, 30, 900, "vp9", isVideoOnly = false, isMp4 = false),
            StreamResolver.CandidateVideo("https://mp4_360", 360, 30, 600, "avc1", isVideoOnly = false, isMp4 = true)
        )
        val picked = StreamResolver.pickBestDownloadMuxed(muxed, 720)
        assertEquals("https://mp4_360", picked?.url)
    }

    @Test
    fun pickBestDownloadMuxed_picksSmallestAboveTargetWhenNoneAtOrBelow() {
        val muxed = listOf(
            StreamResolver.CandidateVideo("https://mp4_1080", 1080, 30, 3500, "avc1", isVideoOnly = false, isMp4 = true),
            StreamResolver.CandidateVideo("https://mp4_480", 480, 30, 900, "avc1", isVideoOnly = false, isMp4 = true),
            StreamResolver.CandidateVideo("https://mp4_720", 720, 30, 2000, "avc1", isVideoOnly = false, isMp4 = true)
        )
        val picked = StreamResolver.pickBestDownloadMuxed(muxed, 360)
        assertEquals("https://mp4_480", picked?.url)
    }

    @Test
    fun selectForQuality_360pFastPathPrefersH264Mp430fpsOnTie() {
        val data = sampleData(
            muxed = listOf(
                StreamResolver.CandidateVideo("https://mux360_vp9_60", 360, 60, 900, "vp9", isVideoOnly = false, isMp4 = false),
                StreamResolver.CandidateVideo("https://mux360_h264_30", 360, 30, 500, "avc1.42001E", isVideoOnly = false, isMp4 = true)
            )
        )
        val res = StreamResolver.selectForQuality(data, SettingsManager.StreamQuality.Q360P)
        assertEquals("https://mux360_h264_30", res.primaryUrl)
    }

    @Test
    fun selectUnseenRelated_avoidsQueueLoopsAndFallsBackWhenAllSeen() {
        val related = listOf(
            VideoItem("vidA", "A", "Ch", "1:00", videoUrl = "https://www.youtube.com/watch?v=vidA"),
            VideoItem("vidB", "B", "Ch", "2:00", videoUrl = "https://www.youtube.com/watch?v=vidB")
        )
        val next = StreamResolver.selectUnseenRelated(
            related = related,
            existingUrls = listOf("https://youtu.be/vidA")
        )
        assertEquals("vidB", next?.id)

        val fallback = StreamResolver.selectUnseenRelated(
            related = related,
            existingUrls = listOf("https://youtu.be/vidA", "https://www.youtube.com/watch?v=vidB")
        )
        assertEquals("vidA", fallback?.id)
    }

    @Test(expected = IllegalStateException::class)
    fun selectForQuality_throwsWhenNoStreamsAvailable() {
        val empty = sampleData()
        StreamResolver.selectForQuality(empty, SettingsManager.StreamQuality.Q720P)
    }

    @Test
    fun channelInfoItemMapping_extractsAvatarSubscribersAndType() {
        val channelItem = ChannelInfoItem(0, "https://www.youtube.com/channel/UCabc123", "Tech Daily").apply {
            subscriberCount = 1_250_000L
            thumbnails = listOf(
                Image("https://yt3.ggpht.com/small", 88, 88, Image.ResolutionLevel.LOW),
                Image("https://yt3.ggpht.com/large", 176, 176, Image.ResolutionLevel.MEDIUM)
            )
        }

        val mapped = channelItem.toVideoItemOrNull()
        assertNotNull(mapped)
        assertEquals(ItemType.CHANNEL, mapped!!.type)
        assertEquals("Tech Daily", mapped.title)
        assertEquals("1.3M subs", mapped.channel)
        assertEquals("https://yt3.ggpht.com/large", mapped.thumbnailUrl)
        assertEquals("https://www.youtube.com/channel/UCabc123", mapped.videoUrl)
        assertEquals("https://www.youtube.com/channel/UCabc123", mapped.uploaderUrl)
        assertFalse(mapped.effectiveIsShort())

        val unknownSubChannel = ChannelInfoItem(0, "https://www.youtube.com/@demo", "").apply {
            subscriberCount = -1L
            thumbnails = emptyList()
        }
        val mappedFallback = unknownSubChannel.toVideoItemOrNull()!!
        assertEquals("Channel", mappedFallback.title)
        assertEquals("", mappedFallback.channel)
        assertEquals("", mappedFallback.thumbnailUrl)
    }

    @Test
    fun formatDescriptionText_respectsHtmlVsPlainText() {
        val html = StreamResolver.formatDescriptionText("Hello <b>world</b> &amp; 5 &lt; 10<br>Next", Description.HTML)
        assertEquals("Hello world & 5 < 10\nNext", html)

        val plain = StreamResolver.formatDescriptionText("Use <tag> &amp; 5 < 10\r\n\r\n\r\nDone", Description.PLAIN_TEXT)
        assertEquals("Use <tag> &amp; 5 < 10\n\nDone", plain)

        assertEquals("", StreamResolver.formatDescriptionText(null, Description.HTML))
    }

    @Test
    fun selectForQuality_edgeFallbacksAudioOnlyAdaptiveDownloadAndLiveWithoutHls() {
        // Audio-only fallback when zero video streams are available
        val audioOnlyData = sampleData(
            audios = listOf(
                StreamResolver.CandidateAudio("https://audM4a", 128, "mp4a.40.2", isOriginal = true, isM4a = true)
            )
        )
        val audioFallback = StreamResolver.selectForQuality(audioOnlyData, SettingsManager.StreamQuality.Q720P)
        assertEquals("https://audM4a", audioFallback.primaryUrl)
        assertTrue(audioFallback.isAudioOnly)
        assertTrue(audioFallback.isDownloadAudioOnly)
        assertEquals("https://audM4a", audioFallback.downloadUrl)

        // Adaptive video without any muxed streams: plays adaptive+audio and falls back downloadUrl to audio
        val adaptiveOnlyData = sampleData(
            adaptive = listOf(
                StreamResolver.CandidateVideo("https://ad720", 720, 30, 1800, "avc1", isVideoOnly = true),
                StreamResolver.CandidateVideo("https://ad1080", 1080, 30, 3500, "avc1", isVideoOnly = true)
            ),
            audios = listOf(
                StreamResolver.CandidateAudio("https://audM4a", 128, "mp4a.40.2", isOriginal = true, isM4a = true)
            )
        )
        // Requesting 480p when only 720p & 1080p exist picks smallest above target (720p)
        val res480 = StreamResolver.selectForQuality(adaptiveOnlyData, SettingsManager.StreamQuality.Q480P)
        assertEquals("https://ad720", res480.primaryUrl)
        assertEquals("https://audM4a", res480.secondaryAudioUrl)
        assertEquals("https://audM4a", res480.downloadUrl)
        assertTrue(res480.isDownloadAudioOnly)
        assertEquals("720p", res480.resolvedQualityLabel)

        // Live stream missing HLS URL gracefully falls back to muxed stream instead of crashing
        val liveNoHls = sampleData(
            isLive = true,
            hlsUrl = null,
            muxed = listOf(
                StreamResolver.CandidateVideo("https://liveMux360", 360, 30, 600, "avc1", isVideoOnly = false)
            )
        )
        val liveFallback = StreamResolver.selectForQuality(liveNoHls, SettingsManager.StreamQuality.Q360P)
        assertFalse(liveFallback.isHls)
        assertEquals("https://liveMux360", liveFallback.primaryUrl)

        // Blank channel URL safely maps to null
        val blankChannel = ChannelInfoItem(0, "   ", "Empty")
        assertNull(blankChannel.toVideoItemOrNull())
    }

    @Test
    fun selectForQuality_liveWithoutHlsNeverExposesDownloadUrlAndKeepsLiveLabels() {
        val liveNoHls = sampleData(
            isLive = true,
            hlsUrl = null,
            muxed = listOf(
                StreamResolver.CandidateVideo("https://liveMux360", 360, 30, 600, "avc1", isVideoOnly = false)
            ),
            audios = listOf(
                StreamResolver.CandidateAudio("https://liveAud", 128, "mp4a.40.2", isOriginal = true, isM4a = true)
            )
        )

        val liveVid = StreamResolver.selectForQuality(liveNoHls, SettingsManager.StreamQuality.Q360P)
        assertFalse(liveVid.isHls)
        assertFalse(liveVid.isAudioOnly)
        assertEquals("", liveVid.downloadUrl)
        assertFalse(liveVid.isDownloadAudioOnly)
        assertEquals("LIVE", liveVid.resolvedQualityLabel)

        val liveAud = StreamResolver.selectForQuality(liveNoHls, SettingsManager.StreamQuality.AUDIO_ONLY)
        assertFalse(liveAud.isHls)
        assertTrue(liveAud.isAudioOnly)
        assertEquals("https://liveAud", liveAud.primaryUrl)
        assertEquals("", liveAud.downloadUrl)
        assertFalse(liveAud.isDownloadAudioOnly)
        assertEquals("LIVE \uD83C\uDFA7", liveAud.resolvedQualityLabel)

        val liveForcedMux = StreamResolver.selectForQuality(
            liveNoHls,
            SettingsManager.StreamQuality.Q720P,
            forceMuxedFallback = true
        )
        assertEquals("", liveForcedMux.downloadUrl)
        assertEquals("LIVE", liveForcedMux.resolvedQualityLabel)
    }
}
