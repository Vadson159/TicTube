package com.tictube

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FileDownloadDone
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import coil.compose.AsyncImage

internal val BrandRed = Color(0xFFE50914)
internal val SurfaceCard = Color(0xFF1C1C1E)
internal val SurfaceElevated = Color(0xFF28282C)

internal fun fmtSpeed(s: Float): String =
    if (s == s.toInt().toFloat()) "${s.toInt()}x" else "${s}x"

@Composable
fun VideoCard(
    video: VideoItem,
    watchProgress: Float = 0f,
    isBookmarked: Boolean = false,
    isDownloaded: Boolean = false,
    onToggleBookmark: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(SurfaceCard)
            .clickable(onClick = onClick)
            .padding(6.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(78.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF121212))
        ) {
            if (video.thumbnailUrl.isNotBlank()) {
                AsyncImage(
                    model = video.thumbnailUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            if (isDownloaded && video.type == ItemType.VIDEO) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.7f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FileDownloadDone,
                        contentDescription = "Offline available",
                        tint = Color(0xFF69F0AE),
                        modifier = Modifier.size(13.dp)
                    )
                }
            }

            if (onToggleBookmark != null && video.type == ItemType.VIDEO) {
                // Generous 32dp touch target with crisp 24dp visual circle
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(32.dp)
                        .clickable(onClick = onToggleBookmark),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.65f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                            contentDescription = "Bookmark",
                            tint = if (isBookmarked) Color(0xFFFFD54F) else Color.White,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            val badgeText = when {
                video.isLive -> "LIVE"
                video.durationText.isNotBlank() -> video.durationText
                else -> ""
            }
            if (badgeText.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .background(
                            color = if (video.isLive) BrandRed else Color.Black.copy(alpha = 0.82f),
                            shape = RoundedCornerShape(4.dp)
                        )
                ) {
                    Text(
                        text = badgeText,
                        color = Color.White,
                        style = MaterialTheme.typography.caption3,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }

            if (watchProgress > 0.02f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.White.copy(alpha = 0.25f))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(watchProgress.coerceIn(0f, 1f))
                            .height(3.dp)
                            .background(BrandRed)
                    )
                }
            }
        }

        Spacer(Modifier.height(5.dp))
        Text(
            text = video.title,
            style = MaterialTheme.typography.caption2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            color = Color.White
        )
        if (video.channel.isNotBlank()) {
            Text(
                text = video.channel,
                style = MaterialTheme.typography.caption3,
                color = Color(0xFFAAAAAA),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun ChannelCard(
    channel: VideoItem,
    isSubscribed: Boolean,
    onToggleSubscribe: () -> Unit,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(SurfaceCard)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(SurfaceElevated),
            contentAlignment = Alignment.Center
        ) {
            if (channel.thumbnailUrl.isNotBlank()) {
                AsyncImage(
                    model = channel.thumbnailUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Person,
                    contentDescription = null,
                    tint = Color.LightGray,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = channel.title,
                style = MaterialTheme.typography.caption2.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = channel.channel.ifBlank { "Channel" },
                style = MaterialTheme.typography.caption3,
                color = Color(0xFFAAAAAA),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Button(
            onClick = onToggleSubscribe,
            modifier = Modifier.size(32.dp),
            colors = ButtonDefaults.buttonColors(
                backgroundColor = if (isSubscribed) SurfaceElevated else BrandRed
            )
        ) {
            Icon(
                imageVector = if (isSubscribed) Icons.Rounded.Check else Icons.Rounded.PersonAdd,
                contentDescription = if (isSubscribed) "Subscribed" else "Subscribe",
                tint = if (isSubscribed) Color(0xFF69F0AE) else Color.White,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
internal fun QuickNavButton(
    icon: ImageVector,
    label: String,
    tint: Color = Color.White,
    bgColor: Color = SurfaceElevated,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.width(50.dp)
    ) {
        Button(
            onClick = onClick,
            modifier = Modifier.size(38.dp),
            colors = ButtonDefaults.buttonColors(backgroundColor = bgColor)
        ) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.caption3.copy(fontSize = 9.sp),
            color = Color(0xFFCCCCCC),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun NowPlayingCard(
    playbackSnap: PlaybackSnapshot,
    onOpenPlayer: () -> Unit,
    onPrimaryAction: () -> Unit,
    onStop: () -> Unit
) {
    val hasError = playbackSnap.errorMsg != null
    val statusText = buildString {
        when {
            playbackSnap.isLoading -> append("Loading\u2026")
            hasError -> append("Playback error")
            playbackSnap.isBuffering -> append("Buffering\u2026")
            playbackSnap.isPlaying -> {
                append("Playing")
                if (playbackSnap.qualityLabel.isNotBlank()) {
                    append(" \u2022 ${playbackSnap.qualityLabel}")
                }
            }
            else -> append("Paused")
        }
        if (playbackSnap.sleepTimerRemainingSec > 0L) {
            append(" \u2022 \uD83C\uDF19 ${FormatUtils.formatTimerBadge(playbackSnap.sleepTimerRemainingSec)}")
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF202228))
            .clickable(onClick = onOpenPlayer)
            .padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Button(
            onClick = onPrimaryAction,
            modifier = Modifier.size(30.dp),
            colors = ButtonDefaults.buttonColors(backgroundColor = BrandRed)
        ) {
            if (playbackSnap.isLoading) {
                CircularProgressIndicator(
                    indicatorColor = Color.White,
                    trackColor = Color.White.copy(alpha = 0.25f),
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(16.dp)
                )
            } else {
                Icon(
                    imageVector = when {
                        hasError -> Icons.Rounded.Refresh
                        playbackSnap.isPlaying -> Icons.Rounded.Pause
                        else -> Icons.Rounded.PlayArrow
                    },
                    contentDescription = if (hasError) "Retry" else "Play/Pause",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = playbackSnap.title.ifBlank { "Now Playing" },
                style = MaterialTheme.typography.caption2,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.caption3,
                color = if (hasError) Color(0xFFFF8A80) else Color(0xFF69F0AE),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .clickable(onClick = onStop),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Stop",
                tint = Color.LightGray,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}
