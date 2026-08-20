package com.okru.player.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class OkRuExtractor {

    private val TAG = "OkRuExtractor"

    private companion object {
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"
        const val MOBILE_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"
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
