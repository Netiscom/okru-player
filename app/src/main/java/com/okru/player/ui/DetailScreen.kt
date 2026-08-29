package com.okru.player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.okru.player.data.OkRuExtractor
import com.okru.player.data.VideoMetadata
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

@Composable
fun DetailScreen(
    videoId: String,
    onPlay: (metadata: VideoMetadata, videoId: String) -> Unit,
    onBack: () -> Unit
) {
    var metadata by remember { mutableStateOf<VideoMetadata?>(null) }
    var isLoading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var playButtonFocused by remember { mutableStateOf(false) }

    val focusRequester = remember { FocusRequester() }

    BackHandler { onBack() }

    LaunchedEffect(videoId) {
        isLoading = true
        error = null
        metadata = null
        try {
            val extractor = OkRuExtractor()
            metadata = extractor.extract(videoId)
        } catch (e: Exception) {
            error = e.message ?: "Error desconocido"
        } finally {
            isLoading = false
        }
    }

    LaunchedEffect(isLoading) {
        if (!isLoading && error == null) {
            launch { focusRequester.requestFocus() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.3f),
                            Color.Black.copy(alpha = 0.9f)
                        )
                    )
                )
                .padding(48.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.Start
        ) {
            Text(
                text = "OK.RU PLAYER",
                color = Color(0xFFBB86FC),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 4.sp
            )

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = metadata?.movie?.title ?: if (isLoading) "Cargando…" else "Video",
                color = Color.White,
                fontSize = 48.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2
            )

            if (metadata?.movie?.duration != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "Duración: " + formatDuration(metadata!!.movie!!.duration!!),
                    color = Color(0xFFBBBBBB),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Light
                )
            }

            Spacer(modifier = Modifier.height(24.dp))

            if (isLoading) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        color = Color(0xFFBB86FC),
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "Cargando información del video…",
                        color = Color(0xFF999999),
                        fontSize = 16.sp
                    )
                }
            } else if (error != null) {
                Text(
                    text = "Error: $error",
                    color = Color(0xFFCF6679),
                    fontSize = 16.sp
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Presiona Back para volver",
                    color = Color(0xFF666666),
                    fontSize = 12.sp
                )
            } else {
                val qualityText = metadata?.let { m ->
                    val qualities = m.qualityLabels.map { it.first }
                    if (qualities.isNotEmpty()) "Calidades: ${qualities.joinToString(", ")}" else ""
                } ?: ""

                if (qualityText.isNotEmpty()) {
                    Text(
                        text = qualityText,
                        color = Color(0xFF888888),
                        fontSize = 13.sp
                    )
                }

                Spacer(modifier = Modifier.height(32.dp))

                val borderColor = if (playButtonFocused) Color(0xFFBB86FC) else Color(0xFF444444)
                val bgColor = if (playButtonFocused) Color(0xFFBB86FC).copy(alpha = 0.15f) else Color(0xFF222222)

                Row(
                    modifier = Modifier
                        .focusRequester(focusRequester)
                        .onFocusChanged { playButtonFocused = it.isFocused }
                        .focusable()
                        .onKeyEvent { keyEvent ->
                            if (keyEvent.type == KeyEventType.KeyUp &&
                                (keyEvent.key == Key.Enter || keyEvent.key == Key.DirectionCenter)
                            ) {
                                metadata?.let { m ->
                                    if (m.bestVideoUrl != null) {
                                        onPlay(m, videoId)
                                    }
                                }
                                true
                            } else false
                        }
                        .clip(RoundedCornerShape(12.dp))
                        .border(2.dp, borderColor, RoundedCornerShape(12.dp))
                        .background(bgColor)
                        .padding(horizontal = 32.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Reproducir",
                        tint = if (playButtonFocused) Color(0xFFBB86FC) else Color.White,
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "REPRODUCIR",
                        color = if (playButtonFocused) Color(0xFFBB86FC) else Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(24.dp)
        ) {
            Text(
                text = "Select: Reproducir  •  Back: Volver",
                color = Color(0xFF555555),
                fontSize = 12.sp
            )
        }
    }
}

private fun formatDuration(totalSeconds: Int): String {
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    return if (hours > 0) "${hours}h ${minutes}m" else "${minutes} min"
}
