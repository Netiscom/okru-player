package com.okru.player.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class VideoEntry(
    @SerialName("name") val name: String = "",
    @SerialName("url") val url: String = ""
)

@Serializable
data class MovieInfo(
    @SerialName("title") val title: String = "",
    @SerialName("poster") val poster: String? = null,
    @SerialName("duration") val duration: Int? = null
)

@Serializable
data class AuthorInfo(
    @SerialName("id") val id: String? = null,
    @SerialName("name") val name: String? = null
)

@Serializable
data class VideoMetadata(
    @SerialName("videos") val videos: List<VideoEntry> = emptyList(),
    @SerialName("movie") val movie: MovieInfo? = null,
    @SerialName("author") val author: AuthorInfo? = null,
    @SerialName("hlsManifestUrl") val hlsManifestUrl: String? = null,
    @SerialName("ondemandHls") val ondemandHls: String? = null,
    @SerialName("likeCount") val likeCount: Int? = null,
    // Fallback stream from the mobile page (m.ok.ru data-video -> moviePlaybackRedirect)
    @SerialName("mobileRedirectUrl") val mobileRedirectUrl: String? = null
) {
    val bestVideoUrl: String?
        get() {
            val qualityOrder = listOf("low", "lowest", "mobile", "sd", "hd", "full", "quad", "ultra")
            val sorted = videos.sortedBy { video ->
                val idx = qualityOrder.indexOf(video.name.lowercase())
                if (idx >= 0) idx else qualityOrder.size
            }
            val okcdn = sorted.firstOrNull { it.url.contains("okcdn.ru") }
            return (okcdn ?: sorted.firstOrNull())?.url ?: mobileRedirectUrl
        }

    // Desktop embed gives direct MP4 URLs; the mobile fallback serves an HLS playlist
    val isHls: Boolean
        get() = videos.isEmpty() && mobileRedirectUrl != null

    val qualityLabels: List<Pair<String, String>>
        get() = videos.map { video ->
            val label = when (video.name.lowercase()) {
                "mobile" -> "144p"
                "lowest" -> "240p"
                "low" -> "360p"
                "sd" -> "480p"
                "hd" -> "720p"
                "full" -> "1080p"
                "quad" -> "1440p"
                "ultra" -> "4K"
                else -> video.name
            }
            label to video.url
        }
}
