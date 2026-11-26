package com.tictube

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** A subscribed YouTube channel. */
@Immutable
data class Subscription(
    val url: String,
    val name: String,
    val avatarUrl: String = ""
)

/**
 * Thread-safe channel subscription store backed by JSON in [SharedPreferences],
 * with automatic migration from the legacy `StringSet` format and local `avatarUrl` persistence.
 */
class SubscriptionManager private constructor(context: Context) {

    companion object {
        private const val PREFS_NAME = "tictube_subscriptions"
        private const val LEGACY_KEY_CHANNELS = "subscribed_channels"
        private const val KEY_CHANNELS_JSON = "subscribed_channels_json"
        private const val LEGACY_SEPARATOR = "||"

        @Volatile
        private var instance: SubscriptionManager? = null

        fun getInstance(context: Context): SubscriptionManager {
            return instance ?: synchronized(this) {
                instance ?: SubscriptionManager(context.applicationContext).also { instance = it }
            }
        }

        private val CHANNEL_TAB_SUFFIXES = listOf("/videos", "/featured", "/shorts", "/streams", "/playlists")

        fun normalizeUrl(url: String): String {
            var norm = url.trim()
                .lowercase(Locale.ROOT)
                .replace("http://", "https://")
                .replace("://m.youtube.com/", "://www.youtube.com/")
                .replace("://youtube.com/", "://www.youtube.com/")
                .substringBefore("?")
                .substringBefore("#")
                .trimEnd('/')
            for (suffix in CHANNEL_TAB_SUFFIXES) {
                if (norm.endsWith(suffix)) {
                    norm = norm.removeSuffix(suffix)
                    break
                }
            }
            return norm
        }
    }

    private val lock = Any()
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val mapByNormUrl = LinkedHashMap<String, Subscription>()
    private val _subscriptionsFlow = MutableStateFlow<List<Subscription>>(emptyList())
    val subscriptionsFlow: StateFlow<List<Subscription>> = _subscriptionsFlow.asStateFlow()

    init {
        synchronized(lock) {
            loadInitialLocked()
        }
    }

    fun subscribe(url: String, name: String, avatarUrl: String = "") {
        if (url.isBlank()) return
        synchronized(lock) {
            val key = normalizeUrl(url)
            val existing = mapByNormUrl[key]
            val mergedName = name.ifBlank { existing?.name ?: "Channel" }
            val mergedAvatar = avatarUrl.ifBlank { existing?.avatarUrl.orEmpty() }
            mapByNormUrl[key] = Subscription(url.trim(), mergedName, mergedAvatar)
            persistLocked()
        }
    }

    fun unsubscribe(url: String) {
        if (url.isBlank()) return
        synchronized(lock) {
            if (mapByNormUrl.remove(normalizeUrl(url)) != null) {
                persistLocked()
            }
        }
    }

    fun toggle(url: String, name: String, avatarUrl: String = ""): Boolean {
        if (url.isBlank()) return false
        synchronized(lock) {
            val key = normalizeUrl(url)
            return if (mapByNormUrl.containsKey(key)) {
                mapByNormUrl.remove(key)
                persistLocked()
                false
            } else {
                mapByNormUrl[key] = Subscription(url.trim(), name.ifBlank { "Channel" }, avatarUrl)
                persistLocked()
                true
            }
        }
    }

    /**
     * Merges remote API subscriptions with local subscriptions in a single atomic batch write,
     * preserving remote avatars/titles while keeping any locally subscribed channels.
     */
    fun mergeAndSaveRemote(remote: List<Subscription>): List<Subscription> {
        synchronized(lock) {
            if (remote.isNotEmpty()) {
                for (sub in remote) {
                    if (sub.url.isBlank()) continue
                    val key = normalizeUrl(sub.url)
                    val existing = mapByNormUrl[key]
                    mapByNormUrl[key] = Subscription(
                        url = sub.url.trim(),
                        name = sub.name.ifBlank { existing?.name ?: "Channel" },
                        avatarUrl = sub.avatarUrl.ifBlank { existing?.avatarUrl.orEmpty() }
                    )
                }
                persistLocked()
            }
            return _subscriptionsFlow.value
        }
    }

    fun isSubscribed(url: String): Boolean {
        if (url.isBlank()) return false
        synchronized(lock) {
            return mapByNormUrl.containsKey(normalizeUrl(url))
        }
    }

    fun getAll(): List<Subscription> = _subscriptionsFlow.value

    fun count(): Int = _subscriptionsFlow.value.size

    private fun loadInitialLocked() {
        val rawJson = prefs.getString(KEY_CHANNELS_JSON, null)
        if (rawJson != null) {
            try {
                val arr = JSONArray(rawJson)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val url = obj.optString("url").trim()
                    if (url.isBlank()) continue
                    val name = obj.optString("name", "Channel")
                    val avatar = obj.optString("avatarUrl", "")
                    mapByNormUrl[normalizeUrl(url)] = Subscription(url, name, avatar)
                }
            } catch (_: Exception) {
            }
        } else {
            // Migrate legacy StringSet ("url||name")
            val legacy = prefs.getStringSet(LEGACY_KEY_CHANNELS, null)
            if (!legacy.isNullOrEmpty()) {
                for (entry in legacy) {
                    val parts = entry.split(LEGACY_SEPARATOR, limit = 2)
                    if (parts.size == 2 && parts[0].isNotBlank()) {
                        val url = parts[0].trim()
                        mapByNormUrl[normalizeUrl(url)] = Subscription(url, parts[1])
                    }
                }
                persistLocked(removeLegacy = true)
                return
            }
        }
        publishLocked()
    }

    private fun persistLocked(removeLegacy: Boolean = false) {
        val sorted = mapByNormUrl.values.sortedBy { it.name.lowercase(Locale.ROOT) }
        val arr = JSONArray()
        for (s in sorted) {
            arr.put(
                JSONObject()
                    .put("url", s.url)
                    .put("name", s.name)
                    .put("avatarUrl", s.avatarUrl)
            )
        }
        val editor = prefs.edit().putString(KEY_CHANNELS_JSON, arr.toString())
        if (removeLegacy) editor.remove(LEGACY_KEY_CHANNELS)
        editor.apply()
        _subscriptionsFlow.value = sorted
    }

    private fun publishLocked() {
        _subscriptionsFlow.value = mapByNormUrl.values.sortedBy { it.name.lowercase(Locale.ROOT) }
    }
}
