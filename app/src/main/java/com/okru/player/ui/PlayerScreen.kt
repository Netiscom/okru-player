package com.okru.player.ui

import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.ui.PlayerView
import com.okru.player.data.OkRuExtractor
import com.okru.player.data.VideoMetadata
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    metadata: VideoMetadata,
    videoId: String,
    onBack: () -> Unit
) {
    val context = LocalContext.current

    val qualities = remember(metadata) { metadata.qualityLabels }
    val initialUrl = metadata.bestVideoUrl ?: ""
    val title = metadata.movie?.title ?: "Video"

    var selectedUrl by remember { mutableStateOf(initialUrl) }
    var selectedIsHls by remember { mutableStateOf(metadata.isHls) }
    var currentQualityIndex by remember {
        mutableStateOf(qualities.indexOfFirst { it.second == initialUrl }.coerceAtLeast(0))
    }

    var isPlaying by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var showControls by remember { mutableStateOf(true) }
    var isLoading by remember { mutableStateOf(true) }
    var hasError by remember { mutableStateOf<String?>(null) }
    var focusedButton by remember { mutableStateOf<String?>("play") }
    var controlsResetKey by remember { mutableIntStateOf(0) }
    var errorRetryCount by remember { mutableIntStateOf(0) }

    val focusRequester = remember { FocusRequester() }
    val buttonOrder = listOf("rewind", "play", "forward", "quality")
    val coroutineScope = rememberCoroutineScope()
    val extractor = remember { OkRuExtractor() }

    val httpHeaders: Map<String, String> = mapOf(
        "Referer" to "https://ok.ru/",
        "Origin" to "https://ok.ru",
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"
    )

    val httpDataSourceFactory: DefaultHttpDataSource.Factory = DefaultHttpDataSource.Factory()
        .setDefaultRequestProperties(httpHeaders)
        .setConnectTimeoutMs(15000)
        .setReadTimeoutMs(15000)

    val player = remember {
        ExoPlayer.Builder(context)
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        Log.d("PlayerScreen", "Playback state: $playbackState")
                        when (playbackState) {
                            Player.STATE_READY -> {
                                isLoading = false
                                duration = this@apply.duration
                                errorRetryCount = 0
                            }
                            Player.STATE_ENDED -> {
                                isPlaying = false
                            }
                            Player.STATE_BUFFERING -> {
                                isLoading = true
                            }
                        }
                    }

                    override fun onIsPlayingChanged(playing: Boolean) {
                        Log.d("PlayerScreen", "isPlaying: $playing")
                        isPlaying = playing
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        Log.e("PlayerScreen", "Player error: ${error.message}", error)
                        isLoading = false
                        // ok.ru's CDN is flaky: retry with a fresh extraction (which may
                        // point to a different CDN host) before giving up
                        if (errorRetryCount < 2) {
                            errorRetryCount++
                            val attempt = errorRetryCount
                            coroutineScope.launch {
                                hasError = null
                                isLoading = true
                                delay(2000L * attempt)
                                try {
                                    val fresh = extractor.extract(videoId)
                                    val newUrl = fresh.bestVideoUrl
                                    if (newUrl != null && newUrl != selectedUrl) {
                                        Log.d("PlayerScreen", "Retry ${attempt}: new URL from re-extraction")
                                        selectedUrl = newUrl
                                        selectedIsHls = fresh.isHls
                                        hasError = null
                                    } else {
                                        Log.d("PlayerScreen", "Retry ${attempt}: reloading same URL")
                                        hasError = null
                                        this@apply.prepare()
                                        this@apply.playWhenReady = true
                                    }
                                } catch (e: Exception) {
                                    Log.e("PlayerScreen", "Retry ${attempt}: re-extraction failed", e)
                                    hasError = null
                                    this@apply.prepare()
                                    this@apply.playWhenReady = true
                                }
                            }
                        } else {
                            hasError = error.message ?: "Error de reproducción"
                        }
                    }
                })
            }
    }

    val playerView = remember {
        PlayerView(context).apply {
            this.player = player
            useController = false
            keepScreenOn = true
            // Don't let the underlying View steal focus, or Compose key handling breaks
            isFocusable = false
            isFocusableInTouchMode = false
        }
    }

    LaunchedEffect(selectedUrl) {
        try {
            Log.d("PlayerScreen", "Playing URL: $selectedUrl (isHls=$selectedIsHls)")
            val mediaSource: MediaSource = if (selectedIsHls) {
                HlsMediaSource.Factory(httpDataSourceFactory)
                    .createMediaSource(MediaItem.fromUri(selectedUrl))
            } else {
                ProgressiveMediaSource.Factory(httpDataSourceFactory)
                    .createMediaSource(MediaItem.fromUri(selectedUrl))
            }

            // resetPosition = false keeps the current position when switching quality
            player.setMediaSource(mediaSource, false)
            player.prepare()
            player.playWhenReady = true
        } catch (e: Exception) {
            Log.e("PlayerScreen", "Error preparing video", e)
            hasError = e.message ?: "Error al preparar el video"
            isLoading = false
        }
    }

    LaunchedEffect(isPlaying) {
        while (isPlaying) {
            position = player.currentPosition
            delay(250)
        }
    }

    // Auto-hide controls after 4s of playback without interaction
    LaunchedEffect(showControls, controlsResetKey, isPlaying) {
        if (showControls && isPlaying) {
            delay(4000)
            showControls = false
            focusedButton = null
        }
    }

    // The root box keeps focus at all times and handles every remote key; the buttons
    // are navigated manually through the focusedButton state (no Compose focus on them).
    LaunchedEffect(Unit) {
        delay(150)
        try { focusRequester.requestFocus() } catch (_: Exception) {}
    }

    fun revealControls() {
        showControls = true
        focusedButton = "play"
    }

    fun moveFocus(delta: Int) {
        if (focusedButton == null) focusedButton = "play"
        val idx = buttonOrder.indexOf(focusedButton)
        focusedButton = buttonOrder[(idx + delta).coerceIn(0, buttonOrder.size - 1)]
        controlsResetKey++
    }

    fun cycleQuality() {
        if (qualities.isEmpty()) return
        val next = (currentQualityIndex + 1) % qualities.size
        currentQualityIndex = next
        val (_, url) = qualities[next]
        selectedUrl = url
        selectedIsHls = false
        hasError = null
        controlsResetKey++
    }

    fun seekBy(deltaMs: Long) {
        val pos = player.currentPosition
        val target = if (deltaMs < 0) {
            maxOf(0, pos + deltaMs)
        } else {
            minOf(if (player.duration > 0) player.duration else pos, pos + deltaMs)
        }
        player.seekTo(target)
        position = player.currentPosition
        controlsResetKey++
    }

    fun activateFocusedButton() {
        controlsResetKey++
        when (focusedButton) {
            "rewind" -> seekBy(-10000)
            "forward" -> seekBy(10000)
            "quality" -> cycleQuality()
            else -> player.playWhenReady = !player.isPlaying
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            player.release()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focusRequester)
            .focusable()
            .onKeyEvent { keyEvent ->
                if (keyEvent.type == KeyEventType.KeyDown) {
                    when (keyEvent.key) {
                        Key.Back, Key.Escape -> {
                            if (showControls) {
                                showControls = false
                                focusedButton = null
                            } else {
                                onBack()
                            }
                            true
                        }
                        Key.DirectionCenter, Key.Enter -> {
                            if (!showControls) {
                                revealControls()
                            } else {
                                activateFocusedButton()
                            }
                            true
                        }
                        Key.DirectionLeft -> {
                            if (!showControls) revealControls() else moveFocus(-1)
                            true
                        }
                        Key.DirectionRight -> {
                            if (!showControls) revealControls() else moveFocus(1)
                            true
                        }
                        Key.DirectionUp, Key.DirectionDown -> {
                            if (!showControls) revealControls() else controlsResetKey++
                            true
                        }
                        else -> false
                    }
                } else false
            }
    ) {
        AndroidView(
            factory = { playerView },
            modifier = Modifier.fillMaxSize()
        )

        AnimatedVisibility(
            visible = showControls,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Black.copy(alpha = 0.8f),
                                    Color.Transparent
                                )
                            )
                        )
                        .align(Alignment.TopCenter)
                ) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(24.dp)
                    ) {
                        val qualityLabel = qualities.getOrNull(currentQualityIndex)?.first
                        Text(
                            text = title,
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = formatTime(position) + " / " + formatTime(duration) +
                                (if (qualityLabel != null) " · " + qualityLabel else ""),
                            color = Color(0xFFBBBBBB),
                            fontSize = 14.sp
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(180.dp)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color.Black.copy(alpha = 0.9f)
                                )
                            )
                        )
                        .align(Alignment.BottomCenter)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 24.dp, vertical = 16.dp)
                    ) {
                        LinearProgressIndicator(
                            progress = {
                                if (duration > 0) (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f) else 0f
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp),
                            color = Color(0xFFBB86FC),
                            trackColor = Color(0xFF444444),
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ControlButton(
                                icon = Icons.Default.Replay10,
                                label = "-10s",
                                isFocused = focusedButton == "rewind"
                            )

                            Spacer(modifier = Modifier.width(24.dp))

                            ControlButton(
                                icon = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                label = if (isPlaying) "Pause" else "Play",
                                isFocused = focusedButton == "play",
                                isMain = true
                            )

                            Spacer(modifier = Modifier.width(24.dp))

                            ControlButton(
                                icon = Icons.Default.Forward10,
                                label = "+10s",
                                isFocused = focusedButton == "forward"
                            )

                            Spacer(modifier = Modifier.width(24.dp))

                            ControlButton(
                                icon = Icons.Filled.HighQuality,
                                label = "Calidad",
                                isFocused = focusedButton == "quality"
                            )
                        }
                    }
                }

                if (isLoading) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(
                                color = Color(0xFFBB86FC),
                                modifier = Modifier.size(48.dp),
                                strokeWidth = 3.dp
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                            Text(
                                text = "Cargando video…",
                                color = Color(0xFF999999),
                                fontSize = 14.sp
                            )
                        }
                    }
                }

                if (hasError != null) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = "Error",
                                color = Color(0xFFCF6679),
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = hasError ?: "",
                                color = Color(0xFF999999),
                                fontSize = 14.sp
                            )
                            Spacer(modifier = Modifier.height(24.dp))
                            Text(
                                text = "Presiona Back para volver",
                                color = Color(0xFF666666),
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(24.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = null,
                            tint = Color(0xFF666666),
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Back",
                            color = Color(0xFF666666),
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ControlButton(
    icon: ImageVector,
    label: String,
    isFocused: Boolean,
    isMain: Boolean = false
) {
    val size = if (isMain) 64.dp else 48.dp
    val iconSize = if (isMain) 36.dp else 24.dp
    val bgColor = when {
        isMain && isFocused -> Color(0xFFBB86FC)
        isFocused -> Color(0xFFBB86FC).copy(alpha = 0.2f)
        isMain -> Color(0xFF333333)
        else -> Color(0xFF222222)
    }
    val iconColor = when {
        isMain && isFocused -> Color.Black
        isMain -> Color.White
        isFocused -> Color(0xFFBB86FC)
        else -> Color(0xFF999999)
    }

    Box(
        modifier = Modifier
            .size(size)
            .background(bgColor, RoundedCornerShape(if (isMain) 32.dp else 24.dp)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = iconColor,
            modifier = Modifier.size(iconSize)
        )
    }
}

private fun formatTime(ms: Long): String {
    if (ms < 0) return "0:00"
    val totalSeconds = TimeUnit.MILLISECONDS.toSeconds(ms)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format("%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format("%d:%02d", minutes, seconds)
    }
}
