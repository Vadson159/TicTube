package com.tictube

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.exoplayer.ExoPlayer
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.foundation.rotary.rotaryScrollable
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

internal enum class CommentsUiState {
    IDLE,
    LOADING,
    LOADED,
    DISABLED,
    ERROR
}

internal fun computeQueueWindow(queueSize: Int, currentIndex: Int): IntRange {
    if (queueSize <= 0) return IntRange.EMPTY
    val safeCurrent = currentIndex.coerceIn(0, queueSize - 1)
    val startIdx = (safeCurrent - 2).coerceAtLeast(0)
    val endExclusive = (startIdx + 12).coerceAtMost(queueSize)
    return startIdx until endExclusive
}

internal fun computeChaptersHeaderIndex(
    hasStats: Boolean,
    queueSize: Int,
    currentIndex: Int,
    queueExpanded: Boolean,
    showChannelCard: Boolean,
    hasDescription: Boolean
): Int {
    var idx = 3 // info_back_btn, info_title, info_quick_toggles
    if (hasStats) idx++
    if (queueSize > 1) {
        idx++ // queue_hdr
        if (queueExpanded) {
            val window = computeQueueWindow(queueSize, currentIndex)
            idx += (window.last - window.first + 1).coerceAtLeast(0)
        }
    }
    if (showChannelCard) idx++
    if (hasDescription) idx++
    return idx
}

@Composable
internal fun InfoPage(
    player: ExoPlayer?,
    snap: PlaybackSnapshot,
    isSubscribed: Boolean,
    comments: List<CommentItem>,
    commentsState: CommentsUiState,
    hasMoreComments: Boolean,
    isLoadingMoreComments: Boolean,
    scrollToChapters: Boolean,
    onChaptersScrollConsumed: () -> Unit,
    focusReq: FocusRequester,
    onBackToVideo: () -> Unit,
    onToggleRepeat: () -> Unit,
    onCycleSleepTimer: () -> Unit,
    onJumpToQueueIndex: (Int) -> Unit,
    onToggleSubscribe: () -> Unit,
    onOpenChannel: () -> Unit,
    onSeekToChapter: (Int) -> Unit,
    onPlayRelated: (VideoItem) -> Unit,
    onRetryComments: () -> Unit,
    onLoadMoreComments: () -> Unit
) {
    val listState = rememberScalingLazyListState()
    val resolved = snap.resolvedStream
    var descExpanded by remember(snap.currentUrl) { mutableStateOf(false) }
    var queueExpanded by remember(snap.currentUrl) { mutableStateOf(snap.isLocal) }

    // Reset InfoPage scroll back to top whenever the active track changes
    LaunchedEffect(snap.currentUrl) {
        if (!scrollToChapters) {
            runCatching { listState.scrollToItem(0, 0) }
        }
    }

    var currentPosSec by remember(snap.currentUrl) {
        mutableIntStateOf(((player?.currentPosition ?: 0L) / 1000L).toInt())
    }
    val hasChapters = resolved?.chapters?.isNotEmpty() == true
    LaunchedEffect(player, snap.currentUrl, hasChapters) {
        if (!hasChapters || player == null) return@LaunchedEffect
        while (isActive) {
            currentPosSec = (player.currentPosition.coerceAtLeast(0L) / 1000L).toInt()
            delay(1_000L)
        }
    }

    val statsParts = remember(resolved) {
        buildList {
            if (resolved != null) {
                if (resolved.viewCount >= 0) add("${FormatUtils.formatCompactCount(resolved.viewCount)} views")
                if (resolved.likeCount >= 0) add("\uD83D\uDC4D ${FormatUtils.formatCompactCount(resolved.likeCount)}")
                if (resolved.uploadDate.isNotBlank()) add(resolved.uploadDate)
            }
        }.joinToString(" \u2022 ")
    }

    LaunchedEffect(scrollToChapters, hasChapters) {
        if (scrollToChapters) {
            if (hasChapters) {
                val targetIdx = computeChaptersHeaderIndex(
                    hasStats = statsParts.isNotBlank(),
                    queueSize = snap.queue.size,
                    currentIndex = snap.currentIndex,
                    queueExpanded = queueExpanded,
                    showChannelCard = !snap.isLocal && snap.channel.isNotBlank(),
                    hasDescription = resolved?.description.orEmpty().isNotBlank()
                )
                runCatching { listState.scrollToItem(targetIdx, 0) }
            }
            onChaptersScrollConsumed()
        }
    }

    Scaffold(positionIndicator = { PositionIndicator(scalingLazyListState = listState) }) {
        ScalingLazyColumn(
            state = listState,
            rotaryScrollableBehavior = null,
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0F0F0F))
                .rotaryScrollable(
                    behavior = RotaryScrollableDefaults.behavior(listState),
                    focusRequester = focusReq
                )
        ) {
            item(key = "info_back_btn") {
                CompactChip(
                    onClick = onBackToVideo,
                    label = { Text("Back to Video") },
                    icon = { Icon(Icons.Rounded.KeyboardArrowUp, null, modifier = Modifier.size(16.dp)) },
                    colors = ChipDefaults.secondaryChipColors()
                )
            }

            item(key = "info_title") {
                Text(
                    text = snap.title,
                    style = MaterialTheme.typography.caption1.copy(fontWeight = FontWeight.Bold),
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
                )
            }

            if (statsParts.isNotBlank()) {
                item(key = "info_stats") {
                    Text(
                        text = statsParts,
                        style = MaterialTheme.typography.caption3,
                        color = Color(0xFFAAAAAA),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
                    )
                }
            }

            // Quick Playback Controls: Repeat One & Sleep Timer (compact badge + horizontal scroll for 192dp screens)
            item(key = "info_quick_toggles") {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CompactChip(
                        onClick = onToggleRepeat,
                        label = { Text(if (snap.repeatOne) "Repeat" else "Loop") },
                        icon = {
                            Icon(
                                imageVector = if (snap.repeatOne) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                contentDescription = "Repeat One",
                                modifier = Modifier.size(15.dp)
                            )
                        },
                        colors = if (snap.repeatOne) {
                            ChipDefaults.chipColors(backgroundColor = BrandRed)
                        } else {
                            ChipDefaults.secondaryChipColors()
                        }
                    )
                    val timerActive = snap.sleepTimerRemainingSec > 0L
                    CompactChip(
                        onClick = onCycleSleepTimer,
                        label = {
                            Text(
                                if (timerActive) FormatUtils.formatTimerBadge(snap.sleepTimerRemainingSec) else "Sleep"
                            )
                        },
                        icon = { Icon(Icons.Rounded.Bedtime, contentDescription = "Sleep Timer", modifier = Modifier.size(15.dp)) },
                        colors = if (timerActive) {
                            ChipDefaults.chipColors(backgroundColor = Color(0xFF283593))
                        } else {
                            ChipDefaults.secondaryChipColors()
                        }
                    )
                }
            }

            // Active Playback Queue (when playing a playlist, feed, channel, or offline queue)
            if (snap.queue.size > 1) {
                item(key = "queue_hdr") {
                    CompactChip(
                        onClick = { queueExpanded = !queueExpanded },
                        label = { Text("Queue (${snap.currentIndex + 1}/${snap.queue.size})") },
                        icon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, modifier = Modifier.size(15.dp)) },
                        colors = ChipDefaults.secondaryChipColors()
                    )
                }
                if (queueExpanded) {
                    val window = computeQueueWindow(snap.queue.size, snap.currentIndex)
                    val startIdx = window.first
                    val slice = if (window.isEmpty()) emptyList() else snap.queue.subList(window.first, window.last + 1)
                    items(
                        count = slice.size,
                        key = { i -> "q_${startIdx + i}_${slice[i].url}" }
                    ) { i ->
                        val absIdx = startIdx + i
                        val track = slice[i]
                        val isCurrent = absIdx == snap.currentIndex
                        Chip(
                            onClick = { if (!isCurrent) onJumpToQueueIndex(absIdx) },
                            label = {
                                Text(
                                    text = if (isCurrent) "\u25B6 ${track.title}" else "${absIdx + 1}. ${track.title}",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            secondaryLabel = track.channel.takeIf { it.isNotBlank() }?.let { ch ->
                                { Text(ch, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            },
                            colors = if (isCurrent) {
                                ChipDefaults.chipColors(backgroundColor = BrandRed)
                            } else {
                                ChipDefaults.secondaryChipColors()
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            // Channel Row + Subscribe Button (Online videos)
            if (!snap.isLocal && snap.channel.isNotBlank()) {
                item(key = "info_channel_card") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(SurfaceCard)
                            .padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = snap.uploaderUrl.isNotBlank(), onClick = onOpenChannel),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (snap.uploaderAvatarUrl.isNotBlank()) {
                                AsyncImage(
                                    model = snap.uploaderAvatarUrl,
                                    contentDescription = null,
                                    modifier = Modifier.size(28.dp).clip(CircleShape),
                                    contentScale = ContentScale.Crop
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = snap.channel,
                                    style = MaterialTheme.typography.caption2.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (snap.subscriberCount >= 0) {
                                    Text(
                                        text = "${FormatUtils.formatCompactCount(snap.subscriberCount)} subs",
                                        style = MaterialTheme.typography.caption3,
                                        color = Color.Gray
                                    )
                                }
                            }
                        }
                        if (snap.uploaderUrl.isNotBlank()) {
                            CompactChip(
                                onClick = onToggleSubscribe,
                                label = { Text(if (isSubscribed) "Subscribed \u2713" else "Subscribe") },
                                colors = if (isSubscribed) ChipDefaults.secondaryChipColors() else ChipDefaults.chipColors(backgroundColor = BrandRed)
                            )
                        }
                    }
                }
            }

            // Expandable Description
            val desc = resolved?.description.orEmpty()
            if (desc.isNotBlank()) {
                item(key = "info_desc") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF18181A))
                            .clickable { descExpanded = !descExpanded }
                            .padding(8.dp)
                    ) {
                        Text(
                            text = if (descExpanded) desc.take(3000) else desc.take(260),
                            style = MaterialTheme.typography.caption3,
                            color = Color.LightGray,
                            maxLines = if (descExpanded) 80 else 4,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (desc.length > 160) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = if (descExpanded) "Show less" else "Read more\u2026",
                                style = MaterialTheme.typography.caption3,
                                color = Color(0xFF81D4FA)
                            )
                        }
                    }
                }
            }

            // Video Chapters (with active chapter highlight & clean 0:00 formatting)
            val chapters = resolved?.chapters.orEmpty()
            if (chapters.isNotEmpty()) {
                val activeChapterIdx = chapters.indexOfLast { it.startSeconds <= currentPosSec }
                item(key = "chapters_hdr") {
                    Text(
                        text = "\uD83D\uDCD1 Chapters (${chapters.size})",
                        style = MaterialTheme.typography.caption1,
                        color = Color.White,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                    )
                }
                items(
                    count = chapters.size,
                    key = { idx -> "chap_${chapters[idx].startSeconds}_$idx" }
                ) { idx ->
                    val ch = chapters[idx]
                    val isCurrentChapter = idx == activeChapterIdx
                    Chip(
                        onClick = { onSeekToChapter(ch.startSeconds) },
                        label = {
                            Text(
                                text = if (isCurrentChapter) "\u25B6 ${ch.title}" else ch.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        secondaryLabel = {
                            Text(
                                text = FormatUtils.formatTimestamp(ch.startSeconds.toLong()),
                                color = if (isCurrentChapter) Color.White else Color(0xFF81D4FA)
                            )
                        },
                        colors = if (isCurrentChapter) {
                            ChipDefaults.chipColors(backgroundColor = Color(0xFF2B2D36))
                        } else {
                            ChipDefaults.secondaryChipColors()
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Related / Up Next Videos
            val related = resolved?.relatedVideos.orEmpty()
            if (!snap.isLocal && related.isNotEmpty()) {
                item(key = "related_hdr") {
                    Text(
                        text = "\u25B6 Up Next",
                        style = MaterialTheme.typography.caption1,
                        color = Color.White,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                    )
                }
                items(
                    count = related.size.coerceAtMost(8),
                    key = { idx -> "rel_${idx}_${related[idx].videoUrl}" }
                ) { idx ->
                    val rv = related[idx]
                    VideoCard(video = rv) {
                        onPlayRelated(rv)
                    }
                }
            }

            // Comments (Online only; suppress infinite spinner when initial stream load errored)
            if (!snap.isLocal && (snap.errorMsg == null || commentsState == CommentsUiState.LOADED)) {
                item(key = "comments_hdr") {
                    Text(
                        text = "\uD83D\uDCAC Comments (${comments.size})",
                        style = MaterialTheme.typography.caption1,
                        color = Color.White,
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                    )
                }

                when {
                    commentsState == CommentsUiState.LOADING || commentsState == CommentsUiState.IDLE -> {
                        item(key = "comments_loading") {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator(
                                    indicatorColor = BrandRed,
                                    trackColor = Color.DarkGray,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                    commentsState == CommentsUiState.DISABLED -> {
                        item(key = "comments_disabled") {
                            Text(
                                text = "Comments are turned off",
                                color = Color.Gray,
                                style = MaterialTheme.typography.caption3,
                                modifier = Modifier.padding(horizontal = 10.dp)
                            )
                        }
                    }
                    commentsState == CommentsUiState.ERROR -> {
                        item(key = "comments_error") {
                            CompactChip(
                                onClick = onRetryComments,
                                label = { Text("Retry Comments") },
                                colors = ChipDefaults.secondaryChipColors()
                            )
                        }
                    }
                    comments.isEmpty() -> {
                        item(key = "comments_empty") {
                            Text(
                                text = "No comments yet",
                                color = Color.Gray,
                                style = MaterialTheme.typography.caption3,
                                modifier = Modifier.padding(horizontal = 10.dp)
                            )
                        }
                    }
                    else -> {
                        items(
                            count = comments.size,
                            key = { i -> "cmt_${i}_${comments[i].id}" }
                        ) { i ->
                            val c = comments[i]
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF18181A))
                                    .padding(8.dp)
                            ) {
                                val badges = buildString {
                                    if (c.isPinned) append("\uD83D\uDCCC ")
                                    append(c.author)
                                    if (c.isHearted) append(" \u2764\uFE0F")
                                }
                                Text(badges, style = MaterialTheme.typography.caption2, color = Color(0xFF81D4FA), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(2.dp))
                                Text(c.text.take(400), style = MaterialTheme.typography.caption3, color = Color.White, maxLines = 8, overflow = TextOverflow.Ellipsis)
                                val footer = listOfNotNull(
                                    c.likesText.takeIf { it.isNotBlank() }?.let { "\uD83D\uDC4D $it" },
                                    c.date.takeIf { it.isNotBlank() }
                                ).joinToString("  \u2022  ")
                                if (footer.isNotBlank()) {
                                    Spacer(Modifier.height(2.dp))
                                    Text(footer, style = MaterialTheme.typography.caption3.copy(fontSize = 9.sp), color = Color.Gray)
                                }
                            }
                        }

                        if (hasMoreComments) {
                            item(key = "comments_more_btn") {
                                CompactChip(
                                    onClick = onLoadMoreComments,
                                    label = { Text(if (isLoadingMoreComments) "Loading\u2026" else "More Comments") },
                                    colors = ChipDefaults.secondaryChipColors()
                                )
                            }
                        }
                    }
                }
            }

            item(key = "info_bottom_spacer") { Spacer(Modifier.height(22.dp)) }
        }
    }
}
