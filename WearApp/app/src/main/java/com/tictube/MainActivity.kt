package com.tictube

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.wear.compose.material.MaterialTheme

data class ChannelDeepLink(val url: String, val name: String, val nonce: Long = System.currentTimeMillis())

class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_OPEN_CHANNEL_URL = "extra_open_channel_url"
        const val EXTRA_OPEN_CHANNEL_NAME = "extra_open_channel_name"

        fun createOpenChannelIntent(ctx: Context, channelUrl: String, channelName: String): Intent =
            Intent(ctx, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_OPEN_CHANNEL_URL, channelUrl)
                putExtra(EXTRA_OPEN_CHANNEL_NAME, channelName)
            }
    }

    private var pendingChannelLink by mutableStateOf<ChannelDeepLink?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            extractChannelLink(intent)
        }
        setContent {
            TicTubeWearApp(
                channelDeepLink = pendingChannelLink,
                onDeepLinkConsumed = { pendingChannelLink = null }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractChannelLink(intent)
    }

    private fun extractChannelLink(intent: Intent?) {
        val url = intent?.getStringExtra(EXTRA_OPEN_CHANNEL_URL).orEmpty()
        if (url.isNotBlank()) {
            val name = intent?.getStringExtra(EXTRA_OPEN_CHANNEL_NAME).orEmpty().ifBlank { "Channel" }
            pendingChannelLink = ChannelDeepLink(url, name)
            intent?.removeExtra(EXTRA_OPEN_CHANNEL_URL)
            intent?.removeExtra(EXTRA_OPEN_CHANNEL_NAME)
        }
    }
}

@Composable
fun TicTubeWearApp(
    channelDeepLink: ChannelDeepLink? = null,
    onDeepLinkConsumed: () -> Unit = {}
) {
    MaterialTheme {
        MainScreen(
            channelDeepLink = channelDeepLink,
            onDeepLinkConsumed = onDeepLinkConsumed
        )
    }
}
