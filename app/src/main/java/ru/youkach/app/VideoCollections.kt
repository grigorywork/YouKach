package ru.youkach.app

import java.net.URI
import java.util.Locale

/** Collection URLs are never passed to the single-video pipeline. */
internal object VideoCollections {
    private const val RUTUBE = "https://rutube.ru/"
    private const val DZEN = "https://dzen.ru/"
    private val rutube = Regex("""(?:(?:channel/[0-9]{1,20}|u/[A-Za-z0-9_]{1,128})(?:/(?:videos|shorts))?|(?:video/person|plst|tags/video|metainfo/tv)/[0-9]{1,20})""")
    private val rutubeId = Regex("[0-9a-z]{32}")
    private val dzen = Regex("""(id/[0-9a-f]{24}|[a-z0-9_][a-z0-9_-]{0,99})(?:/(?:videos|shorts))?""")
    private val dzenId = Regex("[a-f0-9]{24}")
    private val reserved = setOf("news","watch","video","videos","shorts","media","id","a","b","s","t",
        "search","feed","profile","login","tags","topic","topics","settings","collection","collections",
        "playlist","playlists","help","about","subscriptions","articles","recommendations","sport","weather")

    fun canonical(uri: URI, host: String): String? {
        val path = uri.rawPath.trim('/')
        return when (host) {
            "rutube.ru", "m.rutube.ru" -> if (rutube.matches(path)) "$RUTUBE$path/" else null
            "dzen.ru", "m.dzen.ru", "zen.yandex.ru" -> {
                val key = dzen.matchEntire(path)?.groupValues?.get(1)
                if (key != null && key !in reserved && !key.startsWith("media") && !key.startsWith("video"))
                    DZEN + key else PublicCollections.canonical(uri, host)
            }
            "tiktok.com", "m.tiktok.com", "instagram.com", "m.instagram.com" -> SocialCollections.canonical(uri, host)
            else -> PublicCollections.canonical(uri, host)
        }
    }

    fun isPlaylist(url: String): Boolean =
        url.startsWith("https://www.youtube.com/playlist?") || url.startsWith(VkLinks.PLAYLIST) ||
            url.startsWith(RUTUBE + "plst/") || url.startsWith(RUTUBE + "tags/video/") ||
            url.startsWith(RUTUBE + "metainfo/tv/") || SocialCollections.isPlaylist(url) ||
            PublicCollections.isPlaylist(url)

    fun collection(url: String): Boolean = when {
        url.startsWith("https://www.youtube.com/") -> !url.startsWith(Links.WATCH)
        url.startsWith("https://vkvideo.ru/") -> url.startsWith(VkLinks.PLAYLIST) || url.startsWith(VkLinks.CHANNEL)
        url.startsWith(RUTUBE) -> rutube.matches(url.removePrefix(RUTUBE).trimEnd('/'))
        url.startsWith(DZEN) -> dzen.matches(url.removePrefix(DZEN)) || PublicCollections.handles(url)
        else -> SocialCollections.isChannel(url) || SocialCollections.isPlaylist(url) || PublicCollections.handles(url)
    }

    // Only a URL of a single video from the collection's own platform is eligible.
    fun entryUrl(source: String, id: String, candidate: String?): String? = when {
        source.startsWith("https://www.youtube.com/") -> id.takeIf { Links.isVideoId(it) }?.let { Links.WATCH + it }
        source.startsWith("https://vkvideo.ru/") -> VkLinks.entryUrl(id, candidate)
        source.startsWith(RUTUBE) -> if (candidate.isNullOrEmpty()) {
            id.takeIf(rutubeId::matches)?.let { "${RUTUBE}video/$it/" }
        } else video(candidate, RUTUBE)
        PublicCollections.handles(source) -> PublicCollections.entryUrl(source, candidate)
        source.startsWith(DZEN) -> if (candidate.isNullOrEmpty()) {
            id.takeIf(dzenId::matches)?.let { "${DZEN}video/watch/$it" }
        } else video(candidate, DZEN)
        else -> SocialCollections.entryUrl(source, id, candidate)
    }

    private fun video(candidate: String, prefix: String): String? = runCatching {
        if (candidate.length > Links.INPUT_LIMIT) return null
        val uri = URI(candidate)
        if (uri.scheme !in setOf("http", "https") || uri.port != -1 || uri.rawUserInfo != null) return null
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return null
        VideoSites.canonical(uri, host)?.takeIf { it.startsWith(prefix) }
    }.getOrNull()
}
