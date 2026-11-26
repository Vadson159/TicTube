package com.tictube

import java.net.URI
import java.util.Locale

/**
 * Shared lightweight formatting, HTML decoding, and YouTube URL helpers tuned for Wear OS.
 */
object FormatUtils {

    private val HTML_TAG_REGEX = Regex("</?[a-zA-Z][^>]*>")
    private val NUMERIC_ENTITY_REGEX = Regex("&#(x[0-9a-fA-F]+|[0-9]+);")
    private val MULTI_NEWLINE_REGEX = Regex("\n{3,}")
    private val QUERY_V_REGEX = Regex("[?&]v=([^&#/]+)")
    private val STD_THUMB_JPG = listOf(
        "/maxresdefault.jpg", "/sddefault.jpg", "/hqdefault.jpg",
        "/hq720.jpg", "/default.jpg", "/mqdefault.jpg"
    )
    private val STD_THUMB_WEBP = listOf(
        "/maxresdefault.webp", "/sddefault.webp", "/hqdefault.webp",
        "/hq720.webp", "/default.webp", "/mqdefault.webp"
    )

    /** Formats media duration for cards (`< 0` -> "LIVE", `0` -> "" when unknown). */
    fun formatDuration(seconds: Long): String {
        if (seconds < 0L) return "LIVE"
        if (seconds == 0L) return ""
        return formatTimestamp(seconds)
    }

    /** Formats a playback position or chapter timestamp (`0` -> "0:00"). */
    fun formatTimestamp(seconds: Long): String {
        val safe = seconds.coerceAtLeast(0L)
        val h = safe / 3600
        val m = (safe % 3600) / 60
        val s = safe % 60
        return if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.US, "%d:%02d", m, s)
        }
    }

    /** Formats milliseconds as a human timestamp (`0ms` -> "0:00"). */
    fun formatMillis(ms: Long): String = formatTimestamp(ms.coerceAtLeast(0L) / 1000L)

    /** Formats a compact sleep-timer badge (`< 60s` -> "45s", `>= 60s` -> "15m"). */
    fun formatTimerBadge(remainingSeconds: Long): String {
        if (remainingSeconds <= 0L) return ""
        return if (remainingSeconds < 60L) {
            "${remainingSeconds}s"
        } else {
            "${(remainingSeconds + 59L) / 60L}m"
        }
    }

    /**
     * Parses ISO-8601 YouTube API duration strings (e.g. "PT1H4M13S", "P1DT2H", "PT45S", "P0D").
     */
    fun parseIsoDurationSeconds(iso: String): Long {
        val trimmed = iso.trim()
        if (trimmed.isEmpty() || !trimmed.startsWith("P", ignoreCase = true) || trimmed.equals("P0D", ignoreCase = true)) {
            return 0L
        }
        var days = 0L
        var hours = 0L
        var minutes = 0L
        var seconds = 0L
        var current = 0L
        var inTime = false
        for (i in 1 until trimmed.length) {
            val ch = trimmed[i].uppercaseChar()
            when {
                ch == 'T' -> {
                    inTime = true
                    current = 0L
                }
                ch in '0'..'9' -> {
                    current = current * 10L + (ch - '0')
                }
                !inTime && ch == 'D' -> {
                    days = current
                    current = 0L
                }
                inTime && ch == 'H' -> {
                    hours = current
                    current = 0L
                }
                inTime && ch == 'M' -> {
                    minutes = current
                    current = 0L
                }
                inTime && ch == 'S' -> {
                    seconds = current
                    current = 0L
                }
                else -> current = 0L
            }
        }
        return days * 86_400L + hours * 3_600L + minutes * 60L + seconds
    }

    /**
     * Extracts a clean YouTube video ID from watch, shorts, youtu.be, live, or embed URLs.
     * Guards against false matches on unrelated query parameters like `prev=` or `nav=`.
     */
    fun extractVideoId(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isBlank() || trimmed.startsWith("file://") || trimmed.startsWith("/")) return ""

        QUERY_V_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { id ->
            val clean = id.trim()
            if (clean.isNotEmpty()) return clean
        }

        val markers = listOf("/shorts/", "youtu.be/", "/live/", "/embed/", "/v/")
        for (marker in markers) {
            val idx = trimmed.indexOf(marker, ignoreCase = true)
            if (idx >= 0) {
                val id = trimmed.substring(idx + marker.length)
                    .substringBefore("?")
                    .substringBefore("#")
                    .substringBefore("&")
                    .substringBefore("/")
                    .trim()
                if (id.isNotEmpty()) return id
            }
        }
        return ""
    }

    /**
     * Validates that [url] is an HTTP(S) YouTube link pointing to a playable video/short/live stream.
     */
    fun isValidYouTubeVideoUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return false
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return false
        if (scheme != "https" && scheme != "http") return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        val isYtHost = host == "youtu.be" ||
            host == "youtube.com" ||
            host.endsWith(".youtube.com")
        return isYtHost && extractVideoId(trimmed).isNotBlank()
    }

    /**
     * Normalizes YouTube thumbnail URLs to widescreen `mqdefault.jpg` / `mqdefault.webp`
     * (320x180, ~12KB, no 4:3 black bars), ideal for round/square Wear OS displays and
     * low-bandwidth Bluetooth/Wi-Fi links.
     */
    fun optimizeThumbnail(rawUrl: String, videoUrl: String = ""): String {
        val videoId = extractVideoId(videoUrl)
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return if (videoId.isNotEmpty()) "https://i.ytimg.com/vi/$videoId/mqdefault.jpg" else ""
        }
        val normalized = if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
        val baseWithoutQuery = normalized.substringBefore("?").substringBefore("#")
        if (baseWithoutQuery.contains("ytimg.com/vi/", ignoreCase = true)) {
            val matched = STD_THUMB_JPG.firstOrNull { baseWithoutQuery.endsWith(it, ignoreCase = true) }
            if (matched != null) {
                return baseWithoutQuery.dropLast(matched.length) + "/mqdefault.jpg"
            }
            return normalized
        }
        if (baseWithoutQuery.contains("ytimg.com/vi_webp/", ignoreCase = true)) {
            val matched = STD_THUMB_WEBP.firstOrNull { baseWithoutQuery.endsWith(it, ignoreCase = true) }
            if (matched != null) {
                return baseWithoutQuery.dropLast(matched.length) + "/mqdefault.webp"
            }
            return normalized
        }
        return normalized
    }

    fun formatCompactCount(count: Long): String {
        if (count < 0L) return ""
        return when {
            count >= 999_950_000L -> String.format(Locale.US, "%.1fB", count / 1_000_000_000.0).replace(".0B", "B")
            count >= 999_950L -> String.format(Locale.US, "%.1fM", count / 1_000_000.0).replace(".0M", "M")
            count >= 1_000L -> String.format(Locale.US, "%.1fK", count / 1_000.0).replace(".0K", "K")
            else -> count.toString()
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return ""
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        if (gb >= 1.0) {
            return String.format(Locale.US, "%.2f GB", gb)
        }
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) {
            String.format(Locale.US, "%.1f MB", mb)
        } else {
            String.format(Locale.US, "%d KB", (bytes / 1024L).coerceAtLeast(1L))
        }
    }

    fun formatDownloadsStorageSummary(fileCount: Int, usedBytes: Long, freeBytes: Long): String {
        val parts = buildList {
            if (fileCount > 0) {
                add("$fileCount file${if (fileCount == 1) "" else "s"}")
                val used = formatBytes(usedBytes)
                if (used.isNotBlank()) add(used)
            }
            val free = formatBytes(freeBytes)
            if (free.isNotBlank()) add("$free free")
        }
        return parts.joinToString(" \u2022 ")
    }

    /** Normalizes plain-text descriptions without stripping non-HTML `<` / `>` comparisons. */
    fun cleanPlainText(raw: String): String {
        if (raw.isBlank()) return ""
        return raw.replace("\r\n", "\n")
            .replace(MULTI_NEWLINE_REGEX, "\n\n")
            .trim()
    }

    /**
     * Converts lightweight YouTube HTML snippets (descriptions, comments) into clean plain text,
     * decoding common named entities as well as decimal (`&#39;`) and hex (`&#x27;`) entities.
     */
    fun stripHtmlAndDecodeEntities(raw: String): String {
        if (raw.isBlank()) return ""
        val withBreaks = raw
            .replace("<br>", "\n", ignoreCase = true)
            .replace("<br/>", "\n", ignoreCase = true)
            .replace("<br />", "\n", ignoreCase = true)
            .replace("</p>", "\n\n", ignoreCase = true)
            .replace("</div>", "\n", ignoreCase = true)
            .replace(HTML_TAG_REGEX, "")

        val decodedNumeric = NUMERIC_ENTITY_REGEX.replace(withBreaks) { match ->
            val token = match.groupValues[1]
            val codePoint = if (token.startsWith("x", ignoreCase = true)) {
                token.substring(1).toIntOrNull(16)
            } else {
                token.toIntOrNull(10)
            }
            if (codePoint != null && Character.isValidCodePoint(codePoint)) {
                String(Character.toChars(codePoint))
            } else {
                match.value
            }
        }

        return decodedNumeric
            .replace("&nbsp;", " ")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&mdash;", "\u2014")
            .replace("&ndash;", "\u2013")
            .replace("&hellip;", "\u2026")
            .replace("&amp;", "&")
            .replace(MULTI_NEWLINE_REGEX, "\n\n")
            .trim()
    }
}
