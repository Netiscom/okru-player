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
import com.okru.player.ui.DetailScreen
import com.okru.player.ui.PlayerScreen
import com.okru.player.ui.SearchScreen
import com.okru.player.ui.SearchScreenState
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
    data object Search : Screen()
    data class Detail(val videoId: String) : Screen()
    data class Player(val metadata: VideoMetadata, val videoId: String) : Screen()
}

@Composable
fun OkRuPlayerNavHost() {
    var currentScreen by remember { mutableStateOf<Screen>(Screen.Search) }
    // Estado de búsqueda vivido aquí (fuera de SearchScreen) para que no se pierda
    // al navegar a Detail/Player y volver atrás.
    val searchState = remember { SearchScreenState() }

    when (val screen = currentScreen) {
        is Screen.Search -> {
            SearchScreen(
                state = searchState,
                onOpenResult = { result ->
                    currentScreen = Screen.Detail(result.id)
                }
            )
        }
        is Screen.Detail -> {
            DetailScreen(
                videoId = screen.videoId,
                onPlay = { metadata, videoId ->
                    currentScreen = Screen.Player(metadata, videoId)
                },
                onBack = {
                    currentScreen = Screen.Search
                }
            )
        }
        is Screen.Player -> {
            PlayerScreen(
                metadata = screen.metadata,
                videoId = screen.videoId,
                onBack = {
                    currentScreen = Screen.Detail(screen.videoId)
                }
            )
        }
    }
}
