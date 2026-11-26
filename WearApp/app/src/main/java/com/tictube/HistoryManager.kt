package com.tictube

import android.content.Context
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

@Immutable
data class HistoryEntry(
    val url: String,
    val title: String,
    val timestamp: Long,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val channel: String = "",
    val thumbnailUrl: String = "",
    val completed: Boolean = false
) {
    val progressFraction: Float
        get() = when {
            completed -> 1f
            durationMs > 0L && positionMs > 0L ->
                (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            else -> 0f
        }
}

/**
 * Watch history and playback resume-position store backed by JSON in SharedPreferences,
 * with automatic migration from legacy `StringSet` (`"ts||url||title||pos"`), plus
 * offline local-file resume position tracking.
 */
class HistoryManager private constructor(context: Context) {

    companion object {
        private const val PREFS = "tictube_history"
        private const val LEGACY_KEY = "watch_history"
        private const val KEY_JSON = "watch_history_json"
        private const val KEY_LOCAL_POS_JSON = "local_resume_positions_json"
        private const val LEGACY_SEP = "||"
        private const val MAX = 120
        private const val MAX_LOCAL_POS = 60

        @Volatile
        private var instance: HistoryManager? = null

        fun getInstance(ctx: Context): HistoryManager =
            instance ?: synchronized(this) {
                instance ?: HistoryManager(ctx.applicationContext).also { instance = it }
            }

        internal fun normalizeKey(url: String): String {
            val vId = FormatUtils.extractVideoId(url)
            return vId.ifEmpty { url.trim() }
        }

        internal fun normalizeLocalKey(fileUrlOrPath: String): String {
            val trimmed = fileUrlOrPath.trim()
            if (trimmed.isBlank()) return ""
            if (trimmed.startsWith("file://", ignoreCase = true)) {
                val decoded = runCatching { URI(trimmed).path }.getOrNull()
                if (!decoded.isNullOrBlank()) return decoded
                return trimmed.substring(7)
            }
            return trimmed
        }

        internal fun sanitizeResumePosition(
            positionMs: Long,
            durationMs: Long,
            previousPositionMs: Long,
            preservePreviousWhenUnspecified: Boolean = (positionMs == 0L && durationMs == 0L)
        ): Pair<Long, Boolean> {
            if (preservePreviousWhenUnspecified) {
                return previousPositionMs to false
            }
            val isCompleted = when {
                durationMs <= 0L || positionMs <= 0L -> false
                durationMs > 15_000L -> positionMs >= durationMs - 4_000L
                else -> positionMs >= (durationMs * 90L) / 100L
            }
            val sanitized = when {
                positionMs < 0L -> previousPositionMs
                isCompleted -> 0L
                else -> positionMs
            }
            return sanitized to isCompleted
        }

        internal fun parseLegacyEntry(raw: String): HistoryEntry? {
            val firstSep = raw.indexOf(LEGACY_SEP)
            if (firstSep <= 0) return null
            val ts = raw.substring(0, firstSep).toLongOrNull() ?: 0L
            val rest = raw.substring(firstSep + LEGACY_SEP.length)
            val secondSep = rest.indexOf(LEGACY_SEP)
            if (secondSep <= 0) return null
            val url = rest.substring(0, secondSep)
            val tail = rest.substring(secondSep + LEGACY_SEP.length)
            val lastSep = tail.lastIndexOf(LEGACY_SEP)
            val (title, pos) = if (lastSep >= 0) {
                val maybePos = tail.substring(lastSep + LEGACY_SEP.length).toLongOrNull()
                if (maybePos != null) tail.substring(0, lastSep) to maybePos else tail to 0L
            } else {
                tail to 0L
            }
            return HistoryEntry(
                url = url,
                title = title,
                timestamp = ts,
                positionMs = pos,
                thumbnailUrl = FormatUtils.optimizeThumbnail("", url)
            )
        }
    }

    private val lock = Any()
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val entriesMap = LinkedHashMap<String, HistoryEntry>()
    private val localPositions = LinkedHashMap<String, Long>()

    private val _historyFlow = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val historyFlow: StateFlow<List<HistoryEntry>> = _historyFlow.asStateFlow()

    init {
        synchronized(lock) {
            loadInitialLocked()
            loadLocalPositionsLocked()
        }
    }

    fun add(
        url: String,
        title: String,
        positionMs: Long = 0L,
        durationMs: Long = 0L,
        channel: String = "",
        thumbnailUrl: String = ""
    ) {
        if (url.isBlank()) return
        synchronized(lock) {
            val key = normalizeKey(url)
            val prev = entriesMap[key]
            val unspecifiedPos = positionMs == 0L && durationMs == 0L
            val effectiveDuration = if (durationMs > 0L) durationMs else (prev?.durationMs ?: 0L)
            val (sanitizedPos, isCompleted) = sanitizeResumePosition(
                positionMs = positionMs,
                durationMs = effectiveDuration,
                previousPositionMs = prev?.positionMs ?: 0L,
                preservePreviousWhenUnspecified = unspecifiedPos
            )
            val effectiveCompleted = isCompleted || (unspecifiedPos && prev?.completed == true)
            val effectiveThumb = thumbnailUrl.ifBlank {
                prev?.thumbnailUrl?.takeIf { it.isNotBlank() }
                    ?: FormatUtils.optimizeThumbnail("", url)
            }

            val entry = HistoryEntry(
                url = url.trim(),
                title = title.ifBlank { prev?.title ?: "Video" },
                timestamp = System.currentTimeMillis(),
                positionMs = sanitizedPos,
                durationMs = effectiveDuration,
                channel = channel.ifBlank { prev?.channel.orEmpty() },
                thumbnailUrl = effectiveThumb,
                completed = effectiveCompleted
            )

            val reordered = LinkedHashMap<String, HistoryEntry>(entriesMap.size + 1)
            reordered[key] = entry
            for ((k, v) in entriesMap) {
                if (k == key) continue
                if (reordered.size >= MAX) break
                reordered[k] = v
            }
            entriesMap.clear()
            entriesMap.putAll(reordered)
            persistLocked()
        }
    }

    fun getSavedPosition(url: String): Long {
        if (url.isBlank()) return 0L
        synchronized(lock) {
            return entriesMap[normalizeKey(url)]?.positionMs ?: 0L
        }
    }

    fun saveLocalPosition(fileUrlOrPath: String, positionMs: Long, durationMs: Long) {
        val key = normalizeLocalKey(fileUrlOrPath)
        if (key.isBlank()) return
        synchronized(lock) {
            val (sanitized, isCompleted) = sanitizeResumePosition(
                positionMs = positionMs,
                durationMs = durationMs,
                previousPositionMs = localPositions[key] ?: 0L
            )
            localPositions.remove(key)
            if (!isCompleted && sanitized > 1_000L) {
                localPositions[key] = sanitized
                while (localPositions.size > MAX_LOCAL_POS) {
                    val oldestKey = localPositions.entries.firstOrNull()?.key ?: break
                    localPositions.remove(oldestKey)
                }
            }
            persistLocalPositionsLocked()
        }
    }

    fun getLocalPosition(fileUrlOrPath: String): Long {
        val key = normalizeLocalKey(fileUrlOrPath)
        if (key.isBlank()) return 0L
        synchronized(lock) {
            return localPositions[key] ?: 0L
        }
    }

    fun removeLocalPosition(fileUrlOrPath: String) {
        val key = normalizeLocalKey(fileUrlOrPath)
        if (key.isBlank()) return
        synchronized(lock) {
            if (localPositions.remove(key) != null) {
                persistLocalPositionsLocked()
            }
        }
    }

    fun getEntry(url: String): HistoryEntry? {
        if (url.isBlank()) return null
        synchronized(lock) {
            return entriesMap[normalizeKey(url)]
        }
    }

    fun getAll(): List<HistoryEntry> = _historyFlow.value

    fun remove(url: String) {
        if (url.isBlank()) return
        synchronized(lock) {
            if (entriesMap.remove(normalizeKey(url)) != null) {
                persistLocked()
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            entriesMap.clear()
            prefs.edit().remove(KEY_JSON).remove(LEGACY_KEY).apply()
            _historyFlow.value = emptyList()
        }
    }

    private fun loadInitialLocked() {
        val rawJson = prefs.getString(KEY_JSON, null)
        if (rawJson != null) {
            try {
                val arr = JSONArray(rawJson)
                val parsed = ArrayList<HistoryEntry>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val url = o.optString("url").trim()
                    if (url.isBlank()) continue
                    parsed.add(
                        HistoryEntry(
                            url = url,
                            title = o.optString("title", "Video"),
                            timestamp = o.optLong("timestamp", 0L),
                            positionMs = o.optLong("positionMs", 0L),
                            durationMs = o.optLong("durationMs", 0L),
                            channel = o.optString("channel", ""),
                            thumbnailUrl = o.optString("thumbnailUrl", "").ifBlank { FormatUtils.optimizeThumbnail("", url) },
                            completed = o.optBoolean("completed", false)
                        )
                    )
                }
                // Sorted newest-first: use putIfAbsent so older duplicates never overwrite newer entries!
                for (e in parsed.sortedByDescending { it.timestamp }) {
                    val key = normalizeKey(e.url)
                    if (!entriesMap.containsKey(key)) {
                        entriesMap[key] = e
                        if (entriesMap.size >= MAX) break
                    }
                }
                _historyFlow.value = entriesMap.values.toList()
                return
            } catch (_: Exception) {
            }
        }

        // Migrate legacy StringSet ("timestamp||url||title||positionMs")
        val legacy = prefs.getStringSet(LEGACY_KEY, null)
        if (!legacy.isNullOrEmpty()) {
            val migrated = legacy.mapNotNull { parseLegacyEntry(it) }
                .sortedByDescending { it.timestamp }
            for (e in migrated) {
                val key = normalizeKey(e.url)
                if (!entriesMap.containsKey(key)) {
                    entriesMap[key] = e
                    if (entriesMap.size >= MAX) break
                }
            }
            persistLocked(removeLegacy = true)
        }
    }

    private fun persistLocked(removeLegacy: Boolean = false) {
        val list = entriesMap.values.toList()
        val arr = JSONArray()
        for (e in list) {
            arr.put(
                JSONObject()
                    .put("url", e.url)
                    .put("title", e.title)
                    .put("timestamp", e.timestamp)
                    .put("positionMs", e.positionMs)
                    .put("durationMs", e.durationMs)
                    .put("channel", e.channel)
                    .put("thumbnailUrl", e.thumbnailUrl)
                    .put("completed", e.completed)
            )
        }
        val editor = prefs.edit().putString(KEY_JSON, arr.toString())
        if (removeLegacy) editor.remove(LEGACY_KEY)
        editor.apply()
        _historyFlow.value = list
    }

    private fun loadLocalPositionsLocked() {
        val raw = prefs.getString(KEY_LOCAL_POS_JSON, null) ?: return
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optLong(k, 0L)
                if (k.isNotBlank() && v > 0L) localPositions[k] = v
            }
        } catch (_: Exception) {
        }
    }

    private fun persistLocalPositionsLocked() {
        val obj = JSONObject()
        for ((k, v) in localPositions) {
            obj.put(k, v)
        }
        prefs.edit().putString(KEY_LOCAL_POS_JSON, obj.toString()).apply()
    }
}
