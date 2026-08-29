package com.okru.player.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Respuesta de `search.global` (endpoint oficial de OK.ru). */
@Serializable
private data class SearchApiResponse(
    @SerialName("entities") val entities: SearchEntities = SearchEntities()
)

@Serializable
private data class SearchEntities(
    @SerialName("videos") val videos: List<SearchApiVideo> = emptyList()
)

@Serializable
private data class SearchApiVideo(
    @SerialName("id") val id: String = "",
    @SerialName("title") val title: String = "",
    @SerialName("duration") val duration: Long = 0,
    @SerialName("base_thumbnail_url") val thumbnail: String? = null
)

@Serializable
private data class ChannelSearchResponse(
    @SerialName("entities") val entities: ChannelEntities = ChannelEntities()
)

@Serializable
private data class ChannelEntities(
    @SerialName("video_channels") val channels: List<ApiChannel> = emptyList()
)

@Serializable
private data class ApiChannel(
    @SerialName("id") val id: String = "",
    @SerialName("title") val title: String = "",
    @SerialName("image_base_url") val image: String? = null,
    @SerialName("total_movies") val totalMovies: Int = 0
)

@Serializable
private data class ChannelMoviesResponse(
    @SerialName("channel_movies") val channelMovies: List<ChannelMoviesBlock> = emptyList()
)

@Serializable
private data class ChannelMoviesBlock(
    @SerialName("videos") val videos: List<SearchApiVideo> = emptyList(),
    @SerialName("anchor") val anchor: String? = null,
    @SerialName("hasMore") val hasMore: Boolean = false
)

class OkRuExtractor {

    private val TAG = "OkRuExtractor"

    private companion object {
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"
        const val MOBILE_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"

        // API oficial de OK.ru (igual que la app oficial de OK Video/SDK de Odnoklassniki).
        const val API_URL = "https://api.ok.ru/fb.do"
        const val APPLICATION_KEY = "CBAQNOBMEBABABABA"
        // Campos pedidos a search.global; solo lo que la UI de resultados necesita.
        const val SEARCH_FIELDS =
            "video.id,video.title,video.duration,video.base_thumbnail_url"
        const val CHANNEL_FIELDS =
            "video_channel.id,video_channel.title,video_channel.image_base_url,video_channel.total_movies"

        // Campos del auth anónimo. El SDK firma concadenando "clave=valor" de TODOS los
        // parámetros (ordenados alfabéticamente) + session_secret_key, y hace MD5 en minúsculas.
        val loginMutex = Mutex()
        @Volatile var accessToken: String? = null // session_key
        @Volatile var sessionSecret: String? = null // session_secret_key
        @Volatile var deviceId: String = "tv_" + java.util.UUID.randomUUID().toString().replace("-", "").take(16)
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    suspend fun extract(videoId: String): VideoMetadata = withContext(Dispatchers.IO) {
        // ok.ru is flaky (A/B responses, rate limiting): retry until we get a playable URL
        repeat(5) { attempt ->
            if (attempt > 0) delay(2000)
            Log.d(TAG, "Extraction attempt ${attempt + 1}/5")

            val embed = try {
                extractEmbed(videoId)
            } catch (e: Exception) {
                Log.e(TAG, "Embed extraction failed: ${e.message}", e)
                null
            }
            if (embed?.bestVideoUrl != null) return@withContext embed

            // ok.ru sometimes serves anonymous embeds without video URLs; fall back to
            // the mobile page, which exposes a signed moviePlaybackRedirect URL
            Log.d(TAG, "Embed gave no playable URLs, trying mobile page")
            val mobile = extractFromMobile(videoId)
            if (mobile?.bestVideoUrl != null) return@withContext mobile
        }
        throw Exception("No se pudo extraer el video")
    }

    /**
     * Busca vídeos en ok.ru por texto usando la **API oficial** `search.global`
     * (POST https://api.ok.ru/fb.do), igual que la app oficial de OK Video.
     *
     * El flujo es idéntico al SDK de Odnoklassniki descompilado:
     *  1. `auth.anonymLogin` (sin firma) -> da session_key + session_secret_key.
     *  2. `search.global` firmado: sig = MD5(concat "clave=valor" ordenado + secret),
     *     y se añade access_token.
     */
    suspend fun search(query: String): List<SearchResult> = withContext(Dispatchers.IO) {
        val text = apiCall("search.global", sortedMapOf(
            "query" to query,
            "types" to "VIDEO",
            "context" to "video",
            "count" to "20",
            "fields" to SEARCH_FIELDS
        ))
        val api = try {
            json.decodeFromString<SearchApiResponse>(text)
        } catch (e: Exception) {
            Log.e(TAG, "search.global response not parsed: ${text.take(400)}")
            throw Exception("Formato de respuesta no reconocido", e)
        }
        api.entities.videos.mapNotNull { v ->
            if (v.id.isBlank()) return@mapNotNull null
            SearchResult(
                id = v.id,
                title = v.title.ifBlank { "Video" },
                durationMs = v.duration,
                thumbnail = v.thumbnail
            )
        }.also { Log.d(TAG, "API search returned ${it.size} results") }
    }

    /**
     * Busca **canales** por texto (mismo `search.global`, pero con `types=VIDEO_CHANNEL`), igual
     * que la app oficial. Muchos vídeos se agrupan dentro de canales.
     */
    suspend fun searchChannels(query: String): List<SearchChannel> = withContext(Dispatchers.IO) {
        val text = apiCall("search.global", sortedMapOf(
            "query" to query,
            "types" to "VIDEO_CHANNEL",
            "channel_source" to "no_embed",
            "count" to "10",
            "fields" to CHANNEL_FIELDS
        ))
        val api = try {
            json.decodeFromString<ChannelSearchResponse>(text)
        } catch (e: Exception) {
            Log.e(TAG, "channel search response not parsed: ${text.take(400)}")
            throw Exception("Formato de respuesta no reconocido", e)
        }
        api.entities.channels.mapNotNull { c ->
            if (c.id.isBlank()) return@mapNotNull null
            SearchChannel(
                id = c.id,
                title = c.title.ifBlank { "Canal" },
                image = c.image,
                totalMovies = c.totalMovies
            )
        }.also { Log.d(TAG, "API channel search returned ${it.size} channels") }
    }

    /**
     * Devuelve TODOS los vídeos de un canal (`video.getChannelMovies`), paginando con el
     * `anchor` que devuelve la API hasta que `hasMore` sea falso (un canal puede tener más
     * de 50 vídeos, que es el máximo por página).
     */
    suspend fun getChannelVideos(channelId: String): List<SearchResult> = withContext(Dispatchers.IO) {
        val all = mutableListOf<SearchResult>()
        var anchor: String? = null
        var hasMore = true
        var guard = 0
        while (hasMore) {
            val params = sortedMapOf(
                "cids" to channelId,
                "count" to "50",
                "fields" to SEARCH_FIELDS
            )
            if (!anchor.isNullOrBlank()) params["anchor"] = anchor

            val text = apiCall("video.getChannelMovies", params)
            val api = try {
                json.decodeFromString<ChannelMoviesResponse>(text)
            } catch (e: Exception) {
                Log.e(TAG, "getChannelMovies response not parsed: ${text.take(400)}")
                throw Exception("Formato de respuesta no reconocido", e)
            }
            val block = api.channelMovies.firstOrNull() ?: break

            all += block.videos.mapNotNull { v ->
                if (v.id.isBlank()) return@mapNotNull null
                SearchResult(
                    id = v.id,
                    title = v.title.ifBlank { "Video" },
                    durationMs = v.duration,
                    thumbnail = v.thumbnail
                )
            }

            anchor = block.anchor
            hasMore = api.channelMovies.any { it.hasMore }
            guard++
            if (guard >= 10) break // cortafuegos: nunca más de 10 páginas (500 vídeos)
        }
        Log.d(TAG, "Channel $channelId returned ${all.size} videos")
        all
    }

    /**
     * Obtiene (y cachea en memoria) la sesión anónima que firma las llamadas a la API
     * (mismo flujo auth.anonymLogin del SDK de Odnoklassniki).
     */
    private suspend fun ensureSession() {
        if (accessToken != null && sessionSecret != null) return
        loginMutex.withLock {
            if (accessToken != null && sessionSecret != null) return
            val params = sortedMapOf(
                "application_key" to APPLICATION_KEY,
                "method" to "auth.anonymLogin",
                "platform" to "ANDROID",
                "session_data" to "{\"version\":\"1\",\"device_id\":\"$deviceId\"}"
            )
            val body = params.entries.joinToString("&") { "${urlEncode(it.key)}=${urlEncode(it.value)}" }
            val request = Request.Builder()
                .url(API_URL)
                .post(body.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw Exception("AnonymLogin HTTP ${response.code}")
                }
                val text = String(response.body?.bytes() ?: ByteArray(0), Charsets.UTF_8)
                val obj = json.parseToJsonElement(text).jsonObject
                accessToken = obj["session_key"]?.jsonPrimitive?.contentOrNull()
                sessionSecret = obj["session_secret_key"]?.jsonPrimitive?.contentOrNull()
                if (accessToken == null || sessionSecret == null) {
                    throw Exception("AnonymLogin sin credenciales: $text")
                }
                Log.d(TAG, "Anonymous session established")
            }
        }
    }

    /**
     * Llama a la API firmada: asegura sesión anónima, construye `sig`, hace el POST y
     * devuelve el cuerpo decodificado (con reparación de bytes no-UTF8).
     */
    private suspend fun apiCall(method: String, extra: Map<String, String>): String {
        ensureSession()
        val token = accessToken ?: throw Exception("No se pudo iniciar sesión anónima")
        val secret = sessionSecret ?: throw Exception("No se pudo iniciar sesión anónima")

        val params = sortedMapOf(
            "application_key" to APPLICATION_KEY,
            "method" to method,
            "platform" to "ANDROID"
        ).apply { putAll(extra) }
        // Firma: MD5(concat de "clave=valor" ordenado (sin sig/access_token) + session_secret_key)
        val concat = params.entries.joinToString("") { "${it.key}=${it.value}" }
        params["sig"] = md5Hex(concat + secret)
        params["access_token"] = token

        val body = params.entries.joinToString("&") { "${urlEncode(it.key)}=${urlEncode(it.value)}" }
        Log.d(TAG, "API call method=$method")
        val request = Request.Builder()
            .url(API_URL)
            .post(body.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
            .build()

        val text: String = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw Exception("HTTP ${response.code}: ${response.message}")
            val bytes = response.body?.bytes() ?: throw Exception("Respuesta vacía")
            decodeWithRepair(bytes)
        }
        return text
    }

    private fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /**
     * ok.ru envía el JSON como UTF-8 pero con algunos caracteres latinos (p. ej. la "á" de
     * "Cálculo") como un único byte en latin-1, lo que rompería la decodificación UTF-8 y
     * mostraría "C�lculo". Este decoder decodifica UTF-8 cuando es válido y repara cada byte
     * suelto inválido como ISO-8859-1 (el cirílico, que sí es UTF-8 válido, no se toca).
     */
    private fun decodeWithRepair(data: ByteArray): String {
        val out = StringBuilder(data.size)
        var i = 0
        while (i < data.size) {
            val b = data[i].toInt() and 0xFF
            val len = when {
                b <= 0x7F -> 1
                b >= 0xC2 && b <= 0xDF -> 2
                b >= 0xE0 && b <= 0xEF -> 3
                b >= 0xF0 && b <= 0xF4 -> 4
                else -> 0
            }
            if (len > 0 && i + len <= data.size && validUtf8Seq(data, i, len)) {
                out.append(String(data, i, len, Charsets.UTF_8))
                i += len
            } else {
                out.append(byteArrayOf(b.toByte()).toString(Charsets.ISO_8859_1))
                i += 1
            }
        }
        return out.toString()
    }

    private fun validUtf8Seq(data: ByteArray, s: Int, len: Int): Boolean {
        for (k in 1 until len) {
            val cb = data[s + k].toInt() and 0xFF
            if (cb < 0x80 || cb > 0xBF) return false
        }
        val first = data[s].toInt() and 0xFF
        return when (len) {
            2 -> first >= 0xC2 // evita el carácter sobre-extendido C0/C1
            3 -> {
                val second = data[s + 1].toInt() and 0xFF
                !(first == 0xE0 && second < 0xA0) && !(first == 0xED && second > 0x9F)
            }
            4 -> {
                val second = data[s + 1].toInt() and 0xFF
                !(first == 0xF0 && second < 0x90) && !(first == 0xF4 && second > 0x8F)
            }
            else -> true
        }
    }

    private fun urlEncode(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8")

    private fun JsonElement.contentOrNull(): String? {
        val prim = this.jsonPrimitive
        return if (prim.isString) prim.content else null
    }

    /** Descarga la miniatura de un vídeo (iv.okcdn.ru exige Referer + User-Agent). */
    suspend fun fetchThumbnail(url: String): ByteArray? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(url)
                .header("Referer", "https://ok.ru/")
                .header("User-Agent", MOBILE_UA)
                .build()
            val response = client.newCall(request).execute()
            if (!response.isSuccessful) {
                response.close()
                return@withContext null
            }
            val bytes = response.body?.bytes()
            response.close()
            bytes
        } catch (e: Exception) {
            Log.e(TAG, "Thumbnail fetch failed: ${e.message}")
            null
        }
    }

    private suspend fun extractEmbed(videoId: String): VideoMetadata = withContext(Dispatchers.IO) {
        val url = "https://ok.ru/videoembed/$videoId"
        Log.d(TAG, "Fetching: $url")

        val request = Request.Builder()
            .url(url)
            .header("Referer", "https://ok.ru/")
            .header("Origin", "https://ok.ru")
            .header("User-Agent", DESKTOP_UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.5")
            .build()

        val response = client.newCall(request).execute()
        if (!response.isSuccessful) {
            throw Exception("HTTP ${response.code}: ${response.message}")
        }

        val html = response.body?.string() ?: throw Exception("Respuesta vacía")
        response.close()

        Log.d(TAG, "HTML length: ${html.length}")

        extractFromHtml(html, videoId)
    }

    private suspend fun extractFromMobile(videoId: String): VideoMetadata? = withContext(Dispatchers.IO) {
        try {
            val url = "https://m.ok.ru/video/$videoId"
            Log.d(TAG, "Fetching mobile page: $url")

            val request = Request.Builder()
                .url(url)
                .header("Referer", "https://ok.ru/")
                .header("User-Agent", MOBILE_UA)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .build()

            val response = client.newCall(request).execute()
            if (!response.isSuccessful) {
                Log.e(TAG, "Mobile page HTTP ${response.code}")
                response.close()
                return@withContext null
            }
            val html = response.body?.string() ?: run {
                response.close()
                return@withContext null
            }
            response.close()

            val dataVideoRegex = Regex("""data-video="(.*?)"""")
            val match = dataVideoRegex.find(html) ?: run {
                Log.e(TAG, "data-video not found on mobile page")
                return@withContext null
            }

            val jsonStr = unescapeHtml(match.groupValues[1])
            val obj = json.parseToJsonElement(jsonStr).jsonObject

            val videoSrc = obj["videoSrc"]?.stringOrNull() ?: run {
                Log.e(TAG, "videoSrc not found in data-video")
                return@withContext null
            }
            val title = obj["videoName"]?.stringOrNull() ?: "Video"
            val poster = obj["videoPosterSrc"]?.stringOrNull()
            val durationMs = obj["videoDuration"]?.stringOrNull()?.toLongOrNull()
            val durationSec = durationMs?.div(1000)?.toInt()

            Log.d(TAG, "Mobile fallback OK: title=$title, duration=$durationSec, url=${videoSrc.take(80)}")

            VideoMetadata(
                videos = emptyList(),
                movie = MovieInfo(title = title, poster = poster, duration = durationSec),
                mobileRedirectUrl = videoSrc
            )
        } catch (e: Exception) {
            Log.e(TAG, "Mobile extraction failed: ${e.message}", e)
            null
        }
    }

    private fun JsonElement.stringOrNull(): String? {
        val prim = this.jsonPrimitive
        return if (prim.isString) prim.content else null
    }

    private fun JsonElement.longOrNull(): Long? = jsonPrimitive.content.toLongOrNull()

    private fun unescapeHtml(input: String): String {
        return input
            .replace("&quot;", "\"")
            .replace("&#34;", "\"")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&#x27;", "'")
            .replace("&apos;", "'")
    }

    private fun unescapeJsonString(input: String): String {
        return input
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .replace(Regex("\\\\u([0-9A-Fa-f]{4})")) { matchResult ->
                matchResult.groupValues[1].toInt(16).toChar().toString()
            }
    }

    private fun extractFromHtml(html: String, videoId: String): VideoMetadata {
        // Step 1: Find data-options attribute
        val dataOptionsRegex = Regex("""data-options=(["'])(.*?)\1""")
        val dataOptionsMatch = dataOptionsRegex.find(html)

        if (dataOptionsMatch != null) {
            try {
                val rawOptions = dataOptionsMatch.groupValues[2]
                val unescapedOptions = unescapeHtml(rawOptions)
                Log.d(TAG, "data-options found, length: ${unescapedOptions.length}")

                val playerJson = json.parseToJsonElement(unescapedOptions)
                val flashvars = playerJson.jsonObject["flashvars"]?.jsonObject
                    ?: throw Exception("flashvars no encontrado")

                // Try flashvars.metadata (JSON string)
                val metadataElement = flashvars["metadata"]
                if (metadataElement != null) {
                    val metadataStr = metadataElement.jsonPrimitive.content
                    Log.d(TAG, "metadata string length: ${metadataStr.length}")

                    // The metadata string has escaped quotes, unescape them
                    val cleanMetadata = unescapeJsonString(metadataStr)
                    Log.d(TAG, "Parsing metadata JSON...")
                    val result = json.decodeFromString<VideoMetadata>(cleanMetadata)
                    Log.d(TAG, "Videos found: ${result.videos.size}, bestUrl: ${result.bestVideoUrl?.take(80)}, isHls: ${result.isHls}")
                    for (v in result.videos) {
                        Log.d(TAG, "  ${v.name}: ${v.url.take(80)}")
                    }
                    return result
                }

                // Try flashvars.metadataUrl
                val metadataUrl = flashvars["metadataUrl"]?.jsonPrimitive?.content
                if (metadataUrl != null) {
                    Log.d(TAG, "Using metadataUrl: $metadataUrl")
                    val decodedUrl = java.net.URLDecoder.decode(metadataUrl, "UTF-8")
                    return fetchMetadataFromUrl(decodedUrl)
                }
            } catch (e: Exception) {
                Log.e(TAG, "data-options extraction failed: ${e.message}", e)
            }
        }

        // Fallback: try to find metadata directly in HTML
        return extractDirectly(html, videoId)
    }

    private fun fetchMetadataFromUrl(url: String): VideoMetadata {
        val request = Request.Builder()
            .url(url)
            .header("Referer", "https://ok.ru/")
            .header("Origin", "https://ok.ru")
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"
            )
            .build()

        val response = client.newCall(request).execute()
        if (!response.isSuccessful) {
            throw Exception("Metadata HTTP ${response.code}")
        }

        val body = response.body?.string() ?: throw Exception("Metadata body vacío")
        response.close()

        return json.decodeFromString<VideoMetadata>(body)
    }

    private fun extractDirectly(html: String, videoId: String): VideoMetadata {
        Log.d(TAG, "Fallback: extracting directly from HTML")

        // Try to find videos in any JSON structure
        val videosRegex = Regex(""""videos"\s*:\s*(\[[\s\S]*?\])""")
        val videosMatch = videosRegex.find(html)
            ?: throw Exception("No se encontraron videos en la página (ID: $videoId)")

        val videosStr = videosMatch.groupValues[1]
        val videos = json.decodeFromString<List<VideoEntry>>(videosStr)
        Log.d(TAG, "Found ${videos.size} video entries")

        val titleRegex = Regex(""""title"\s*:\s*"([^"]+)"""")
        val title = titleRegex.find(html)?.groupValues?.get(1) ?: "Video"

        val posterRegex = Regex(""""poster"\s*:\s*"([^"]+)"""")
        val poster = posterRegex.find(html)?.groupValues?.get(1)

        val durationRegex = Regex(""""duration"\s*:\s*"?(\d+)"?""")
        val duration = durationRegex.find(html)?.groupValues?.get(1)?.toIntOrNull()

        val hlsRegex = Regex(""""hlsManifestUrl"\s*:\s*"([^"]+)"""")
        val hlsManifestUrl = hlsRegex.find(html)?.groupValues?.get(1)

        val ondemandHlsRegex = Regex(""""ondemandHls"\s*:\s*"([^"]+)"""")
        val ondemandHls = ondemandHlsRegex.find(html)?.groupValues?.get(1)

        return VideoMetadata(
            videos = videos,
            movie = MovieInfo(title = title, poster = poster, duration = duration),
            hlsManifestUrl = hlsManifestUrl,
            ondemandHls = ondemandHls
        )
    }
}
