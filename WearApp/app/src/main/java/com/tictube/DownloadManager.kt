package com.tictube

import android.content.Context
import android.os.storage.StorageManager
import android.util.Log
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

@Immutable
data class DownloadEntry(
    val fileName: String,
    val title: String,
    val filePath: String,
    val sourceUrl: String = "",
    val channel: String = "",
    val thumbnailUrl: String = "",
    val sizeBytes: Long = 0L,
    val isAudioOnly: Boolean = false,
    val createdAt: Long = 0L
)

@Immutable
data class ActiveDownload(
    val fileName: String,
    val title: String,
    val sourceUrl: String,
    val progressPct: Int // 0..99, or -1 if indeterminate
)

/**
 * Offline media downloader with app-scoped background jobs (survives Activity exit),
 * live progress tracking, cancellation, atomic `.part` staging, orphan cleanup,
 * and JSON metadata storage (with legacy `StringSet` migration).
 */
class DownloadManager private constructor(context: Context) {

    companion object {
        private const val TAG = "DownloadManager"
        private const val PREFS = "tictube_downloads"
        private const val LEGACY_KEY = "downloaded_files"
        private const val KEY_JSON = "downloaded_files_json"
        private const val LEGACY_SEP = "||"
        private const val MIN_FREE_STORAGE_MARGIN_BYTES = 32L * 1024L * 1024L
        private val SAFE_FILENAME_REGEX = Regex("[^a-zA-Z0-9._-]")
        private val MULTI_UNDERSCORE_REGEX = Regex("_+")

        @Volatile
        private var instance: DownloadManager? = null

        fun getInstance(ctx: Context): DownloadManager =
            instance ?: synchronized(this) {
                instance ?: DownloadManager(ctx.applicationContext).also { instance = it }
            }

        internal fun isAudioStreamUrl(streamUrl: String): Boolean =
            streamUrl.contains("mime=audio", ignoreCase = true) ||
                streamUrl.contains("mime%3Daudio", ignoreCase = true)

        internal fun fileNameFor(identity: String, title: String, isAudioOnly: Boolean = false): String {
            val safe = title.replace(SAFE_FILENAME_REGEX, "_")
                .replace(MULTI_UNDERSCORE_REGEX, "_")
                .trim('_')
                .ifBlank { "video" }
                .take(36)
            val ext = if (isAudioOnly) ".m4a" else ".mp4"
            val stableId = FormatUtils.extractVideoId(identity).ifEmpty { identity.trim() }
            return "${safe}_${Integer.toHexString(stableId.hashCode())}$ext"
        }

        internal fun normalizeSourceId(sourceUrl: String): String {
            val trimmed = sourceUrl.trim()
            if (trimmed.isBlank()) return ""
            return FormatUtils.extractVideoId(trimmed).ifEmpty { trimmed }
        }

        internal fun matchesSource(entrySource: String, querySource: String): Boolean {
            if (entrySource.isBlank() || querySource.isBlank()) return false
            if (entrySource == querySource) return true
            val a = FormatUtils.extractVideoId(entrySource)
            val b = FormatUtils.extractVideoId(querySource)
            return a.isNotEmpty() && a == b
        }
    }

    private val appContext = context.applicationContext
    private val lock = Any()
    private val dir = File(appContext.filesDir, "downloads").apply { mkdirs() }
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val entriesMap = LinkedHashMap<String, DownloadEntry>()

    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobRegistry = ActiveJobRegistry()

    internal class ActiveJobRegistry {
        private data class ActiveEntry(val sourceId: String, val job: Job)

        private val registryLock = Any()
        private val jobs = HashMap<String, ActiveEntry>()

        private fun Job.isLive(): Boolean = !isCompleted && !isCancelled

        fun register(key: String, job: Job, sourceId: String = ""): Boolean = synchronized(registryLock) {
            val existing = jobs[key]
            if (existing != null && existing.job.isLive()) {
                return false
            }
            if (sourceId.isNotBlank() && jobs.values.any { it.sourceId == sourceId && it.job.isLive() }) {
                return false
            }
            jobs[key] = ActiveEntry(sourceId, job)
            true
        }

        fun rebind(oldKey: String, newKey: String, job: Job): Boolean = synchronized(registryLock) {
            val current = jobs[oldKey] ?: return false
            if (current.job !== job) return false
            if (oldKey == newKey) return true
            val conflict = jobs[newKey]
            if (conflict != null && conflict.job !== job && conflict.job.isLive()) {
                return false
            }
            jobs.remove(oldKey)
            jobs[newKey] = current
            true
        }

        fun isRegistered(key: String, job: Job): Boolean = synchronized(registryLock) {
            jobs[key]?.job === job
        }

        fun remove(key: String, job: Job) = synchronized(registryLock) {
            if (jobs[key]?.job === job) {
                jobs.remove(key)
            }
        }

        fun cancel(key: String): Job? = synchronized(registryLock) {
            jobs.remove(key)?.job
        }?.also { it.cancel() }

        fun cancelBySource(sourceId: String): List<String> {
            if (sourceId.isBlank()) return emptyList()
            val cancelled = synchronized(registryLock) {
                val matched = jobs.entries.filter { it.value.sourceId == sourceId }
                matched.forEach { jobs.remove(it.key) }
                matched.map { it.key to it.value.job }
            }
            cancelled.forEach { (_, job) -> job.cancel() }
            return cancelled.map { it.first }
        }

        fun containsKey(key: String): Boolean = synchronized(registryLock) { jobs.containsKey(key) }
    }

    private val _entriesFlow = MutableStateFlow<List<DownloadEntry>>(emptyList())
    val entriesFlow: StateFlow<List<DownloadEntry>> = _entriesFlow.asStateFlow()

    /** Maps `fileName` -> live [ActiveDownload] state. */
    private val _activeDownloadsFlow = MutableStateFlow<Map<String, ActiveDownload>>(emptyMap())
    val activeDownloadsFlow: StateFlow<Map<String, ActiveDownload>> = _activeDownloadsFlow.asStateFlow()

    /** Legacy map view (`fileName` -> percentage `0..99` or `-1`). */
    private val _progressFlow = MutableStateFlow<Map<String, Int>>(emptyMap())
    val progressFlow: StateFlow<Map<String, Int>> = _progressFlow.asStateFlow()

    private val _lastErrorFlow = MutableStateFlow<String?>(null)
    val lastErrorFlow: StateFlow<String?> = _lastErrorFlow.asStateFlow()

    init {
        synchronized(lock) {
            cleanupOrphanPartFiles()
            loadInitialLocked()
        }
    }

    fun clearError() {
        _lastErrorFlow.value = null
    }

    fun keyFor(sourceKey: String, title: String, isAudioOnly: Boolean = false): String =
        fileNameFor(sourceKey, title, isAudioOnly)

    fun isDownloaded(sourceKey: String, title: String, isAudioOnly: Boolean = false): Boolean {
        if (sourceKey.isBlank()) return false
        val name = fileNameFor(sourceKey, title, isAudioOnly)
        synchronized(lock) {
            val entry = entriesMap[name] ?: entriesMap.values.firstOrNull {
                matchesSource(it.sourceUrl, sourceKey)
            } ?: return false
            return File(entry.filePath).exists()
        }
    }

    fun findBySourceUrl(videoUrl: String): DownloadEntry? {
        if (videoUrl.isBlank()) return null
        synchronized(lock) {
            return entriesMap.values.firstOrNull {
                matchesSource(it.sourceUrl, videoUrl) && File(it.filePath).exists()
            }
        }
    }

    fun findActiveBySource(sourceUrl: String): ActiveDownload? {
        if (sourceUrl.isBlank()) return null
        return _activeDownloadsFlow.value.values.firstOrNull { matchesSource(it.sourceUrl, sourceUrl) }
    }

    fun totalStorageBytes(): Long = _entriesFlow.value.sumOf { it.sizeBytes.coerceAtLeast(0L) }

    fun availableStorageBytes(): Long = getAvailableStorageBytes()

    private class ExpiredDownloadUrlException(code: Int) : IllegalStateException("Download HTTP $code")

    /**
     * Launches a managed background download in [downloadScope] so it survives leaving PlayerActivity.
     * Deduplicates concurrent downloads of the same target file or source URL, and performs a 1-shot
     * stream URL refresh if YouTube returns HTTP 403 for an expired signed URL (rebinding the job key
     * cleanly if the refreshed fallback switches between `.mp4` and `.m4a`).
     */
    fun startDownload(
        streamUrl: String,
        title: String,
        sourceUrl: String = "",
        channel: String = "",
        thumbnailUrl: String = "",
        isAudioOnly: Boolean = false
    ) {
        if (streamUrl.isBlank()) return
        val effectiveAudio = isAudioOnly || isAudioStreamUrl(streamUrl)
        val stableIdentity = sourceUrl.ifBlank { streamUrl }
        val sourceId = normalizeSourceId(sourceUrl)
        val initialKey = fileNameFor(stableIdentity, title, effectiveAudio)
        val displayTitle = title.ifBlank { "Video" }

        lateinit var job: Job
        job = downloadScope.launch(start = CoroutineStart.LAZY) {
            var activeKey = initialKey
            try {
                try {
                    download(
                        streamUrl = streamUrl,
                        title = title,
                        sourceUrl = sourceUrl,
                        channel = channel,
                        thumbnailUrl = thumbnailUrl,
                        isAudioOnly = effectiveAudio
                    )
                } catch (expired: ExpiredDownloadUrlException) {
                    currentCoroutineContext().ensureActive()
                    if (sourceUrl.isBlank()) throw expired
                    if (!jobRegistry.isRegistered(activeKey, job)) {
                        throw CancellationException("Download cancelled")
                    }
                    setProgress(activeKey, displayTitle, sourceUrl, -1)
                    val quality = if (effectiveAudio) {
                        SettingsManager.StreamQuality.AUDIO_ONLY
                    } else {
                        SettingsManager.getInstance(appContext).getQuality()
                    }
                    val refreshed = StreamResolver.resolve(sourceUrl, quality, forceRefresh = true)
                    currentCoroutineContext().ensureActive()
                    val freshUrl = refreshed.downloadUrl.takeIf { it.isNotBlank() } ?: throw expired
                    val retryAudio = effectiveAudio || refreshed.isDownloadAudioOnly || isAudioStreamUrl(freshUrl)
                    val retryKey = fileNameFor(stableIdentity, title, retryAudio)
                    if (retryKey != activeKey) {
                        if (!jobRegistry.rebind(activeKey, retryKey, job)) {
                            throw CancellationException("Download cancelled")
                        }
                        setProgress(retryKey, displayTitle, sourceUrl, -1)
                        clearProgress(activeKey)
                        activeKey = retryKey
                    } else if (!jobRegistry.isRegistered(activeKey, job)) {
                        throw CancellationException("Download cancelled")
                    }
                    download(
                        streamUrl = freshUrl,
                        title = title,
                        sourceUrl = sourceUrl,
                        channel = channel,
                        thumbnailUrl = thumbnailUrl,
                        isAudioOnly = retryAudio
                    )
                }
            } catch (_: CancellationException) {
                // User-initiated cancel; cleanup already handled in finally blocks
            } catch (e: Exception) {
                Log.w(TAG, "Download failed for $title", e)
                _lastErrorFlow.value = e.localizedMessage?.take(80) ?: "Download failed"
            } finally {
                jobRegistry.remove(activeKey, job)
                clearProgress(activeKey)
            }
        }

        if (!jobRegistry.register(initialKey, job, sourceId)) {
            job.cancel()
            return
        }
        setProgress(initialKey, displayTitle, sourceUrl, 0)
        if (!jobRegistry.isRegistered(initialKey, job)) {
            clearProgress(initialKey)
            return
        }
        job.start()
    }

    fun cancelDownload(fileName: String) {
        jobRegistry.cancel(fileName)
        clearProgress(fileName)
        downloadScope.launch {
            runCatching { File(dir, "$fileName.part").delete() }
        }
    }

    fun cancelBySource(sourceUrl: String) {
        if (sourceUrl.isBlank()) return
        val keys = LinkedHashSet<String>()
        keys.addAll(jobRegistry.cancelBySource(normalizeSourceId(sourceUrl)))
        _activeDownloadsFlow.value.values
            .filter { matchesSource(it.sourceUrl, sourceUrl) }
            .forEach { keys.add(it.fileName) }
        for (key in keys) {
            cancelDownload(key)
        }
    }

    suspend fun download(
        streamUrl: String,
        title: String,
        sourceUrl: String = "",
        channel: String = "",
        thumbnailUrl: String = "",
        isAudioOnly: Boolean = false
    ): DownloadEntry = withContext(Dispatchers.IO) {
        val effectiveAudio = isAudioOnly || isAudioStreamUrl(streamUrl)
        val stableIdentity = sourceUrl.ifBlank { streamUrl }
        val name = fileNameFor(stableIdentity, title, effectiveAudio)
        val displayTitle = title.ifBlank { "Video" }
        val file = File(dir, name)
        val tempFile = File(dir, "$name.part")
        var completed = false
        var touchedDestFile = false

        setProgress(name, displayTitle, sourceUrl, 0)

        val conn = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", DownloaderImpl.USER_AGENT)
            setRequestProperty("Accept-Encoding", "identity")
        }

        val job = currentCoroutineContext()[Job]
        val cancelHandle = job?.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                runCatching { conn.disconnect() }
            }
        }

        try {
            tempFile.delete()
            val responseCode = conn.responseCode
            if (responseCode == HttpURLConnection.HTTP_FORBIDDEN) {
                throw ExpiredDownloadUrlException(responseCode)
            }
            if (responseCode !in 200..299) {
                throw IllegalStateException("Download HTTP $responseCode")
            }
            val contentLength = conn.contentLengthLong
            val requiredBytes = contentLength.coerceAtLeast(0L) + MIN_FREE_STORAGE_MARGIN_BYTES
            if (getAvailableStorageBytes() < requiredBytes) {
                throw IllegalStateException("Not enough watch storage")
            }
            var downloadedBytes = 0L
            var lastReportedPct = 0

            conn.inputStream.use { inp ->
                tempFile.outputStream().buffered(32 * 1024).use { out ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        if (job?.isActive == false) throw CancellationException("Download cancelled")
                        val read = inp.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        downloadedBytes += read
                        if (contentLength > 0L) {
                            val pct = ((downloadedBytes * 100L) / contentLength).toInt().coerceIn(0, 99)
                            if (pct >= lastReportedPct + 2) {
                                lastReportedPct = pct
                                setProgress(name, displayTitle, sourceUrl, pct)
                            }
                        } else if (lastReportedPct != -1) {
                            lastReportedPct = -1
                            setProgress(name, displayTitle, sourceUrl, -1)
                        }
                    }
                }
            }

            if (downloadedBytes <= 0L) {
                throw IllegalStateException("Empty download response")
            }

            // On Android POSIX filesystems, renameTo atomically replaces any existing target file in the same dir
            if (!tempFile.renameTo(file)) {
                touchedDestFile = true
                tempFile.copyTo(file, overwrite = true)
                tempFile.delete()
            } else {
                touchedDestFile = true
            }

            val entry = DownloadEntry(
                fileName = name,
                title = displayTitle,
                filePath = file.absolutePath,
                sourceUrl = sourceUrl,
                channel = channel,
                thumbnailUrl = FormatUtils.optimizeThumbnail(thumbnailUrl, sourceUrl),
                sizeBytes = file.length(),
                isAudioOnly = effectiveAudio,
                createdAt = System.currentTimeMillis()
            )
            synchronized(lock) {
                entriesMap[name] = entry
                persistLocked()
            }
            completed = true
            entry
        } finally {
            clearProgress(name)
            cancelHandle?.dispose()
            runCatching { conn.disconnect() }
            if (!completed) {
                tempFile.delete()
                if (touchedDestFile) {
                    file.delete()
                    synchronized(lock) {
                        if (entriesMap.remove(name) != null) persistLocked()
                    }
                }
            }
        }
    }

    fun getAll(): List<DownloadEntry> {
        synchronized(lock) {
            var changed = false
            val iter = entriesMap.iterator()
            while (iter.hasNext()) {
                val item = iter.next().value
                if (!File(item.filePath).exists()) {
                    iter.remove()
                    changed = true
                }
            }
            if (changed) persistLocked()
            return _entriesFlow.value
        }
    }

    fun delete(fileName: String) {
        cancelDownload(fileName)
        val file = File(dir, fileName)
        PlaybackService.onLocalFileDeleted(file.absolutePath)
        file.delete()
        File(dir, "$fileName.part").delete()
        HistoryManager.getInstance(appContext).removeLocalPosition(file.absolutePath)
        synchronized(lock) {
            if (entriesMap.remove(fileName) != null) {
                persistLocked()
            }
        }
    }

    fun deleteBySource(sourceKey: String, title: String, isAudioOnly: Boolean = false) {
        cancelBySource(sourceKey)
        val primaryName = fileNameFor(sourceKey, title, isAudioOnly)
        val extraNames = synchronized(lock) {
            entriesMap.values
                .filter { it.fileName != primaryName && matchesSource(it.sourceUrl, sourceKey) }
                .map { it.fileName }
        }
        delete(primaryName)
        for (extra in extraNames) {
            delete(extra)
        }
    }

    private fun getAvailableStorageBytes(): Long {
        return runCatching {
            val sm = appContext.getSystemService(StorageManager::class.java)
            if (sm != null) {
                val uuid = sm.getUuidForPath(dir)
                sm.getAllocatableBytes(uuid)
            } else {
                dir.usableSpace
            }
        }.getOrElse { dir.usableSpace }
    }

    private fun setProgress(fileName: String, title: String, sourceUrl: String, pct: Int) {
        _progressFlow.update { current -> current + (fileName to pct) }
        _activeDownloadsFlow.update { current ->
            current + (fileName to ActiveDownload(fileName, title, sourceUrl, pct))
        }
    }

    private fun clearProgress(fileName: String) {
        _progressFlow.update { current -> current - fileName }
        _activeDownloadsFlow.update { current -> current - fileName }
    }

    private fun cleanupOrphanPartFiles() {
        dir.listFiles()?.forEach { f ->
            if (f.name.endsWith(".part")) f.delete()
        }
    }

    private fun loadInitialLocked() {
        val rawJson = prefs.getString(KEY_JSON, null)
        if (rawJson != null) {
            try {
                val arr = JSONArray(rawJson)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val fileName = o.optString("fileName")
                    if (fileName.isBlank()) continue
                    val f = File(dir, fileName)
                    if (!f.exists()) continue
                    entriesMap[fileName] = DownloadEntry(
                        fileName = fileName,
                        title = o.optString("title", fileName),
                        filePath = f.absolutePath,
                        sourceUrl = o.optString("sourceUrl", ""),
                        channel = o.optString("channel", ""),
                        thumbnailUrl = o.optString("thumbnailUrl", ""),
                        sizeBytes = f.length(),
                        isAudioOnly = o.optBoolean("isAudioOnly", fileName.endsWith(".m4a")),
                        createdAt = o.optLong("createdAt", f.lastModified())
                    )
                }
                publishLocked()
                return
            } catch (_: Exception) {
            }
        }

        val legacy = prefs.getStringSet(LEGACY_KEY, null)
        if (!legacy.isNullOrEmpty()) {
            for (raw in legacy) {
                val p = raw.split(LEGACY_SEP, limit = 2)
                if (p.size == 2) {
                    val f = File(dir, p[0])
                    if (f.exists()) {
                        entriesMap[p[0]] = DownloadEntry(
                            fileName = p[0],
                            title = p[1],
                            filePath = f.absolutePath,
                            sizeBytes = f.length(),
                            isAudioOnly = p[0].endsWith(".m4a"),
                            createdAt = f.lastModified()
                        )
                    }
                }
            }
            persistLocked(removeLegacy = true)
            return
        }
        publishLocked()
    }

    private fun persistLocked(removeLegacy: Boolean = false) {
        val sorted = entriesMap.values.sortedByDescending { it.createdAt }
        val arr = JSONArray()
        for (e in sorted) {
            arr.put(
                JSONObject()
                    .put("fileName", e.fileName)
                    .put("title", e.title)
                    .put("sourceUrl", e.sourceUrl)
                    .put("channel", e.channel)
                    .put("thumbnailUrl", e.thumbnailUrl)
                    .put("sizeBytes", e.sizeBytes)
                    .put("isAudioOnly", e.isAudioOnly)
                    .put("createdAt", e.createdAt)
            )
        }
        val editor = prefs.edit().putString(KEY_JSON, arr.toString())
        if (removeLegacy) editor.remove(LEGACY_KEY)
        editor.apply()
        _entriesFlow.value = sorted
    }

    private fun publishLocked() {
        _entriesFlow.value = entriesMap.values.sortedByDescending { it.createdAt }
    }
}
