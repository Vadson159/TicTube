package com.tictube

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.GZIPInputStream

class YouTubeApi private constructor(context: Context) {

    companion object {
        private const val TAG = "YouTubeApi"
        private const val SUBS_CACHE_TTL_MS = 10L * 60L * 1000L // 10 minutes

        @Volatile
        private var instance: YouTubeApi? = null

        fun getInstance(ctx: Context): YouTubeApi =
            instance ?: synchronized(this) {
                instance ?: YouTubeApi(ctx.applicationContext).also { instance = it }
            }
    }

    private val authManager = AuthManager.getInstance(context.applicationContext)

    @Volatile
    var lastError: String? = null
        private set

    @Volatile
    private var cachedSubs: List<Subscription> = emptyList()

    @Volatile
    private var cachedSubsAtMs: Long = 0L

    private data class ApiResponse(
        val code: Int,
        val json: JSONObject? = null,
        val errorMessage: String = ""
    )

    fun invalidateCache() {
        cachedSubs = emptyList()
        cachedSubsAtMs = 0L
    }

    suspend fun getSubscriptions(forceRefresh: Boolean = false): List<Subscription> = withContext(Dispatchers.IO) {
        lastError = null
        val now = System.currentTimeMillis()
        if (!forceRefresh && cachedSubs.isNotEmpty() && now - cachedSubsAtMs < SUBS_CACHE_TTL_MS) {
            return@withContext cachedSubs
        }

        val channels = mutableListOf<Subscription>()
        var nextPageToken: String? = null

        do {
            val pageParam = if (nextPageToken != null) {
                "&pageToken=${URLEncoder.encode(nextPageToken, "UTF-8")}"
            } else {
                ""
            }
            val url =
                "https://youtube.googleapis.com/youtube/v3/subscriptions?part=snippet&mine=true&maxResults=50$pageParam"

            val res = authorizedGetJson(url)
            if (res.code != HttpURLConnection.HTTP_OK || res.json == null) {
                if (channels.isEmpty()) {
                    lastError = res.errorMessage.ifBlank { "YouTube API error ${res.code}" }
                }
                break
            }

            val items = res.json.optJSONArray("items") ?: break
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                val snippet = item.optJSONObject("snippet") ?: continue
                val channelId = snippet.optJSONObject("resourceId")?.optString("channelId").orEmpty()
                if (channelId.isBlank()) continue
                val title = snippet.optString("title", "Channel")
                val thumbnails = snippet.optJSONObject("thumbnails")
                val avatarUrl = thumbnails?.optJSONObject("medium")?.optString("url")
                    ?.takeIf { it.isNotBlank() }
                    ?: thumbnails?.optJSONObject("default")?.optString("url").orEmpty()
                channels.add(Subscription("https://www.youtube.com/channel/$channelId", title, avatarUrl))
            }
            nextPageToken = res.json.optString("nextPageToken", "").takeIf { it.isNotBlank() }
        } while (nextPageToken != null && channels.size < 500)

        if (channels.isNotEmpty()) {
            cachedSubs = channels
            cachedSubsAtMs = System.currentTimeMillis()
        }
        channels
    }

    /**
     * Converts channel IDs to their "Uploads" playlist IDs.
     * Optimization: standard `UC...` channel IDs deterministically map to `UU...` without any HTTP call!
     */
    suspend fun getUploadPlaylists(channelIds: List<String>): List<String> = withContext(Dispatchers.IO) {
        if (channelIds.isEmpty()) return@withContext emptyList()
        val playlists = mutableListOf<String>()
        val fallbackLookup = mutableListOf<String>()

        for (rawId in channelIds) {
            val id = rawId.trim()
            if (id.startsWith("UC") && id.length >= 20) {
                playlists.add("UU" + id.substring(2))
            } else if (id.isNotBlank()) {
                fallbackLookup.add(id)
            }
        }

        if (fallbackLookup.isNotEmpty()) {
            for (chunk in fallbackLookup.chunked(50)) {
                val ids = chunk.joinToString(",") { URLEncoder.encode(it, "UTF-8") }
                val res = authorizedGetJson(
                    "https://youtube.googleapis.com/youtube/v3/channels?part=contentDetails&id=$ids"
                )
                val items = res.json?.optJSONArray("items") ?: continue
                for (i in 0 until items.length()) {
                    val uploadsId = items.optJSONObject(i)
                        ?.optJSONObject("contentDetails")
                        ?.optJSONObject("relatedPlaylists")
                        ?.optString("uploads")
                        .orEmpty()
                    if (uploadsId.isNotBlank()) playlists.add(uploadsId)
                }
            }
        }
        playlists
    }

    /**
     * Fetches latest videos across multiple channels concurrently, sorts newest-first
     * by ISO-8601 `publishedAt`, and enriches them with exact durations & live status
     * in a single batched `videos` API call.
     */
    suspend fun getLatestVideosForChannels(channelIds: List<String>, maxPerChannel: Int = 4): List<VideoItem> =
        withContext(Dispatchers.IO) {
            val playlists = getUploadPlaylists(channelIds)
            if (playlists.isEmpty()) return@withContext emptyList()

            val datedVideos = supervisorScope {
                playlists.map { pl ->
                    async {
                        try {
                            fetchPlaylistVideosDated(pl, maxPerChannel)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                }.awaitAll().flatten()
            }

            val seenIds = HashSet<String>()
            val sortedVideos = datedVideos
                .sortedByDescending { it.first }
                .map { it.second }
                .filter { seenIds.add(it.id) }

            enrichVideoDurations(sortedVideos)
        }

    suspend fun getLatestVideos(playlistId: String, maxResults: Int = 5): List<VideoItem> =
        withContext(Dispatchers.IO) {
            val raw = fetchPlaylistVideosDated(playlistId, maxResults).map { it.second }
            enrichVideoDurations(raw)
        }

    private suspend fun fetchPlaylistVideosDated(playlistId: String, maxResults: Int): List<Pair<String, VideoItem>> {
        val encodedPl = URLEncoder.encode(playlistId, "UTF-8")
        val res = authorizedGetJson(
            "https://youtube.googleapis.com/youtube/v3/playlistItems?part=snippet&playlistId=$encodedPl&maxResults=$maxResults"
        )
        val items = res.json?.optJSONArray("items") ?: return emptyList()
        val videos = ArrayList<Pair<String, VideoItem>>(items.length())
        for (i in 0 until items.length()) {
            val snippet = items.optJSONObject(i)?.optJSONObject("snippet") ?: continue
            val videoId = snippet.optJSONObject("resourceId")?.optString("videoId").orEmpty()
            if (videoId.isBlank()) continue
            val title = snippet.optString("title", "")
            if (title.equals("Private video", true) || title.equals("Deleted video", true)) continue
            val publishedAt = snippet.optString("publishedAt", "")
            val uploader = snippet.optString("channelTitle", "")
            val channelId = snippet.optString("videoOwnerChannelId", "")
                .ifBlank { snippet.optString("channelId", "") }
            val thumbnails = snippet.optJSONObject("thumbnails")
            val rawThumb = thumbnails?.optJSONObject("medium")?.optString("url")
                ?: thumbnails?.optJSONObject("high")?.optString("url")
                ?: thumbnails?.optJSONObject("default")?.optString("url")
                ?: ""
            val watchUrl = "https://www.youtube.com/watch?v=$videoId"
            videos.add(
                publishedAt to VideoItem(
                    id = videoId,
                    videoUrl = watchUrl,
                    title = title,
                    channel = uploader,
                    thumbnailUrl = FormatUtils.optimizeThumbnail(rawThumb, watchUrl),
                    durationText = "",
                    isLive = false,
                    type = ItemType.VIDEO,
                    uploaderUrl = if (channelId.isNotBlank()) "https://www.youtube.com/channel/$channelId" else ""
                )
            )
        }
        return videos
    }

    private suspend fun enrichVideoDurations(videos: List<VideoItem>): List<VideoItem> {
        if (videos.isEmpty()) return emptyList()
        val detailMap = HashMap<String, Pair<Long, Boolean>>(videos.size)

        for (chunk in videos.map { it.id }.distinct().chunked(50)) {
            val ids = chunk.joinToString(",") { URLEncoder.encode(it, "UTF-8") }
            val res = authorizedGetJson(
                "https://youtube.googleapis.com/youtube/v3/videos?part=contentDetails,snippet&id=$ids"
            )
            val items = res.json?.optJSONArray("items") ?: continue
            for (i in 0 until items.length()) {
                val obj = items.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                val isoDur = obj.optJSONObject("contentDetails")?.optString("duration").orEmpty()
                val liveState = obj.optJSONObject("snippet")?.optString("liveBroadcastContent").orEmpty()
                val isLive = liveState.equals("live", ignoreCase = true)
                val sec = if (isLive) -1L else FormatUtils.parseIsoDurationSeconds(isoDur)
                detailMap[id] = sec to isLive
            }
        }

        return videos.map { v ->
            val (sec, live) = detailMap[v.id] ?: return@map v
            v.copy(
                durationSec = sec.coerceAtLeast(0L),
                durationText = if (live) "LIVE" else FormatUtils.formatDuration(sec),
                isLive = live,
                isShort = !live && sec in 1..62
            )
        }
    }

    private suspend fun authorizedGetJson(urlStr: String): ApiResponse {
        var token = authManager.getAccessToken() ?: return ApiResponse(
            code = -1,
            errorMessage = authManager.lastError ?: "Not signed in"
        )

        repeat(2) { attempt ->
            val res = executeGet(urlStr, token)
            if (res.code == HttpURLConnection.HTTP_OK) return res

            val canRefresh = res.code == HttpURLConnection.HTTP_UNAUTHORIZED ||
                res.code == HttpURLConnection.HTTP_FORBIDDEN
            if (attempt == 0 && canRefresh) {
                authManager.invalidateToken(token)
                val refreshed = authManager.getAccessToken(forceRefresh = true)
                if (refreshed != null) {
                    token = refreshed
                    return@repeat
                }
            }
            return res
        }
        return ApiResponse(code = -1, errorMessage = "Could not refresh YouTube access")
    }

    private fun executeGet(urlStr: String, token: String): ApiResponse {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Accept-Encoding", "gzip")
            setRequestProperty("Authorization", "Bearer $token")
        }
        return try {
            val code = conn.responseCode
            val encoding = conn.contentEncoding.orEmpty()
            if (code == HttpURLConnection.HTTP_OK) {
                val body = readStream(conn.inputStream, encoding)
                ApiResponse(code = code, json = JSONObject(body))
            } else {
                val errBody = runCatching { readStream(conn.errorStream, encoding) }.getOrDefault("")
                val msg = "YouTube API $code ${conn.responseMessage.orEmpty()}".trim()
                Log.w(TAG, "$msg $errBody")
                ApiResponse(code = code, errorMessage = msg)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "YouTube API request error", e)
            ApiResponse(code = -1, errorMessage = e.localizedMessage ?: "Network error")
        } finally {
            conn.disconnect()
        }
    }

    private fun readStream(stream: InputStream?, encoding: String): String {
        if (stream == null) return ""
        return stream.use { raw ->
            val decoded = if (encoding.contains("gzip", ignoreCase = true)) GZIPInputStream(raw) else raw
            decoded.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
    }
}
