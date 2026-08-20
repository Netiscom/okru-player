package com.okru.player

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.okru.player.data.VideoMetadata
import com.okru.player.ui.HomeScreen
import com.okru.player.ui.PlayerScreen
import com.okru.player.ui.theme.OkRuPlayerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            OkRuPlayerTheme {
                OkRuPlayerNavHost()
            }
        }
    }
}

sealed class Screen {
    data object Home : Screen()
    data class Player(val metadata: VideoMetadata, val videoId: String) : Screen()
}

@Composable
fun OkRuPlayerNavHost() {
    var currentScreen by remember { mutableStateOf<Screen>(Screen.Home) }

    when (val screen = currentScreen) {
        is Screen.Home -> {
            HomeScreen(
                onPlay = { metadata, videoId ->
                    currentScreen = Screen.Player(metadata, videoId)
                }
            )
        }
        is Screen.Player -> {
            PlayerScreen(
                metadata = screen.metadata,
                videoId = screen.videoId,
                onBack = {
                    currentScreen = Screen.Home
                }
            )
        }
    }
}
