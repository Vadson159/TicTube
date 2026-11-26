package com.tictube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FormatUtilsTest {

    @Test
    fun formatDuration_handlesLiveZeroAndHours() {
        assertEquals("LIVE", FormatUtils.formatDuration(-1L))
        assertEquals("", FormatUtils.formatDuration(0L))
        assertEquals("0:09", FormatUtils.formatDuration(9L))
        assertEquals("1:05", FormatUtils.formatDuration(65L))
        assertEquals("1:01:01", FormatUtils.formatDuration(3661L))
    }

    @Test
    fun formatTimestampAndMillis_neverBlankAtZero() {
        assertEquals("0:00", FormatUtils.formatTimestamp(0L))
        assertEquals("0:00", FormatUtils.formatTimestamp(-5L))
        assertEquals("0:00", FormatUtils.formatMillis(0L))
        assertEquals("0:00", FormatUtils.formatMillis(999L))
        assertEquals("0:01", FormatUtils.formatMillis(1000L))
        assertEquals("12:34", FormatUtils.formatMillis((12 * 60 + 34) * 1000L))
        assertEquals("2:00:05", FormatUtils.formatMillis((2 * 3600 + 5) * 1000L))
    }

    @Test
    fun formatTimerBadge_formatsSecondsAndMinutes() {
        assertEquals("", FormatUtils.formatTimerBadge(0L))
        assertEquals("", FormatUtils.formatTimerBadge(-10L))
        assertEquals("45s", FormatUtils.formatTimerBadge(45L))
        assertEquals("1m", FormatUtils.formatTimerBadge(60L))
        assertEquals("2m", FormatUtils.formatTimerBadge(61L))
        assertEquals("15m", FormatUtils.formatTimerBadge(900L))
    }

    @Test
    fun parseIsoDurationSeconds_supportsDaysHoursMinutesSeconds() {
        assertEquals(0L, FormatUtils.parseIsoDurationSeconds(""))
        assertEquals(0L, FormatUtils.parseIsoDurationSeconds("P0D"))
        assertEquals(0L, FormatUtils.parseIsoDurationSeconds("NOT_ISO"))
        assertEquals(45L, FormatUtils.parseIsoDurationSeconds("PT45S"))
        assertEquals(3853L, FormatUtils.parseIsoDurationSeconds("PT1H4M13S"))
        assertEquals(86400L + 7200L + 180L + 4L, FormatUtils.parseIsoDurationSeconds("P1DT2H3M4S"))
        assertEquals(172800L, FormatUtils.parseIsoDurationSeconds("P2D"))
    }

    @Test
    fun extractVideoId_handlesAllUrlVariantsAndAvoidsQueryParamFalsePositives() {
        assertEquals("dQw4w9WgXcQ", FormatUtils.extractVideoId("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", FormatUtils.extractVideoId("https://www.youtube.com/watch?list=PL123&v=dQw4w9WgXcQ&t=42s#top"))
        assertEquals("abcDEF12345", FormatUtils.extractVideoId("https://www.youtube.com/shorts/abcDEF12345?feature=share"))
        assertEquals("abcDEF12345", FormatUtils.extractVideoId("https://www.youtube.com/shorts/abcDEF12345/#frag"))
        assertEquals("xyz98765432", FormatUtils.extractVideoId("https://youtu.be/xyz98765432?si=token#t=10"))
        assertEquals("liveId12345", FormatUtils.extractVideoId("https://www.youtube.com/live/liveId12345?feature=share"))
        assertEquals("embId123456", FormatUtils.extractVideoId("https://www.youtube.com/embed/embId123456?autoplay=1"))

        // Regression: unrelated params ending in 'v' must NOT match as video ID
        assertEquals("", FormatUtils.extractVideoId("https://www.youtube.com/?prev=foo&nav=bar"))
        assertEquals("", FormatUtils.extractVideoId("file:///data/user/0/com.tictube/files/video.mp4"))
        assertEquals("", FormatUtils.extractVideoId("/storage/emulated/0/video.mp4"))
        assertEquals("", FormatUtils.extractVideoId("   "))
    }

    @Test
    fun isValidYouTubeVideoUrl_validatesHostSchemeAndVideoId() {
        assertTrue(FormatUtils.isValidYouTubeVideoUrl("https://www.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(FormatUtils.isValidYouTubeVideoUrl("https://m.youtube.com/shorts/abcDEF12345"))
        assertTrue(FormatUtils.isValidYouTubeVideoUrl("https://youtu.be/dQw4w9WgXcQ"))
        assertTrue(FormatUtils.isValidYouTubeVideoUrl("http://youtube.com/live/liveId12345"))

        assertFalse(FormatUtils.isValidYouTubeVideoUrl("https://evil.com/watch?v=dQw4w9WgXcQ"))
        assertFalse(FormatUtils.isValidYouTubeVideoUrl("https://notyoutube.com/watch?v=dQw4w9WgXcQ"))
        assertFalse(FormatUtils.isValidYouTubeVideoUrl("javascript:alert(1)"))
        assertFalse(FormatUtils.isValidYouTubeVideoUrl("file:///tmp/video.mp4"))
        assertFalse(FormatUtils.isValidYouTubeVideoUrl("https://www.youtube.com/"))
        assertFalse(FormatUtils.isValidYouTubeVideoUrl(""))
    }

    @Test
    fun optimizeThumbnail_normalizesYtimgSizesAndGeneratesFallback() {
        assertEquals(
            "https://i.ytimg.com/vi/abc123/mqdefault.jpg",
            FormatUtils.optimizeThumbnail("https://i.ytimg.com/vi/abc123/maxresdefault.jpg?sqp=xyz")
        )
        assertEquals(
            "https://i.ytimg.com/vi/abc123/mqdefault.jpg",
            FormatUtils.optimizeThumbnail("https://i.ytimg.com/vi/abc123/hq720.jpg?rs=1")
        )
        assertEquals(
            "https://i.ytimg.com/vi/abc123/mqdefault.jpg",
            FormatUtils.optimizeThumbnail("", "https://youtu.be/abc123")
        )
        assertEquals("", FormatUtils.optimizeThumbnail("", ""))
    }

    @Test
    fun optimizeThumbnail_normalizesWebpThumbnailsAndStripsQueryParams() {
        assertEquals(
            "https://i.ytimg.com/vi_webp/abc123/mqdefault.webp",
            FormatUtils.optimizeThumbnail("https://i.ytimg.com/vi_webp/abc123/maxresdefault.webp?sqp=abc")
        )
        assertEquals(
            "https://i.ytimg.com/vi_webp/abc123/mqdefault.webp",
            FormatUtils.optimizeThumbnail("https://i.ytimg.com/vi_webp/abc123/hq720.webp?rs=1")
        )
        assertEquals(
            "https://i.ytimg.com/vi_webp/abc123/mqdefault.webp",
            FormatUtils.optimizeThumbnail("https://i.ytimg.com/vi_webp/abc123/sddefault.webp")
        )
        assertEquals(
            "https://i.ytimg.com/vi_webp/abc123/mqdefault.webp",
            FormatUtils.optimizeThumbnail("https://i.ytimg.com/vi_webp/abc123/hqdefault.webp")
        )
        assertEquals(
            "https://i.ytimg.com/vi_webp/abc123/mqdefault.webp",
            FormatUtils.optimizeThumbnail("https://i.ytimg.com/vi_webp/abc123/default.webp")
        )
        assertEquals(
            "https://yt3.ggpht.com/avatar=s176-c",
            FormatUtils.optimizeThumbnail("https://yt3.ggpht.com/avatar=s176-c")
        )
    }

    @Test
    fun optimizeThumbnail_preservesSignedCustomThumbnailsAndNormalizesProtocolRelative() {
        val signedJpg = "https://i.ytimg.com/vi/abc123/hq720_custom_1.jpg?sqp=abc&rs=def"
        assertEquals(signedJpg, FormatUtils.optimizeThumbnail(signedJpg))

        val signedWebp = "https://i.ytimg.com/vi_webp/abc123/hq720_custom_2.webp?sqp=abc&rs=def"
        assertEquals(signedWebp, FormatUtils.optimizeThumbnail(signedWebp))

        assertEquals(
            "https://i.ytimg.com/vi/abc123/mqdefault.jpg",
            FormatUtils.optimizeThumbnail("//i.ytimg.com/vi/abc123/hqdefault.jpg?sqp=1")
        )
    }

    @Test
    fun formatDownloadsStorageSummary_handlesPluralUsedAndFreeCombinations() {
        assertEquals(
            "3 files \u2022 42.0 MB \u2022 1.80 GB free",
            FormatUtils.formatDownloadsStorageSummary(
                fileCount = 3,
                usedBytes = 42L * 1024L * 1024L,
                freeBytes = (1.8 * 1024 * 1024 * 1024).toLong()
            )
        )
        assertEquals(
            "1 file \u2022 1 KB \u2022 500.0 MB free",
            FormatUtils.formatDownloadsStorageSummary(
                fileCount = 1,
                usedBytes = 512L,
                freeBytes = 500L * 1024L * 1024L
            )
        )
        assertEquals(
            "2 files \u2022 10.0 MB",
            FormatUtils.formatDownloadsStorageSummary(
                fileCount = 2,
                usedBytes = 10L * 1024L * 1024L,
                freeBytes = 0L
            )
        )
        assertEquals(
            "2.00 GB free",
            FormatUtils.formatDownloadsStorageSummary(
                fileCount = 0,
                usedBytes = 0L,
                freeBytes = 2L * 1024L * 1024L * 1024L
            )
        )
        assertEquals("", FormatUtils.formatDownloadsStorageSummary(0, 0L, 0L))
    }

    @Test
    fun formatCompactCount_handlesBoundariesCleanly() {
        assertEquals("", FormatUtils.formatCompactCount(-1L))
        assertEquals("0", FormatUtils.formatCompactCount(0L))
        assertEquals("999", FormatUtils.formatCompactCount(999L))
        assertEquals("1K", FormatUtils.formatCompactCount(1_000L))
        assertEquals("1.5K", FormatUtils.formatCompactCount(1_500L))
        assertEquals("1M", FormatUtils.formatCompactCount(999_950L))
        assertEquals("2.4M", FormatUtils.formatCompactCount(2_400_000L))
        assertEquals("1B", FormatUtils.formatCompactCount(1_000_000_000L))
    }

    @Test
    fun formatBytes_supportsKbMbAndGb() {
        assertEquals("", FormatUtils.formatBytes(0L))
        assertEquals("1 KB", FormatUtils.formatBytes(512L))
        assertEquals("10.0 MB", FormatUtils.formatBytes(10L * 1024L * 1024L))
        assertEquals("1.50 GB", FormatUtils.formatBytes((1.5 * 1024 * 1024 * 1024).toLong()))
    }

    @Test
    fun stripHtmlAndDecodeEntities_handlesTagsNamedDecimalHexAndDoubleEscapes() {
        val raw = "Line 1<br>Line 2<br />Line 3</p><a href=\"https://x.com\">Watch &amp; enjoy</a>" +
            " &quot;it&#39;s&quot; &#x27;great&#x27; &#128293;&nbsp;&amp;lt;tag&amp;gt;\n\n\n\nEnd"
        val cleaned = FormatUtils.stripHtmlAndDecodeEntities(raw)
        assertTrue(cleaned.contains("Line 1\nLine 2\nLine 3"))
        assertTrue(cleaned.contains("Watch & enjoy"))
        assertTrue(cleaned.contains("\"it's\" 'great' \uD83D\uDD25 &lt;tag&gt;"))
        assertFalse(cleaned.contains("<br"))
        assertFalse(cleaned.contains("<a "))
        assertFalse(cleaned.contains("\n\n\n"))
    }

    @Test
    fun stripHtmlAndCleanPlainText_preserveMathComparisonsAndPlainBrackets() {
        val withMath = "Price: 5 < 10 and 15 > 3 with <b>bold</b> text"
        val stripped = FormatUtils.stripHtmlAndDecodeEntities(withMath)
        assertEquals("Price: 5 < 10 and 15 > 3 with bold text", stripped)

        val plain = "Use <tag> and 2 < 4\r\n\r\n\r\n\r\nDone  "
        assertEquals("Use <tag> and 2 < 4\n\nDone", FormatUtils.cleanPlainText(plain))
    }
}
