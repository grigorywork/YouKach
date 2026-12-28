package ru.youkach.app

import java.net.URI
import java.util.Locale
import java.util.regex.Pattern

internal fun URI.webHost(): String? {
    if (!scheme.equals("https", true) && !scheme.equals("http", true)) return null
    if (host == null || !host.equals(rawAuthority, true)) return null
    return host.lowercase(Locale.ROOT).removePrefix("www.")
}

/** Match raw parameter boundaries without treating encoded separators as syntax. */
internal fun URI.parameter(name: String): String? {
    val query = rawQuery ?: return null
    var start = 0
    while (start < query.length) {
        val end = query.indexOf('&', start).let { if (it < 0) query.length else it }
        val separator = start + name.length
        if (separator < end && query[separator] == '=' && query.startsWith(name, start)) {
            return query.substring(separator + 1, end)
        }
        start = end + 1
    }
    return null
}

object Links {
    internal const val INPUT_LIMIT = 8192

    // Completed files open by local URI. Neither signed links nor Disk share IDs are needed for that.
    internal fun historySource(url: String): String = when {
        url.startsWith("https://vkvideo.ru/") -> url.substringBefore('?')
        url.startsWith("https://vk.com/video_ext.php?") -> url.substringBefore("&hash=")
        url.startsWith("https://disk.") || url.startsWith("https://yadi.sk/") -> "https://disk.yandex.ru/"
        else -> url
    }

    private val prefix = Pattern.compile("""(?i)https?://|(?<![\w@./-])(?:[a-z0-9-]{1,64}\.){1,5}[a-z]{2,12}/""")
    private fun separator(c: Char): Boolean = when (c) {
        in '\t'..'\r', ' ', '<', '>', '"', '\'', '«', '»', '“', '”', '\u200B' -> true
        else -> c >= '\u00A0' && Character.isSpaceChar(c)
    }

    private val primary = setOf("youtu.be", "youtube.com", "m.youtube.com", "music.youtube.com",
        "instagram.com", "m.instagram.com")
    private val channelTypes = setOf("channel", "c", "user")
    private val channelPages = setOf("videos", "shorts", "streams", "featured")
    private val videoTypes = setOf("shorts", "embed", "live")
    private val postTypes = setOf("p", "reel", "reels", "tv")
    private val userName = Regex("[A-Za-z0-9_.]+")
    private val channelKey = Regex("""[\p{L}\p{N}_.-]{1,100}""")
    internal const val WATCH = "https://www.youtube.com/watch?v="
    private const val VIDEO_ID_LENGTH = 11

    internal fun isVideoId(value: String, offset: Int = 0): Boolean {
        if (offset < 0 || value.length - offset != VIDEO_ID_LENGTH) return false
        for (i in offset until value.length) {
            val c = value[i]
            if (c !in 'a'..'z' && c !in 'A'..'Z' && c !in '0'..'9' && c != '_' && c != '-') return false
        }
        return true
    }

    private val postId = Regex("""[a-zA-Z0-9_-]{5,32}""")

    internal fun isPlaylist(url: String) = VideoCollections.isPlaylist(url)
    fun collection(url: String) = VideoCollections.collection(url)

    private val playlistId = Regex("[A-Za-z0-9_-]{8,100}")
    internal class SupportedLink(val canonical: String, val original: String, val playlist: String?)

    private fun URI.playlist(): String? {
        val list = parameter("list")
        return list?.takeIf(playlistId::matches)?.let { "https://www.youtube.com/playlist?list=$it" }
    }

    private val musicPath = Regex("/(?:album/[0-9]{1,20}(?:/track/[0-9]{1,20})?|track/[0-9]{1,20}|users/[A-Za-z0-9_@.-]{1,100}/playlists/[0-9]{1,20}|playlists/[A-Za-z0-9_-][A-Za-z0-9_.-]{0,149})/?")

    internal fun firstSupported(text: String) = parse(text, official = false)
    internal fun officialMusic(text: String) = parse(text, official = true)
    private fun parse(text: String, official: Boolean): SupportedLink? {
        val bounded = text.take(INPUT_LIMIT)
        if ('/' !in bounded) return null
        val clean = if (bounded.any { it >= '\u200E' && invisible(it) }) bounded.filterNot(::invisible) else bounded
        val matcher = prefix.matcher(clean)
        var end = 0
        while (end < clean.length && matcher.find(end)) {
            end = matcher.end()
            while (end < clean.length && !separator(clean[end])) end++
            if (end == matcher.end()) continue
            val value = clean.substring(matcher.start(), end).trimEnd { it in ".,!?)]}…»;:" }
            val uri = runCatching { URI(if (value.contains("://")) value else "https://$value") }
                .getOrNull() ?: continue
            val host = uri.webHost() ?: continue
            if (official) {
                val path = uri.rawPath ?: continue
                if (host != "music.yandex.ru" || !musicPath.matches(path) ||
                    path.startsWith("/users/./") || path.startsWith("/users/../")) continue
                val safe = "https://music.yandex.ru" + path.trimEnd('/')
                return SupportedLink(safe, safe, null)
            }
            if (host in VkLinks.hosts) {
                val parsed = runCatching { VkLinks.parse(uri, value) }.getOrNull() ?: continue
                return parsed
            }
            val link = runCatching { VideoCollections.canonical(uri, host) ?: canonical(uri, host) }.getOrNull() ?: continue
            val playlist = when {
                isPlaylist(link) -> link
                link.startsWith("https://www.youtube.com/") -> uri.playlist()
                else -> null
            }
            return SupportedLink(link, value, playlist)
        }
        return null
    }

    internal fun firstPasted(values: Sequence<CharSequence?>): SupportedLink? {
        for (text in values) if (text != null) {
            val value = text.take(INPUT_LIMIT).toString()
            (firstSupported(value) ?: officialMusic(value))?.let { return it }
        }
        return null
    }


    fun extract(text: String): String? {
        // A catalog already emits this exact URL. All shared text still uses the general parser.
        if (text.startsWith(WATCH) && isVideoId(text, WATCH.length)) return text
        return firstSupported(text)?.canonical
    }

    private fun canonical(uri: URI, host: String): String? {
        if (host !in primary) return VideoSites.canonical(uri, host)
        val path = uri.rawPath.trim('/').split('/')
        val id = when (host) {
            "youtu.be" -> path.singleOrNull()
            "youtube.com", "m.youtube.com", "music.youtube.com" -> when {
                path.singleOrNull() == "playlist" -> return uri.playlist()
                path[0].startsWith("@") || path[0] in channelTypes -> {
                    val count = if (path[0].startsWith("@")) 1 else 2
                    if(path.size !in count..count+1 || path.size>count && path.last() !in channelPages) return null
                    val key = java.net.URLDecoder.decode(path[count-1].removePrefix("@"),"UTF-8")
                    if (!channelKey.matches(key) || key=="." || key=="..") return null
                    val part = (if (path.size > count && path.last()=="featured") path.dropLast(1) else path).joinToString("/")
                    return URI("https://www.youtube.com/$part").toASCIIString()
                }
                path.singleOrNull() == "watch" -> uri.parameter("v")
                path.size == 2 && path.first() in videoTypes -> path.last()
                else -> null
            }
            "instagram.com", "m.instagram.com" -> {
                val parts = if (path.size == 3 && userName.matches(path[0])) path.drop(1) else path
                if (parts.size != 2 || parts.first() !in postTypes || !postId.matches(parts.last())) return null
                val prefix = if (parts.first() == "reels") "reel" else parts.first()
                return "https://www.instagram.com/$prefix/${parts.last()}/"
            }
            else -> return null
        }
        return id?.takeIf { isVideoId(it) }?.let { WATCH + it }
    }
}
