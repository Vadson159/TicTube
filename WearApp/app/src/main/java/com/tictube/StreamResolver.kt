package com.tictube

import android.util.LruCache
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.comments.CommentsExtractor
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.Description
import org.schabi.newpipe.extractor.stream.StreamExtractor
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import kotlin.math.abs

@Immutable
data class VideoChapter(
    val title: String,
    val startSeconds: Int
)

@Immutable
data class CommentItem(
    val id: String,
    val author: String,
    val avatarUrl: String,
    val text: String,
    val likesText: String,
    val date: String,
    val isPinned: Boolean = false,
    val isHearted: Boolean = false
)

enum class CommentsStatus {
    LOADED,
    DISABLED,
    ERROR
}

data class CommentsPageResult(
    val comments: List<CommentItem>,
    val extractor: CommentsExtractor? = null,
    val nextPage: Page? = null,
    val status: CommentsStatus = CommentsStatus.LOADED
)

@Immutable
data class ResolvedStream(
    val sourceUrl: String,
    val primaryUrl: String,
    val secondaryAudioUrl: String?,
    val downloadUrl: String,
    val isDownloadAudioOnly: Boolean,
    val isHls: Boolean,
    val isAudioOnly: Boolean,
    val isLive: Boolean,
    val isShort: Boolean,
    val resolvedQualityLabel: String,
    val title: String,
    val uploaderName: String,
    val uploaderUrl: String,
    val uploaderAvatarUrl: String,
    val subscriberCount: Long,
    val thumbnailUrl: String,
    val durationSec: Long,
    val viewCount: Long,
    val likeCount: Long,
    val uploadDate: String,
    val description: String,
    val chapters: List<VideoChapter>,
    val relatedVideos: List<VideoItem>
)

/**
 * High-speed stream extraction, adaptive multi-resolution selector, LRU cache,
 * and background queue prefetcher built around NewPipeExtractor.
 *
 * Unlocks real 480p / 720p / 1080p adaptive playback via [ResolvedStream.secondaryAudioUrl]
 * (paired with ExoPlayer's `MergingMediaSource`), hardware-friendly codec selection
 * (avoids software AV1 lag on Wear OS), vertical Shorts resolution normalization,
 * bounded striped locking, and 0-ms in-player quality switching.
 */
object StreamResolver {

    private const val CACHE_TTL_MS = 25L * 60L * 1000L // 25 minutes
    private const val MUTEX_STRIPES = 32

    internal data class CandidateVideo(
        val url: String,
        val height: Int,
        val fps: Int,
        val bitrate: Int,
        val codec: String,
        val isVideoOnly: Boolean,
        val isMp4: Boolean = true
    )

    internal data class CandidateAudio(
        val url: String,
        val bitrate: Int,
        val codec: String,
        val isOriginal: Boolean,
        val isM4a: Boolean
    )

    internal data class CachedStreamData(
        val fetchedAtMs: Long,
        val sourceUrl: String,
        val title: String,
        val uploaderName: String,
        val uploaderUrl: String,
        val uploaderAvatarUrl: String,
        val subscriberCount: Long,
        val thumbnailUrl: String,
        val durationSec: Long,
        val viewCount: Long,
        val likeCount: Long,
        val uploadDate: String,
        val description: String,
        val isLive: Boolean,
        val isShort: Boolean,
        val hlsUrl: String?,
        val muxedVideos: List<CandidateVideo>,
        val adaptiveVideos: List<CandidateVideo>,
        val audios: List<CandidateAudio>,
        val chapters: List<VideoChapter>,
        val relatedVideos: List<VideoItem>
    )

    private val cache = LruCache<String, CachedStreamData>(24)
    private val mutexStripes = Array(MUTEX_STRIPES) { Mutex() }
    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun mutexFor(key: String): Mutex =
        mutexStripes[(key.hashCode() and Int.MAX_VALUE) % MUTEX_STRIPES]

    fun clearCache() {
        synchronized(cache) {
            cache.evictAll()
        }
    }

    fun prefetch(ytUrl: String, quality: SettingsManager.StreamQuality) {
        if (ytUrl.isBlank() || ytUrl.startsWith("file://") || ytUrl.startsWith("/")) return
        val key = cacheKey(ytUrl)
        val cached = synchronized(cache) { cache.get(key) }
        if (cached != null && System.currentTimeMillis() - cached.fetchedAtMs < CACHE_TTL_MS) return
        prefetchScope.launch {
            runCatching { resolve(ytUrl, quality) }
        }
    }

    suspend fun resolve(
        ytUrl: String,
        quality: SettingsManager.StreamQuality,
        forceRefresh: Boolean = false,
        forceMuxedFallback: Boolean = false
    ): ResolvedStream = withContext(Dispatchers.IO) {
        val key = cacheKey(ytUrl)
        val mutex = mutexFor(key)
        val data = mutex.withLock {
            val now = System.currentTimeMillis()
            val cached = synchronized(cache) { cache.get(key) }
            if (!forceRefresh && cached != null && now - cached.fetchedAtMs < CACHE_TTL_MS) {
                cached
            } else {
                val fresh = fetchStreamData(ytUrl)
                synchronized(cache) { cache.put(key, fresh) }
                fresh
            }
        }
        selectForQuality(data, quality, forceMuxedFallback = forceMuxedFallback)
    }

    suspend fun loadInitialComments(ytUrl: String): CommentsPageResult = withContext(Dispatchers.IO) {
        try {
            val ce = ServiceList.YouTube.getCommentsExtractor(ytUrl)
            ce.fetchPage()
            if (ce.isCommentsDisabled) {
                return@withContext CommentsPageResult(emptyList(), status = CommentsStatus.DISABLED)
            }
            val page = ce.initialPage
            CommentsPageResult(
                comments = page.items.map { it.toCommentItem() },
                extractor = ce,
                nextPage = page.nextPage,
                status = CommentsStatus.LOADED
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CommentsPageResult(emptyList(), status = CommentsStatus.ERROR)
        }
    }

    suspend fun loadMoreComments(extractor: CommentsExtractor, nextPage: Page): CommentsPageResult =
        withContext(Dispatchers.IO) {
            try {
                val page = extractor.getPage(nextPage)
                CommentsPageResult(
                    comments = page.items.map { it.toCommentItem() },
                    extractor = extractor,
                    nextPage = page.nextPage,
                    status = CommentsStatus.LOADED
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CommentsPageResult(emptyList(), extractor, null, status = CommentsStatus.ERROR)
            }
        }

    fun InfoItem.toVideoItemOrNull(): VideoItem? = when (this) {
        is StreamInfoItem -> if (url.isNullOrBlank()) null else toVideoItem()
        is PlaylistInfoItem -> if (url.isNullOrBlank()) {
            null
        } else {
            VideoItem(
                id = url,
                title = "\uD83C\uDFB5 ${name.orEmpty().ifBlank { "Playlist" }}",
                channel = uploaderName.orEmpty(),
                durationText = if (streamCount > 0) "$streamCount videos" else "Playlist",
                thumbnailUrl = FormatUtils.optimizeThumbnail(thumbnails.firstOrNull()?.url.orEmpty(), url),
                videoUrl = url,
                type = ItemType.PLAYLIST,
                uploaderUrl = uploaderUrl.orEmpty()
            )
        }
        is ChannelInfoItem -> if (url.isNullOrBlank()) null else toChannelVideoItem()
        else -> null
    }

    fun ChannelInfoItem.toChannelVideoItem(): VideoItem {
        val subText = if (subscriberCount >= 0L) {
            "${FormatUtils.formatCompactCount(subscriberCount)} subs"
        } else {
            ""
        }
        val rawAvatar = thumbnails.maxByOrNull { it.width }?.url
            ?: thumbnails.firstOrNull()?.url.orEmpty()
        val avatar = FormatUtils.optimizeThumbnail(rawAvatar)
        val cleanUrl = url.orEmpty()
        return VideoItem(
            id = SubscriptionManager.normalizeUrl(cleanUrl).ifBlank { cleanUrl },
            title = name.orEmpty().ifBlank { "Channel" },
            channel = subText,
            durationText = "Channel",
            thumbnailUrl = avatar,
            videoUrl = cleanUrl,
            type = ItemType.CHANNEL,
            uploaderUrl = cleanUrl
        )
    }

    fun StreamInfoItem.toVideoItem(): VideoItem {
        val live = streamType == StreamType.LIVE_STREAM || streamType == StreamType.AUDIO_LIVE_STREAM
        val durSec = if (live) -1L else duration.coerceAtLeast(0L)
        val shortFlag = !live && (
            runCatching { isShortFormContent }.getOrDefault(false) ||
                url.contains("/shorts/", ignoreCase = true) ||
                durSec in 1..62
            )
        val rawThumb = thumbnails.maxByOrNull { it.width }?.url ?: thumbnails.firstOrNull()?.url.orEmpty()
        val videoId = FormatUtils.extractVideoId(url).ifEmpty { url }
        return VideoItem(
            id = videoId,
            title = name.orEmpty(),
            channel = uploaderName.orEmpty(),
            durationText = if (live) "LIVE" else FormatUtils.formatDuration(durSec),
            thumbnailUrl = FormatUtils.optimizeThumbnail(rawThumb, url),
            videoUrl = url,
            type = ItemType.VIDEO,
            isLive = live,
            durationSec = durSec.coerceAtLeast(0L),
            isShort = shortFlag,
            uploaderUrl = uploaderUrl.orEmpty()
        )
    }

    private fun fetchStreamData(ytUrl: String): CachedStreamData {
        val ext = ServiceList.YouTube.getStreamExtractor(ytUrl)
        ext.fetchPage()

        val title = runCatching { ext.name.orEmpty() }.getOrDefault("")
        val uploaderUrl = runCatching { ext.uploaderUrl.orEmpty() }.getOrDefault("")
        val uploaderName = runCatching { ext.uploaderName.orEmpty() }.getOrDefault("")
        val uploaderAvatar = runCatching {
            val raw = ext.uploaderAvatars.maxByOrNull { it.width }?.url ?: ext.uploaderAvatars.firstOrNull()?.url.orEmpty()
            FormatUtils.optimizeThumbnail(raw)
        }.getOrDefault("")
        val subCount = runCatching { ext.uploaderSubscriberCount }.getOrDefault(-1L)
        val rawThumb = runCatching {
            ext.thumbnails.maxByOrNull { it.width }?.url ?: ext.thumbnails.firstOrNull()?.url.orEmpty()
        }.getOrDefault("")
        val cleanThumb = FormatUtils.optimizeThumbnail(rawThumb, ytUrl)

        val desc = runCatching {
            val d = ext.description
            formatDescriptionText(d.content, d.type)
        }.getOrDefault("")

        val sType = runCatching { ext.streamType }.getOrDefault(StreamType.VIDEO_STREAM)
        val isLive = sType == StreamType.LIVE_STREAM || sType == StreamType.AUDIO_LIVE_STREAM
        val durationSec = if (isLive) 0L else runCatching { ext.length.coerceAtLeast(0L) }.getOrDefault(0L)
        val isShort = !isLive && (
            runCatching { ext.isShortFormContent }.getOrDefault(false) ||
                ytUrl.contains("/shorts/", ignoreCase = true) ||
                durationSec in 1..62
            )
        val viewCount = runCatching { ext.viewCount }.getOrDefault(-1L)
        val likeCount = runCatching { ext.likeCount }.getOrDefault(-1L)
        val uploadDate = runCatching { ext.textualUploadDate.orEmpty() }.getOrDefault("")
        val hlsUrl = if (isLive) runCatching { ext.hlsUrl.takeIf { it.isNotBlank() } }.getOrNull() else null

        val muxed = runCatching {
            ext.videoStreams.orEmpty().mapNotNull { it.toCandidate(isVideoOnlyOverride = false) }
        }.getOrDefault(emptyList())

        val adaptive = runCatching {
            ext.videoOnlyStreams.orEmpty().mapNotNull { it.toCandidate(isVideoOnlyOverride = true) }
        }.getOrDefault(emptyList())

        val audios = runCatching {
            ext.audioStreams.orEmpty().mapNotNull { it.toCandidate() }
        }.getOrDefault(emptyList())

        val chapters = runCatching {
            ext.streamSegments.orEmpty()
                .map { seg -> VideoChapter(seg.title.orEmpty().trim(), seg.startTimeSeconds.coerceAtLeast(0)) }
                .filter { it.title.isNotBlank() }
                .sortedBy { it.startSeconds }
        }.getOrDefault(emptyList())

        val related = runCatching {
            val seen = HashSet<String>()
            val currentId = cacheKey(ytUrl)
            ext.relatedItems?.items.orEmpty()
                .filterIsInstance<StreamInfoItem>()
                .filter { !it.url.isNullOrBlank() }
                .map { it.toVideoItem() }
                .filter { item ->
                    val k = cacheKey(item.videoUrl)
                    k.isNotBlank() && k != currentId && seen.add(k)
                }
                .take(12)
        }.getOrDefault(emptyList())

        return CachedStreamData(
            fetchedAtMs = System.currentTimeMillis(),
            sourceUrl = ytUrl,
            title = title,
            uploaderName = uploaderName,
            uploaderUrl = uploaderUrl,
            uploaderAvatarUrl = uploaderAvatar,
            subscriberCount = if (subCount == StreamExtractor.UNKNOWN_SUBSCRIBER_COUNT) -1L else subCount,
            thumbnailUrl = cleanThumb,
            durationSec = durationSec,
            viewCount = viewCount,
            likeCount = likeCount,
            uploadDate = uploadDate,
            description = desc,
            isLive = isLive,
            isShort = isShort,
            hlsUrl = hlsUrl,
            muxedVideos = muxed,
            adaptiveVideos = adaptive,
            audios = audios,
            chapters = chapters,
            relatedVideos = related
        )
    }

    internal fun selectForQuality(
        data: CachedStreamData,
        quality: SettingsManager.StreamQuality,
        forceMuxedFallback: Boolean = false
    ): ResolvedStream {
        val bestAudio = pickBestAudio(data.audios)
        val bestDownloadMuxed = pickBestDownloadMuxed(data.muxedVideos, quality.targetHeight)

        // 1. Live HLS stream
        if (data.isLive && !data.hlsUrl.isNullOrBlank()) {
            val audioMode = quality == SettingsManager.StreamQuality.AUDIO_ONLY
            return data.toResolved(
                primaryUrl = data.hlsUrl,
                secondaryAudioUrl = null,
                downloadUrl = "",
                isDownloadAudioOnly = false,
                isHls = true,
                isAudioOnly = audioMode,
                qualityLabel = if (audioMode) "LIVE \uD83C\uDFA7" else "LIVE"
            )
        }

        // 2. Explicit Audio-Only mode
        if (quality == SettingsManager.StreamQuality.AUDIO_ONLY) {
            val audioUrl = bestAudio?.url ?: bestDownloadMuxed?.url
                ?: throw IllegalStateException("No playable audio streams found")
            return data.toResolved(
                primaryUrl = audioUrl,
                secondaryAudioUrl = null,
                downloadUrl = if (data.isLive) "" else (bestAudio?.url ?: audioUrl),
                isDownloadAudioOnly = !data.isLive && bestAudio != null,
                isHls = false,
                isAudioOnly = true,
                qualityLabel = if (data.isLive) "LIVE \uD83C\uDFA7" else "\uD83C\uDFA7 Audio"
            )
        }

        val targetH = quality.targetHeight

        // 3. Forced safe muxed fallback (after an adaptive decoder/merge error)
        if (forceMuxedFallback && data.muxedVideos.isNotEmpty()) {
            val safeMuxed = pickBestVideo(data.muxedVideos, targetH.coerceAtMost(720))
            if (safeMuxed != null) {
                return data.toResolved(
                    primaryUrl = safeMuxed.url,
                    secondaryAudioUrl = null,
                    downloadUrl = if (data.isLive) "" else (bestDownloadMuxed?.url ?: safeMuxed.url),
                    isDownloadAudioOnly = false,
                    isHls = false,
                    isAudioOnly = false,
                    qualityLabel = if (data.isLive) "LIVE" else "${safeMuxed.height}p"
                )
            }
        }

        // 4. Fast path for 360p: if a muxed non-AV1 stream matches ~360p, single stream avoids dual-connection overhead
        if (targetH <= 360) {
            val muxedNear360 = data.muxedVideos
                .filter { it.height in 240..420 && !it.codec.startsWith("av01", ignoreCase = true) }
            val muxed360 = if (muxedNear360.isNotEmpty()) {
                val closestDist = muxedNear360.minOf { abs(it.height - 360) }
                pickBestVideo(muxedNear360.filter { abs(it.height - 360) == closestDist }, 360)
            } else {
                null
            }
            if (muxed360 != null) {
                return data.toResolved(
                    primaryUrl = muxed360.url,
                    secondaryAudioUrl = null,
                    downloadUrl = if (data.isLive) "" else (bestDownloadMuxed?.url ?: muxed360.url),
                    isDownloadAudioOnly = false,
                    isHls = false,
                    isAudioOnly = false,
                    qualityLabel = if (data.isLive) "LIVE" else "${muxed360.height}p"
                )
            }
        }

        // 5. General multi-resolution selection across muxed + adaptive video streams
        val allCandidates = buildList {
            addAll(data.muxedVideos)
            if (!forceMuxedFallback && bestAudio != null) {
                addAll(data.adaptiveVideos)
            }
        }

        val chosenVideo = pickBestVideo(allCandidates, targetH)
        if (chosenVideo != null) {
            val secondaryAudio = if (chosenVideo.isVideoOnly) bestAudio?.url else null
            val dlUrl = if (data.isLive) "" else (bestDownloadMuxed?.url ?: bestAudio?.url.orEmpty())
            val dlAudioOnly = !data.isLive && bestDownloadMuxed == null && bestAudio != null
            return data.toResolved(
                primaryUrl = chosenVideo.url,
                secondaryAudioUrl = secondaryAudio,
                downloadUrl = dlUrl,
                isDownloadAudioOnly = dlAudioOnly,
                isHls = false,
                isAudioOnly = false,
                qualityLabel = when {
                    data.isLive -> "LIVE"
                    chosenVideo.height > 0 -> "${chosenVideo.height}p"
                    else -> quality.shortLabel
                }
            )
        }

        // 6. Fallback to audio if video streams are unavailable
        if (bestAudio != null) {
            return data.toResolved(
                primaryUrl = bestAudio.url,
                secondaryAudioUrl = null,
                downloadUrl = if (data.isLive) "" else bestAudio.url,
                isDownloadAudioOnly = !data.isLive,
                isHls = false,
                isAudioOnly = true,
                qualityLabel = if (data.isLive) "LIVE \uD83C\uDFA7" else "\uD83C\uDFA7 Audio"
            )
        }

        throw IllegalStateException("No playable streams available")
    }

    internal fun parseResolutionTier(resolutionLabel: String?, width: Int, height: Int): Int {
        // For vertical videos (e.g. YouTube Shorts 720x1280 or 360x640), YouTube's resolution tier
        // is the short dimension (720p / 360p), NOT the tall vertical pixel count!
        if (width > 0 && height > 0 && height > width) {
            return width
        }
        val fromLabel = resolutionLabel?.trim()?.takeWhile { it.isDigit() }?.toIntOrNull()
        if (fromLabel != null && fromLabel in 100..4320) {
            return fromLabel
        }
        if (height > 0) return height
        if (width > 0) return width
        return 360
    }

    internal fun pickBestVideo(candidates: List<CandidateVideo>, targetHeight: Int): CandidateVideo? {
        if (candidates.isEmpty()) return null

        // Prefer non-AV1 codecs (H.264 / VP9 have hardware decode on Wear OS SoCs)
        val nonAv1 = candidates.filterNot { it.codec.startsWith("av01", ignoreCase = true) }
        val pool = nonAv1.ifEmpty { candidates }

        // Prefer highest resolution <= targetHeight; if none, smallest resolution > targetHeight
        val atOrBelow = pool.filter { it.height in 1..targetHeight }
        val heightFiltered = if (atOrBelow.isNotEmpty()) {
            val bestHeight = atOrBelow.maxOf { it.height }
            atOrBelow.filter { it.height == bestHeight }
        } else {
            val above = pool.filter { it.height > targetHeight }
            if (above.isNotEmpty()) {
                val minAbove = above.minOf { it.height }
                above.filter { it.height == minAbove }
            } else {
                pool
            }
        }

        return heightFiltered.maxByOrNull { v ->
            var score = 0
            // Prefer muxed when resolution is equal (1 HTTP stream instead of 2)
            if (!v.isVideoOnly) score += 400
            // Prefer H.264 (avc1) hardware decoder efficiency on Wear OS
            when {
                v.codec.contains("avc", ignoreCase = true) || v.codec.contains("h264", ignoreCase = true) -> score += 300
                v.codec.contains("vp9", ignoreCase = true) || v.codec.contains("vp09", ignoreCase = true) -> score += 150
            }
            // Prefer MP4 container on tie
            if (v.isMp4) score += 40
            // Prefer <= 30fps on smartwatch displays to save battery & thermal budget
            if (v.fps in 1..30) score += 100
            score
        }
    }

    internal fun pickBestAudio(audios: List<CandidateAudio>): CandidateAudio? {
        if (audios.isEmpty()) return null
        val originals = audios.filter { it.isOriginal }
        val pool = originals.ifEmpty { audios }
        return pool.maxByOrNull { a ->
            var score = a.bitrate.coerceIn(0, 192)
            if (a.isM4a) score += 250 // AAC in MP4 container: hardware-decoded + clean .m4a save
            score
        }
    }

    internal fun pickBestDownloadMuxed(muxed: List<CandidateVideo>, targetHeight: Int): CandidateVideo? {
        if (muxed.isEmpty()) return null
        val target = targetHeight.coerceAtLeast(360)
        // Strongly prefer MP4/H.264 muxed streams so saved `.mp4` files match their container
        val mp4Pool = muxed.filter { it.isMp4 && !it.codec.startsWith("av01", ignoreCase = true) }
        val pool = mp4Pool.ifEmpty { muxed }
        val below = pool.filter { it.height in 1..target }
        return if (below.isNotEmpty()) {
            below.maxByOrNull { it.height }
        } else {
            // Avoid blowing watch storage: if nothing is <= target, pick the smallest above target
            pool.minByOrNull { if (it.height > 0) it.height else Int.MAX_VALUE }
        }
    }

    /** Picks the first related video not already present in [existingUrls], falling back to first related. */
    internal fun selectUnseenRelated(related: List<VideoItem>, existingUrls: Collection<String>): VideoItem? {
        if (related.isEmpty()) return null
        val existingIds = existingUrls.mapTo(HashSet()) { cacheKey(it) }
        return related.firstOrNull { vid -> cacheKey(vid.videoUrl) !in existingIds } ?: related.firstOrNull()
    }

    private fun VideoStream.toCandidate(isVideoOnlyOverride: Boolean): CandidateVideo? {
        if (!isUrl) return null
        val urlStr = content.takeIf { it.isNotBlank() } ?: return null
        val tier = parseResolutionTier(
            resolutionLabel = runCatching { getResolution() }.getOrNull(),
            width = width,
            height = height
        )
        val codecStr = codec.orEmpty()
        val formatName = runCatching { format?.name.orEmpty() }.getOrDefault("")
        val isMp4 = formatName.contains("MPEG_4", ignoreCase = true) ||
            formatName.contains("MP4", ignoreCase = true) ||
            codecStr.contains("avc", ignoreCase = true)
        return CandidateVideo(
            url = urlStr,
            height = tier,
            fps = fps,
            bitrate = bitrate,
            codec = codecStr,
            isVideoOnly = isVideoOnlyOverride || isVideoOnly(),
            isMp4 = isMp4
        )
    }

    private fun AudioStream.toCandidate(): CandidateAudio? {
        if (!isUrl) return null
        val urlStr = content.takeIf { it.isNotBlank() } ?: return null
        val trackType = runCatching { audioTrackType }.getOrNull()
        val isOrig = trackType == null || trackType == AudioTrackType.ORIGINAL
        val codecStr = codec.orEmpty()
        val formatName = runCatching { format?.name.orEmpty() }.getOrDefault("")
        val isM4a = codecStr.contains("mp4a", ignoreCase = true) || formatName.contains("M4A", ignoreCase = true)
        return CandidateAudio(
            url = urlStr,
            bitrate = averageBitrate.takeIf { it > 0 } ?: (bitrate / 1000).coerceAtLeast(64),
            codec = codecStr,
            isOriginal = isOrig,
            isM4a = isM4a
        )
    }

    internal fun formatDescriptionText(content: String?, descriptionType: Int): String {
        val raw = content.orEmpty()
        return if (descriptionType == Description.HTML) {
            FormatUtils.stripHtmlAndDecodeEntities(raw)
        } else {
            FormatUtils.cleanPlainText(raw)
        }
    }

    private fun CommentsInfoItem.toCommentItem(): CommentItem {
        val rawText = runCatching {
            val desc = commentText
            formatDescriptionText(desc.content, desc.type)
        }.getOrDefault("")
        val likes = textualLikeCount?.takeIf { it.isNotBlank() }
            ?: likeCount.takeIf { it >= 0 }?.let { FormatUtils.formatCompactCount(it.toLong()) }
            ?: ""
        val avatar = FormatUtils.optimizeThumbnail(uploaderAvatars.firstOrNull()?.url.orEmpty())
        return CommentItem(
            id = commentId.orEmpty().ifBlank { "${uploaderName}_${rawText.hashCode()}" },
            author = uploaderName.orEmpty().ifBlank { "User" },
            avatarUrl = avatar,
            text = rawText,
            likesText = likes,
            date = textualUploadDate.orEmpty(),
            isPinned = isPinned,
            isHearted = isHeartedByUploader
        )
    }

    private fun CachedStreamData.toResolved(
        primaryUrl: String,
        secondaryAudioUrl: String?,
        downloadUrl: String,
        isDownloadAudioOnly: Boolean,
        isHls: Boolean,
        isAudioOnly: Boolean,
        qualityLabel: String
    ): ResolvedStream = ResolvedStream(
        sourceUrl = sourceUrl,
        primaryUrl = primaryUrl,
        secondaryAudioUrl = secondaryAudioUrl,
        downloadUrl = downloadUrl,
        isDownloadAudioOnly = isDownloadAudioOnly,
        isHls = isHls,
        isAudioOnly = isAudioOnly,
        isLive = isLive,
        isShort = isShort,
        resolvedQualityLabel = qualityLabel,
        title = title,
        uploaderName = uploaderName,
        uploaderUrl = uploaderUrl,
        uploaderAvatarUrl = uploaderAvatarUrl,
        subscriberCount = subscriberCount,
        thumbnailUrl = thumbnailUrl,
        durationSec = durationSec,
        viewCount = viewCount,
        likeCount = likeCount,
        uploadDate = uploadDate,
        description = description,
        chapters = chapters,
        relatedVideos = relatedVideos
    )

    internal fun cacheKey(url: String): String {
        val vId = FormatUtils.extractVideoId(url)
        return vId.ifEmpty { url.trim() }
    }
}
