package com.okru.player.ui

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.okru.player.data.OkRuExtractor
import com.okru.player.data.SearchChannel
import com.okru.player.data.SearchResult
import kotlinx.coroutines.launch

private sealed interface KeyCap {
    data class Ch(val ch: String) : KeyCap
    data object Space : KeyCap
    data object Backspace : KeyCap
    data object Toggle : KeyCap
}

private val LATIN_ROWS: List<List<KeyCap>> = listOf(
    "1234567890".map { KeyCap.Ch(it.toString()) },
    "qwertyuiop".map { KeyCap.Ch(it.toString()) },
    "asdfghjklñ".map { KeyCap.Ch(it.toString()) },
    "zxcvbnm.'".map { KeyCap.Ch(it.toString()) },
    listOf(KeyCap.Backspace, KeyCap.Space, KeyCap.Toggle)
)

private val CYRILLIC_ROWS: List<List<KeyCap>> = listOf(
    "1234567890".map { KeyCap.Ch(it.toString()) },
    "йцукенгшщзхъ".map { KeyCap.Ch(it.toString()) },
    "фывапролджэ".map { KeyCap.Ch(it.toString()) },
    "ячсмитьбю".map { KeyCap.Ch(it.toString()) },
    listOf(KeyCap.Backspace, KeyCap.Space, KeyCap.Toggle)
)

enum class Mode { VIDEOS, CANALES }
enum class Zone { KEYBOARD, MODE, SEARCH, CONTENT }

/** Estado de visionado de un vídeo, según las prefs del reproductor. */
private enum class VideoStatus { NONE, WATCHING, WATCHED }

/**
 * Estado de la pantalla de búsqueda. Se recuerda en el NavHost (no dentro de
 * SearchScreen) para que la búsqueda, los resultados y el conmutador sobrevivan
 * a la navegación a Detail/Player y al volver atrás.
 */
class SearchScreenState {
    val query = mutableStateOf("")
    val useCyrillic = mutableStateOf(false)
    val videos = mutableStateOf<List<SearchResult>>(emptyList())
    val channels = mutableStateOf<List<SearchChannel>>(emptyList())
    val mode = mutableStateOf(Mode.VIDEOS)
    val isSearching = mutableStateOf(false)
    val error = mutableStateOf<String?>(null)
    val zone = mutableStateOf(Zone.KEYBOARD)
    val keyRow = mutableIntStateOf(0)
    val keyCol = mutableIntStateOf(0)
    val contentIndex = mutableIntStateOf(0)
}

@Composable
fun SearchScreen(
    state: SearchScreenState,
    onOpenResult: (SearchResult) -> Unit
) {
    val extractor = remember { OkRuExtractor() }
    val coroutineScope = rememberCoroutineScope()

    // Prefs del reproductor: watched_<id> = visto; pos_<id> = posición guardada (en curso)
    val context = LocalContext.current
    val prefs = remember {
        context.getSharedPreferences("okru_player", Context.MODE_PRIVATE)
    }

    fun videoStatus(videoId: String): Pair<VideoStatus, Long> {
        return when {
            prefs.getBoolean("watched_$videoId", false) -> VideoStatus.WATCHED to 0L
            else -> {
                val pos = prefs.getLong("pos_$videoId", 0L)
                if (pos > 0) VideoStatus.WATCHING to pos else VideoStatus.NONE to 0L
            }
        }
    }

    var query by state.query
    var useCyrillic by state.useCyrillic
    var videos by state.videos
    var channels by state.channels
    var mode by state.mode
    var isSearching by state.isSearching
    var error by state.error
    var zone by state.zone
    var keyRow by state.keyRow
    var keyCol by state.keyCol
    var contentIndex by state.contentIndex

    val focusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()

    val rows = if (useCyrillic) CYRILLIC_ROWS else LATIN_ROWS

    val contentCount = if (mode == Mode.VIDEOS) videos.size else channels.size

    fun activateKey(key: KeyCap) {
        when (key) {
            is KeyCap.Ch -> query += key.ch
            KeyCap.Space -> query += " "
            KeyCap.Backspace -> query = query.dropLast(1)
            KeyCap.Toggle -> {
                useCyrillic = !useCyrillic
                val newRows = if (useCyrillic) CYRILLIC_ROWS else LATIN_ROWS
                keyRow = keyRow.coerceIn(0, newRows.size - 1)
                keyCol = keyCol.coerceIn(0, newRows[keyRow].size - 1)
            }
        }
    }

    fun runSearch() {
        val q = query.trim()
        if (q.isEmpty()) return
        coroutineScope.launch {
            isSearching = true
            error = null
            try {
                val found = extractor.search(q)
                videos = found
                channels = try {
                    extractor.searchChannels(q)
                } catch (e: Exception) {
                    emptyList()
                }
                contentIndex = 0
                zone = Zone.CONTENT
            } catch (e: Exception) {
                error = e.message ?: "Error al buscar"
            } finally {
                isSearching = false
            }
        }
    }

    fun openItem(item: Any) {
        when (item) {
            is SearchResult -> onOpenResult(item)
            is SearchChannel -> coroutineScope.launch {
                isSearching = true
                error = null
                try {
                    val vids = extractor.getChannelVideos(item.id)
                    videos = vids
                    mode = Mode.VIDEOS
                    contentIndex = 0
                    zone = Zone.CONTENT
                } catch (e: Exception) {
                    error = e.message ?: "Error al abrir el canal"
                } finally {
                    isSearching = false
                }
            }
        }
    }

    fun handleKey(key: Key): Boolean {
        when (zone) {
            Zone.KEYBOARD -> when (key) {
                Key.DirectionLeft -> { keyCol = (keyCol - 1).coerceAtLeast(0); return true }
                Key.DirectionRight -> {
                    keyCol = (keyCol + 1).coerceAtMost(rows[keyRow].size - 1); return true
                }
                Key.DirectionUp -> {
                    keyRow = (keyRow - 1).coerceAtLeast(0)
                    keyCol = keyCol.coerceIn(0, rows[keyRow].size - 1); return true
                }
                Key.DirectionDown -> {
                    if (keyRow == rows.size - 1) zone = Zone.MODE
                    else {
                        keyRow++
                        keyCol = keyCol.coerceIn(0, rows[keyRow].size - 1)
                    }
                    return true
                }
                Key.DirectionCenter, Key.Enter -> { activateKey(rows[keyRow][keyCol]); return true }
                else -> return false
            }
            Zone.MODE -> when (key) {
                Key.DirectionLeft -> { mode = Mode.VIDEOS; contentIndex = 0; return true }
                Key.DirectionRight -> { mode = Mode.CANALES; contentIndex = 0; return true }
                Key.DirectionUp -> {
                    zone = Zone.KEYBOARD
                    keyRow = rows.size - 1
                    keyCol = keyCol.coerceIn(0, rows[keyRow].size - 1); return true
                }
                Key.DirectionDown -> { zone = Zone.SEARCH; return true }
                Key.DirectionCenter, Key.Enter -> {
                    if (contentCount > 0) { zone = Zone.CONTENT; contentIndex = 0 }
                    return true
                }
                else -> return false
            }
            Zone.SEARCH -> when (key) {
                Key.DirectionUp -> { zone = Zone.MODE; return true }
                Key.DirectionDown -> {
                    if (contentCount > 0) { zone = Zone.CONTENT; contentIndex = 0 }
                    return true
                }
                Key.DirectionLeft -> {
                    zone = Zone.KEYBOARD
                    keyRow = rows.size - 1
                    keyCol = keyCol.coerceIn(0, rows[keyRow].size - 1); return true
                }
                Key.DirectionRight -> {
                    if (contentCount > 0) { zone = Zone.CONTENT; contentIndex = 0 }
                    return true
                }
                Key.DirectionCenter, Key.Enter -> { runSearch(); return true }
                else -> return false
            }
            Zone.CONTENT -> when (key) {
                Key.DirectionLeft -> {
                    zone = Zone.KEYBOARD
                    keyRow = rows.size - 1
                    keyCol = keyCol.coerceIn(0, rows[keyRow].size - 1); return true
                }
                Key.DirectionUp -> { if (contentIndex > 0) contentIndex--; return true }
                Key.DirectionDown -> {
                    if (contentIndex < contentCount - 1) contentIndex++
                    return true
                }
                Key.DirectionCenter, Key.Enter -> {
                    val item = if (mode == Mode.VIDEOS) videos.getOrNull(contentIndex)
                    else channels.getOrNull(contentIndex)
                    item?.let { openItem(it) }
                    return true
                }
                Key.DirectionRight -> return true
                else -> return false
            }
        }
    }

    LaunchedEffect(Unit) {
        try { focusRequester.requestFocus() } catch (_: Exception) {}
    }

    LaunchedEffect(contentIndex) {
        if (contentIndex in 0 until contentCount) {
            listState.animateScrollToItem(contentIndex)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focusRequester)
            .focusable()
            .onKeyEvent { keyEvent ->
                if (keyEvent.type == KeyEventType.KeyDown) handleKey(keyEvent.key) else false
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(40.dp)
        ) {
            // ---- Columna izquierda: teclado + conmutador + BUSCAR ----
            Column(modifier = Modifier.width(480.dp)) {
                Text(
                    text = "BUSCAR EN OK.RU",
                    color = Color(0xFFBB86FC),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 3.sp
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Campo de texto (solo visual)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF1C1C1C))
                        .border(1.dp, Color(0xFF444444), RoundedCornerShape(8.dp))
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        text = if (query.isEmpty()) "Escribe para buscar…" else query,
                        color = if (query.isEmpty()) Color(0xFF666666) else Color.White,
                        fontSize = 20.sp
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                rows.forEachIndexed { r, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEachIndexed { c, key ->
                            val focused = zone == Zone.KEYBOARD && r == keyRow && c == keyCol
                            KeyButton(
                                label = key.label(useCyrillic),
                                focused = focused,
                                wide = key is KeyCap.Space
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Conmutador VÍDEOS / CANALES
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ModeButton(
                        label = "VÍDEOS",
                        selected = mode == Mode.VIDEOS,
                        focused = zone == Zone.MODE && mode == Mode.VIDEOS
                    )
                    ModeButton(
                        label = "CANALES",
                        selected = mode == Mode.CANALES,
                        focused = zone == Zone.MODE && mode == Mode.CANALES
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Botón BUSCAR
                val searchFocused = zone == Zone.SEARCH
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (searchFocused) Color(0xFFBB86FC) else Color(0xFF2A2A2A))
                        .border(
                            2.dp,
                            if (searchFocused) Color(0xFFBB86FC) else Color(0xFF3A3A3A),
                            RoundedCornerShape(8.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = if (searchFocused) Color.Black else Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "BUSCAR",
                            color = if (searchFocused) Color.Black else Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(40.dp))

            // ---- Columna derecha: contenido (VÍDEOS o CANALES) ----
            Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                val header = when (mode) {
                    Mode.VIDEOS -> if (videos.isEmpty()) "VÍDEOS" else "VÍDEOS · ${videos.size}"
                    Mode.CANALES -> if (channels.isEmpty()) "CANALES" else "CANALES · ${channels.size}"
                }
                Text(
                    text = header,
                    color = Color(0xFF888888),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp
                )

                Spacer(modifier = Modifier.height(16.dp))

                when {
                    isSearching -> {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 40.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                color = Color(0xFFBB86FC),
                                modifier = Modifier.size(28.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text("Buscando…", color = Color(0xFF999999), fontSize = 15.sp)
                        }
                    }
                    error != null -> {
                        Text(
                            text = "Error: $error",
                            color = Color(0xFFCF6679),
                            fontSize = 15.sp,
                            modifier = Modifier.padding(top = 40.dp)
                        )
                    }
                    contentCount == 0 -> {
                        Text(
                            text = if (mode == Mode.VIDEOS)
                                "Escribe un título y pulsa BUSCAR." else "No hay canales para esta búsqueda.",
                            color = Color(0xFF555555),
                            fontSize = 15.sp,
                            modifier = Modifier.padding(top = 40.dp)
                        )
                    }
                    else -> {
                        LazyColumn(
                            state = listState,
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (mode == Mode.VIDEOS) {
                                items(videos.size) { index ->
                                    val video = videos[index]
                                    val (status, resumeMs) = videoStatus(video.id)
                                    ResultCard(
                                        result = video,
                                        status = status,
                                        resumeMs = resumeMs,
                                        focused = zone == Zone.CONTENT && index == contentIndex,
                                        extractor = extractor
                                    )
                                }
                            } else {
                                items(channels.size) { index ->
                                    ChannelRowCard(
                                        channel = channels[index],
                                        focused = zone == Zone.CONTENT && index == contentIndex,
                                        extractor = extractor
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(24.dp)
        ) {
            Text(
                text = "D-pad: mover • ←→ teclado/resultados • Select: elegir • Back: salir",
                color = Color(0xFF555555),
                fontSize = 12.sp
            )
        }
    }
}

private fun KeyCap.label(useCyrillic: Boolean): String = when (this) {
    is KeyCap.Ch -> ch.uppercase()
    KeyCap.Space -> "ESPACIO"
    KeyCap.Backspace -> "⌫"
    KeyCap.Toggle -> if (useCyrillic) "ABC" else "АБВ"
}

@Composable
private fun KeyButton(label: String, focused: Boolean, wide: Boolean = false) {
    val width = if (wide) 160.dp else 36.dp
    Box(
        modifier = Modifier
            .size(width = width, height = 40.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(if (focused) Color(0xFFBB86FC) else Color(0xFF2A2A2A))
            .border(
                1.dp,
                if (focused) Color(0xFFBB86FC) else Color(0xFF3A3A3A),
                RoundedCornerShape(6.dp)
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (focused) Color.Black else Color.White,
            fontSize = if (wide) 13.sp else 15.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun ModeButton(label: String, selected: Boolean, focused: Boolean) {
    val active = selected || focused
    Box(
        modifier = Modifier
            .size(width = 130.dp, height = 40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (active) Color(0xFFBB86FC) else Color(0xFF1C1C1C))
            .border(
                2.dp,
                if (focused) Color(0xFFBB86FC) else if (selected) Color(0xFFBB86FC).copy(alpha = 0.5f) else Color(0xFF3A3A3A),
                RoundedCornerShape(8.dp)
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (active) Color.Black else Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp
        )
    }
}

private val WATCHED_GREEN = Color(0xFF4CAF50)
private val WATCHING_AMBER = Color(0xFFFFB300)

@Composable
private fun ResultCard(
    result: SearchResult,
    status: VideoStatus,
    resumeMs: Long,
    focused: Boolean,
    extractor: OkRuExtractor
) {
    val statusColor = when (status) {
        VideoStatus.WATCHED -> WATCHED_GREEN
        VideoStatus.WATCHING -> WATCHING_AMBER
        VideoStatus.NONE -> Color(0xFF2A2A2A)
    }
    val borderColor = if (focused) Color(0xFFBB86FC) else statusColor
    val bgColor = if (focused) Color(0xFFBB86FC).copy(alpha = 0.12f) else Color(0xFF141414)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .border(2.dp, borderColor, RoundedCornerShape(10.dp))
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box {
            RemoteImage(
                url = result.thumbnail,
                extractor = extractor,
                modifier = Modifier.size(width = 168.dp, height = 94.dp)
            )
            if (status != VideoStatus.NONE) {
                val label = when (status) {
                    VideoStatus.WATCHED -> "VISTO"
                    VideoStatus.WATCHING -> "EN CURSO"
                    VideoStatus.NONE -> ""
                }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(statusColor)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = label,
                        color = Color.Black,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
        Spacer(modifier = Modifier.width(14.dp))
        Column {
            Text(
                text = result.title,
                color = if (focused) Color.White else if (status == VideoStatus.WATCHED) Color(0xFF999999) else Color(0xFFDDDDDD),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2
            )
            Spacer(modifier = Modifier.height(6.dp))
            when {
                status == VideoStatus.WATCHING && resumeMs > 0 -> {
                    Text(
                        text = "En curso · ${formatDurationMs(resumeMs)}",
                        color = WATCHING_AMBER,
                        fontSize = 12.sp
                    )
                }
                result.durationMs > 0 -> {
                    Text(
                        text = formatDurationMs(result.durationMs),
                        color = Color(0xFF888888),
                        fontSize = 12.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun ChannelRowCard(
    channel: SearchChannel,
    focused: Boolean,
    extractor: OkRuExtractor
) {
    val borderColor = if (focused) Color(0xFFBB86FC) else Color(0xFF2A2A2A)
    val bgColor = if (focused) Color(0xFFBB86FC).copy(alpha = 0.12f) else Color(0xFF141414)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .border(2.dp, borderColor, RoundedCornerShape(10.dp))
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RemoteImage(
            url = channel.image,
            extractor = extractor,
            modifier = Modifier.size(width = 168.dp, height = 94.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column {
            Text(
                text = channel.title,
                color = if (focused) Color.White else Color(0xFFDDDDDD),
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2
            )
            if (channel.totalMovies > 0) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "${channel.totalMovies} vídeos",
                    color = Color(0xFF888888),
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun RemoteImage(
    url: String?,
    extractor: OkRuExtractor,
    modifier: Modifier = Modifier
) {
    var bitmap by remember(url) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(url) {
        if (url.isNullOrBlank()) return@LaunchedEffect
        val bytes = extractor.fetchThumbnail(url)
        if (bytes != null) {
            bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }
    }

    val image = bitmap
    if (image != null) {
        Image(
            bitmap = image,
            contentDescription = null,
            modifier = modifier.clip(RoundedCornerShape(8.dp)),
            contentScale = ContentScale.Crop
        )
    } else {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF222222))
        )
    }
}

private fun formatDurationMs(ms: Long): String {
    if (ms <= 0) return ""
    val totalSeconds = ms / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "${hours}:${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
    } else {
        "${minutes}:${seconds.toString().padStart(2, '0')}"
    }
}
