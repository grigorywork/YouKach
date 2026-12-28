package ru.youkach.app

import java.net.URI
import java.net.URLDecoder

/** Keep VK playlist ids, clip ids and single-video access parameters separate. */
internal object VkLinks {
    val hosts = setOf("vk.com", "vk.ru", "vkvideo.ru", "m.vk.com", "m.vk.ru", "m.vkvideo.ru",
        "new.vk.com", "new.vkvideo.ru", "vksport.vk.com")
    const val CHANNEL = "https://vkvideo.ru/@"
    private val channel = Regex("""(?:video/)?@([a-zA-Z0-9_][a-zA-Z0-9_.-]{0,99})(?:/all)?""")
    const val PLAYLIST = "https://vkvideo.ru/playlist/"
    private const val OWNER = "-?[0-9]{1,20}"
    private const val NUMBER = "[0-9]{1,20}"
    private const val VIDEO_ID = "${OWNER}_$NUMBER"
    private const val PLAYLIST_ID = "${OWNER}_-?$NUMBER"
    private val videoId = Regex(VIDEO_ID)
    private val video = Regex("(?:video|clip)$VIDEO_ID")
    private val direct = Regex("(?:video/)?playlist/($PLAYLIST_ID)")
    private val context = Regex("(?:pl_|playlist_)($PLAYLIST_ID)")
    private val videos = Regex("videos($OWNER)")
    private val section = Regex("(?:album|playlist)_(-?$NUMBER)")
    private val access = Regex("(?:[0-9a-f]{1,128}|ln-[A-Za-z0-9]{1,128})")
    private val owner = Regex(OWNER)
    private val number = Regex(NUMBER)
    private val embedHash = Regex("[a-zA-Z0-9_]{5,64}")

    // Some flat rows carry a VK URL without a separate id. Rebuild a clean video URL.
    fun entryUrl(id: String, candidate: String? = null): String? {
        val key = if (id.isNotBlank()) id else {
            if (candidate.isNullOrEmpty() || candidate.length > Links.INPUT_LIMIT) return null
            val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
            if (uri.scheme != "https" || uri.rawAuthority !in hosts ||
                !uri.rawPath.startsWith("/video")) return null
            uri.rawPath.removePrefix("/video").trimEnd('/')
        }
        return if (videoId.matches(key)) "https://vkvideo.ru/video$key" else null
    }

    // A public playlist page can include recommendations. Accept only links explicitly
    // associated with this playlist, never a site-wide list of all the video links.
    fun playlistCard(source: String, uri: URI): String? {
        if (uri.scheme != "https" || uri.rawAuthority !in hosts) return null
        val parsed = runCatching { parse(uri, uri.toString()) }.getOrNull() ?: return null
        if (parsed.playlist != source) return null
        return entryUrl("", parsed.canonical)
    }

    private fun URI.decoded(key: String) = parameter(key)?.let { URLDecoder.decode(it, "UTF-8") }

    private fun album(path: String, uri: URI): String? {
        val user = videos.matchEntire(path)?.groupValues?.get(1) ?: return null
        val id = section.matchEntire(uri.parameter("section") ?: return null)?.groupValues?.get(1) ?: return null
        return "${user}_$id"
    }

    private fun embedded(uri: URI): String? {
        val user = uri.parameter("oid")?.takeIf(owner::matches) ?: return null
        val id = uri.parameter("id")?.takeIf(number::matches) ?: return null
        val hash = uri.parameter("hash")?.takeIf(embedHash::matches)
        return "https://vk.com/video_ext.php?oid=$user&id=$id" + (hash?.let { "&hash=$it" } ?: "")
    }

    private fun channelUrl(uri: URI, path: String): String? {
        if (uri.parameter("z") != null) return null
        val key = channel.matchEntire(path)?.groupValues?.get(1)
            ?: videos.matchEntire(path)?.groupValues?.get(1)?.let {
                if (it.startsWith('-')) "club" + it.drop(1) else "id$it"
            } ?: return null
        return when (uri.parameter("section")) {
            null, "all" -> CHANNEL + key
            "uploaded" -> CHANNEL + key + "?section=uploaded"
            else -> null
        }
    }

    fun parse(uri: URI, original: String): Links.SupportedLink? {
        val path = uri.rawPath.trim('/')
        if (path == "video_ext.php") {
            return Links.SupportedLink(embedded(uri) ?: return null, original, null)
        }
        val nested = uri.decoded("z").orEmpty().trimEnd('/')
        val item = nested.substringBefore('/').takeIf(video::matches) ?: path.takeIf(video::matches)
        val list = uri.decoded("list").orEmpty()
        val playlistId = direct.matchEntire(path)?.groupValues?.get(1)
            ?: direct.matchEntire(nested)?.groupValues?.get(1)
            ?: album(path, uri)
            ?: if (item != null) {
                context.matchEntire(list)?.groupValues?.get(1)
                    ?: context.matchEntire(nested.substringAfter('/', ""))?.groupValues?.get(1)
            } else null
        val playlist = playlistId?.let { PLAYLIST + it }
        // An open video in a playlist still offers both actions in the UI.
        val canonical = if (item != null) {
            val suffix = if (access.matches(list)) "?list=$list" else ""
            "https://vkvideo.ru/$item$suffix"
        } else playlist ?: channelUrl(uri, path) ?: return null
        return Links.SupportedLink(canonical, original, playlist)
    }
}
