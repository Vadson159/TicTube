package com.tictube

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistent "Saved / Watch Later" video bookmarks manager for Wear OS.
 */
class FavoritesManager private constructor(context: Context) {

    companion object {
        private const val PREFS = "tictube_favorites"
        private const val KEY_JSON = "saved_videos_json"
        private const val MAX_ITEMS = 200

        @Volatile
        private var instance: FavoritesManager? = null

        fun getInstance(ctx: Context): FavoritesManager =
            instance ?: synchronized(this) {
                instance ?: FavoritesManager(ctx.applicationContext).also { instance = it }
            }

        internal fun normalizeKey(url: String): String {
            val id = FormatUtils.extractVideoId(url)
            return id.ifEmpty { url.trim() }
        }
    }

    private val lock = Any()
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val itemsMap = LinkedHashMap<String, VideoItem>()

    private val _favoritesFlow = MutableStateFlow<List<VideoItem>>(emptyList())
    val favoritesFlow: StateFlow<List<VideoItem>> = _favoritesFlow.asStateFlow()

    init {
        synchronized(lock) {
            loadLocked()
        }
    }

    fun isFavorite(videoUrl: String): Boolean {
        if (videoUrl.isBlank()) return false
        synchronized(lock) {
            return itemsMap.containsKey(normalizeKey(videoUrl))
        }
    }

    fun toggle(video: VideoItem): Boolean {
        if (video.videoUrl.isBlank()) return false
        synchronized(lock) {
            val key = normalizeKey(video.videoUrl)
            return if (itemsMap.containsKey(key)) {
                itemsMap.remove(key)
                persistLocked()
                false
            } else {
                val normalized = video.copy(
                    id = video.id.ifBlank { key },
                    thumbnailUrl = FormatUtils.optimizeThumbnail(video.thumbnailUrl, video.videoUrl)
                )
                // Re-insert at front (most recently saved first)
                val updated = LinkedHashMap<String, VideoItem>(itemsMap.size + 1)
                updated[key] = normalized
                for ((k, v) in itemsMap) {
                    if (updated.size >= MAX_ITEMS) break
                    updated[k] = v
                }
                itemsMap.clear()
                itemsMap.putAll(updated)
                persistLocked()
                true
            }
        }
    }

    fun remove(videoUrl: String) {
        if (videoUrl.isBlank()) return
        synchronized(lock) {
            if (itemsMap.remove(normalizeKey(videoUrl)) != null) {
                persistLocked()
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            itemsMap.clear()
            prefs.edit().remove(KEY_JSON).apply()
            _favoritesFlow.value = emptyList()
        }
    }

    fun getAll(): List<VideoItem> = _favoritesFlow.value

    private fun loadLocked() {
        val raw = prefs.getString(KEY_JSON, null) ?: return
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("videoUrl").trim()
                if (url.isBlank()) continue
                val key = normalizeKey(url)
                itemsMap[key] = VideoItem(
                    id = o.optString("id", key),
                    title = o.optString("title", "Video"),
                    channel = o.optString("channel", ""),
                    durationText = o.optString("durationText", ""),
                    thumbnailUrl = o.optString("thumbnailUrl", "").ifBlank { FormatUtils.optimizeThumbnail("", url) },
                    videoUrl = url,
                    type = ItemType.VIDEO,
                    isLive = o.optBoolean("isLive", false),
                    durationSec = o.optLong("durationSec", 0L),
                    isShort = o.optBoolean("isShort", false),
                    uploaderUrl = o.optString("uploaderUrl", "")
                )
            }
            _favoritesFlow.value = itemsMap.values.toList()
        } catch (_: Exception) {
        }
    }

    private fun persistLocked() {
        val list = itemsMap.values.toList()
        val arr = JSONArray()
        for (v in list) {
            arr.put(
                JSONObject()
                    .put("id", v.id)
                    .put("title", v.title)
                    .put("channel", v.channel)
                    .put("durationText", v.durationText)
                    .put("thumbnailUrl", v.thumbnailUrl)
                    .put("videoUrl", v.videoUrl)
                    .put("isLive", v.isLive)
                    .put("durationSec", v.durationSec)
                    .put("isShort", v.isShort)
                    .put("uploaderUrl", v.uploaderUrl)
            )
        }
        prefs.edit().putString(KEY_JSON, arr.toString()).apply()
        _favoritesFlow.value = list
    }
}
