package com.tictube

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray

class SettingsManager private constructor(context: Context) {

    enum class StreamQuality(val label: String, val shortLabel: String, val targetHeight: Int) {
        AUDIO_ONLY("Audio Only \uD83C\uDFA7", "\uD83C\uDFA7 Audio", 0),
        Q360P("360p", "360p", 360),
        Q480P("480p", "480p", 480),
        Q720P("720p HD", "720p", 720),
        Q1080P("1080p FHD", "1080p", 1080)
    }

    companion object {
        private const val PREFS = "tictube_settings"
        private const val KEY_Q = "stream_quality"
        private const val KEY_ACCOUNT = "account_name"
        private const val KEY_RECENT_SEARCHES = "recent_searches_json"
        private const val KEY_AUTOPLAY_NEXT = "autoplay_next"
        private const val KEY_REPEAT_ONE = "repeat_one"
        private const val KEY_DEFAULT_SPEED = "default_speed"
        private const val MAX_RECENT_SEARCHES = 12

        @Volatile
        private var instance: SettingsManager? = null

        fun getInstance(ctx: Context): SettingsManager =
            instance ?: synchronized(this) {
                instance ?: SettingsManager(ctx.applicationContext).also { instance = it }
            }
    }

    private val lock = Any()
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _qualityFlow = MutableStateFlow(readQualityFromPrefs())
    val qualityFlow: StateFlow<StreamQuality> = _qualityFlow.asStateFlow()

    private val _accountFlow = MutableStateFlow(prefs.getString(KEY_ACCOUNT, "").orEmpty())
    val accountFlow: StateFlow<String> = _accountFlow.asStateFlow()

    private val _recentSearchesFlow = MutableStateFlow(readRecentSearchesFromPrefs())
    val recentSearchesFlow: StateFlow<List<String>> = _recentSearchesFlow.asStateFlow()

    private val _autoplayNextFlow = MutableStateFlow(prefs.getBoolean(KEY_AUTOPLAY_NEXT, true))
    val autoplayNextFlow: StateFlow<Boolean> = _autoplayNextFlow.asStateFlow()

    private val _repeatOneFlow = MutableStateFlow(prefs.getBoolean(KEY_REPEAT_ONE, false))
    val repeatOneFlow: StateFlow<Boolean> = _repeatOneFlow.asStateFlow()

    private val _defaultSpeedFlow = MutableStateFlow(
        prefs.getFloat(KEY_DEFAULT_SPEED, 1.0f).coerceIn(0.5f, 2.5f)
    )
    val defaultSpeedFlow: StateFlow<Float> = _defaultSpeedFlow.asStateFlow()

    var accountName: String
        get() = _accountFlow.value
        set(value) {
            val trimmed = value.trim()
            prefs.edit().putString(KEY_ACCOUNT, trimmed).apply()
            _accountFlow.value = trimmed
        }

    fun clearAuth() {
        prefs.edit().remove(KEY_ACCOUNT).apply()
        _accountFlow.value = ""
    }

    fun getQuality(): StreamQuality = _qualityFlow.value

    fun setQuality(q: StreamQuality) {
        prefs.edit().putString(KEY_Q, q.name).apply()
        _qualityFlow.value = q
    }

    fun cycleQuality(): StreamQuality {
        val values = StreamQuality.entries
        val next = values[(values.indexOf(getQuality()) + 1) % values.size]
        setQuality(next)
        return next
    }

    fun isAutoplayNextEnabled(): Boolean = _autoplayNextFlow.value

    fun setAutoplayNext(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTOPLAY_NEXT, enabled).apply()
        _autoplayNextFlow.value = enabled
    }

    fun toggleAutoplayNext(): Boolean {
        val next = !_autoplayNextFlow.value
        setAutoplayNext(next)
        return next
    }

    fun isRepeatOneEnabled(): Boolean = _repeatOneFlow.value

    fun setRepeatOne(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_REPEAT_ONE, enabled).apply()
        _repeatOneFlow.value = enabled
    }

    fun toggleRepeatOne(): Boolean {
        val next = !_repeatOneFlow.value
        setRepeatOne(next)
        return next
    }

    fun getDefaultSpeed(): Float = _defaultSpeedFlow.value

    fun setDefaultSpeed(speed: Float) {
        val safe = speed.coerceIn(0.5f, 2.5f)
        prefs.edit().putFloat(KEY_DEFAULT_SPEED, safe).apply()
        _defaultSpeedFlow.value = safe
    }

    fun addRecentSearch(query: String) {
        val clean = query.trim()
        if (clean.isBlank()) return
        synchronized(lock) {
            val updated = buildList {
                add(clean)
                for (existing in _recentSearchesFlow.value) {
                    if (!existing.equals(clean, ignoreCase = true) && size < MAX_RECENT_SEARCHES) {
                        add(existing)
                    }
                }
            }
            saveRecentSearchesLocked(updated)
        }
    }

    fun removeRecentSearch(query: String) {
        synchronized(lock) {
            val updated = _recentSearchesFlow.value.filterNot { it.equals(query, ignoreCase = true) }
            saveRecentSearchesLocked(updated)
        }
    }

    fun clearRecentSearches() {
        synchronized(lock) {
            prefs.edit().remove(KEY_RECENT_SEARCHES).apply()
            _recentSearchesFlow.value = emptyList()
        }
    }

    private fun readQualityFromPrefs(): StreamQuality = try {
        StreamQuality.valueOf(prefs.getString(KEY_Q, StreamQuality.Q360P.name) ?: StreamQuality.Q360P.name)
    } catch (_: Exception) {
        StreamQuality.Q360P
    }

    private fun readRecentSearchesFromPrefs(): List<String> {
        val raw = prefs.getString(KEY_RECENT_SEARCHES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i).trim()
                    if (item.isNotBlank()) add(item)
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveRecentSearchesLocked(list: List<String>) {
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs.edit().putString(KEY_RECENT_SEARCHES, arr.toString()).apply()
        _recentSearchesFlow.value = list
    }
}
