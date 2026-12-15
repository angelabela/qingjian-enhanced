package app.qingjian.inputmethod.panel

import java.net.URI

/**
 * Normalizes common music-app share URLs before passing them to the existing on-device yt-dlp engine.
 * Adapter-per-platform architecture inspired by YanceyQian/res-downloader-android (Apache-2.0);
 * generic share-link intake concept inspired by QuickTube ShareActivity (GPL-3.0; no source copied).
 * Does not manufacture private stream URLs or bypass DRM, subscriptions, or login gates.
 */
internal data class MusicShareLink(val platform: String, val canonicalUrl: String, val trackId: String? = null)

internal object MusicShareLinkParser {
    fun parse(rawUrl: String): MusicShareLink? {
        val url = rawUrl.trim()
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val host = uri.host?.lowercase().orEmpty()
        if (host.isBlank()) return null
        val fragmentAndQuery = url.substringAfter('?', "").substringBefore('#') + "&" + url.substringAfter('#', "")
        fun id(pattern: Regex): String? = pattern.find(url)?.groupValues?.getOrNull(1)
        return when {
            host == "music.163.com" || host.endsWith(".music.163.com") || host == "163cn.tv" -> {
                val songId = id(Regex("""(?:[?&]|#/?(?:song|song\?)[^#]*[?&])id=(\d+)""", RegexOption.IGNORE_CASE))
                    ?: id(Regex("""/(?:song|m/song)/(\d+)""", RegexOption.IGNORE_CASE))
                    ?: Regex("""(?:[?&#])id=(\d+)""").find(fragmentAndQuery)?.groupValues?.get(1)
                MusicShareLink("网易云音乐", songId?.let { "https://music.163.com/song?id=$it" } ?: url, songId)
            }
            host == "y.qq.com" || host.endsWith(".y.qq.com") || host == "c.y.qq.com" ||
                host == "c6.y.qq.com" || host.endsWith(".qq.com") -> {
                val mid = id(Regex("""/(?:n/ryqq/songDetail|n/yqq/song|songDetail|song)/(\w+)""", RegexOption.IGNORE_CASE))
                MusicShareLink("QQ音乐", mid?.let { "https://y.qq.com/n/ryqq/songDetail/$it" } ?: url, mid)
            }
            host == "kugou.com" || host.endsWith(".kugou.com") -> {
                val hash = Regex("""(?:[?&#]|^)(?:hash|Hash)=([A-Fa-f0-9]{16,})""").find(url)?.groupValues?.get(1)
                MusicShareLink("酷狗音乐", url, hash)
            }
            host == "kuwo.cn" || host.endsWith(".kuwo.cn") -> {
                val trackId = id(Regex("""/play_detail/(\d+)""", RegexOption.IGNORE_CASE))
                MusicShareLink("酷我音乐", trackId?.let { "https://www.kuwo.cn/play_detail/$it" } ?: url, trackId)
            }
            host == "music.migu.cn" || host.endsWith(".music.migu.cn") -> {
                val trackId = id(Regex("""/song/(\w+)""", RegexOption.IGNORE_CASE))
                MusicShareLink("咪咕音乐", url, trackId)
            }
            host == "bilibili.com" || host.endsWith(".bilibili.com") || host == "b23.tv" -> {
                val audioId = id(Regex("""/audio/au(\d+)""", RegexOption.IGNORE_CASE))
                if (audioId != null || host == "b23.tv") MusicShareLink("哔哩哔哩音乐", url, audioId) else null
            }
            host == "open.spotify.com" || host.endsWith(".spotify.com") -> {
                val trackId = id(Regex("""/(?:track|album|playlist)/([A-Za-z0-9]+)"""))
                MusicShareLink("Spotify", url, trackId)
            }
            host == "music.apple.com" || host.endsWith(".music.apple.com") -> {
                val trackId = id(Regex("""/song/[^/]+/(\d+)"""))
                MusicShareLink("Apple Music", url, trackId)
            }
            host == "soundcloud.com" || host.endsWith(".soundcloud.com") -> MusicShareLink("SoundCloud", url)
            host == "bandcamp.com" || host.endsWith(".bandcamp.com") -> MusicShareLink("Bandcamp", url)
            host == "music.youtube.com" || host == "youtube.com" || host == "youtu.be" || host.endsWith(".youtube.com") ->
                MusicShareLink("YouTube Music", url)
            host == "music.douyin.com" || host.endsWith(".music.douyin.com") -> MusicShareLink("汽水音乐", url)
            else -> null
        }
    }
    fun extractUrl(text: CharSequence?): String {
        val source = text?.toString()?.replace(Regex("[\\u200B-\\u200F\\uFEFF]"), "")?.trim().orEmpty()
        if (source.isBlank()) return ""
        val matches = Regex("""(?i)https?://[^\\s<>"']+""").findAll(source)
            .map { it.value.trimEnd(',', '.', '!', '?', ')', ']', '}', '，', '。', '！', '？', '；', '、') }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
        return matches.sortedBy { if (isMusicUrl(it)) 0 else 1 }.firstOrNull().orEmpty()
    }

    fun isMusicUrl(rawUrl: String): Boolean = parse(rawUrl) != null
}
