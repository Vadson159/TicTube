package com.tictube

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.wear.compose.material.MaterialTheme

class PlayerActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawableResource(android.R.color.transparent)
        if (savedInstanceState == null) {
            handleIncomingIntent(intent)
        }
        setContent {
            MaterialTheme {
                PlayerScreen(onExit = { finish() })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent) {
        val fromNotif = intent.getBooleanExtra(EXTRA_FROM_NOTIFICATION, false)
        if (fromNotif) return

        // Handle external YouTube deep links (e.g. tapping a YouTube link in a watch notification)
        if (intent.action == Intent.ACTION_VIEW) {
            val deepUrl = intent.dataString.orEmpty().trim()
            if (FormatUtils.isValidYouTubeVideoUrl(deepUrl)) {
                val ctxType = if (deepUrl.contains("/shorts/", ignoreCase = true)) {
                    PlaybackContext.SHORTS
                } else {
                    PlaybackContext.SINGLE
                }
                PlaybackService.playSingle(this, deepUrl, "", "", "", ctxType)
            } else {
                Toast.makeText(this, "Unsupported YouTube link", Toast.LENGTH_SHORT).show()
                if (!PlaybackService.snapshot.value.hasMedia) {
                    finish()
                }
            }
            return
        }

        val plUrls = intent.getStringArrayListExtra(EXTRA_PL_URLS)
        val plTitles = intent.getStringArrayListExtra(EXTRA_PL_TITLES)
        val startIdx = intent.getIntExtra(EXTRA_START_IDX, 0)
        val ctxEnum = runCatching {
            PlaybackContext.valueOf(intent.getStringExtra(EXTRA_PLAYBACK_CONTEXT).orEmpty())
        }.getOrElse {
            if (!plUrls.isNullOrEmpty()) PlaybackContext.PLAYLIST else PlaybackContext.SINGLE
        }

        if (!plUrls.isNullOrEmpty()) {
            val tracks = plUrls.mapIndexed { idx, u ->
                QueueTrack(
                    url = u,
                    title = plTitles?.getOrNull(idx).orEmpty()
                )
            }
            PlaybackService.playQueue(this, tracks, startIdx, ctxEnum)
        } else {
            val url = intent.getStringExtra(EXTRA_VIDEO_URL).orEmpty()
            if (url.isNotBlank()) {
                val title = intent.getStringExtra(EXTRA_VIDEO_TITLE).orEmpty()
                val channel = intent.getStringExtra(EXTRA_VIDEO_CHANNEL).orEmpty()
                val thumb = intent.getStringExtra(EXTRA_VIDEO_THUMB).orEmpty()
                PlaybackService.playSingle(this, url, title, channel, thumb, ctxEnum)
            }
        }
    }

    companion object {
        const val EXTRA_FROM_NOTIFICATION = "from_notification"
        const val EXTRA_VIDEO_URL = "extra_video_url"
        const val EXTRA_VIDEO_TITLE = "extra_video_title"
        const val EXTRA_VIDEO_CHANNEL = "extra_video_channel"
        const val EXTRA_VIDEO_THUMB = "extra_video_thumb"
        const val EXTRA_PL_URLS = "extra_pl_urls"
        const val EXTRA_PL_TITLES = "extra_pl_titles"
        const val EXTRA_START_IDX = "extra_start_idx"
        const val EXTRA_PLAYBACK_CONTEXT = "extra_playback_context"

        fun newResumeIntent(ctx: Context): Intent =
            Intent(ctx, PlayerActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_FROM_NOTIFICATION, true)
            }

        fun newIntent(
            ctx: Context,
            url: String,
            title: String,
            context: PlaybackContext = PlaybackContext.SINGLE,
            channel: String = "",
            thumbnailUrl: String = ""
        ): Intent = Intent(ctx, PlayerActivity::class.java).apply {
            putExtra(EXTRA_VIDEO_URL, url)
            putExtra(EXTRA_VIDEO_TITLE, title)
            putExtra(EXTRA_VIDEO_CHANNEL, channel)
            putExtra(EXTRA_VIDEO_THUMB, thumbnailUrl)
            putExtra(EXTRA_PLAYBACK_CONTEXT, context.name)
        }

        fun newQueueIntent(
            ctx: Context,
            urls: ArrayList<String>,
            titles: ArrayList<String>,
            startIdx: Int,
            context: PlaybackContext
        ): Intent = Intent(ctx, PlayerActivity::class.java).apply {
            putStringArrayListExtra(EXTRA_PL_URLS, urls)
            putStringArrayListExtra(EXTRA_PL_TITLES, titles)
            putExtra(EXTRA_START_IDX, startIdx)
            putExtra(EXTRA_PLAYBACK_CONTEXT, context.name)
        }
    }
}
