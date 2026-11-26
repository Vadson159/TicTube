package com.tictube

import androidx.compose.runtime.Immutable

enum class ItemType { VIDEO, PLAYLIST, CHANNEL }

enum class PlaybackContext {
    SINGLE,
    FEED,
    CHANNEL,
    PLAYLIST,
    SHORTS,
    FAVORITES,
    HISTORY,
    DOWNLOADS
}

@Immutable
data class VideoItem(
    val id: String,
    val title: String,
    val channel: String,
    val durationText: String,
    val thumbnailUrl: String = "",
    val videoUrl: String = "",
    val type: ItemType = ItemType.VIDEO,
    val isLive: Boolean = false,
    val durationSec: Long = 0L,
    val isShort: Boolean = false,
    val uploaderUrl: String = ""
) {
    fun effectiveIsShort(): Boolean {
        if (type != ItemType.VIDEO || isLive) return false
        if (isShort || videoUrl.contains("/shorts/", ignoreCase = true)) return true
        if (durationSec in 1..62) return true
        if (durationSec > 62) return false
        val parts = durationText.split(":")
        val parsedSec = when (parts.size) {
            2 -> (parts[0].toLongOrNull() ?: return false) * 60L + (parts[1].toLongOrNull() ?: return false)
            3 -> (parts[0].toLongOrNull() ?: return false) * 3600L +
                (parts[1].toLongOrNull() ?: return false) * 60L +
                (parts[2].toLongOrNull() ?: return false)
            else -> return false
        }
        return parsedSec in 1..62
    }
}
