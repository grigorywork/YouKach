package ru.youkach.app

import java.net.URI
import java.util.Locale

object Links {
    internal const val INPUT_LIMIT = 8192
    private val pattern = Regex("""(?i)(?:https?://|(?<![\w@./-])(?:[a-z0-9-]{1,64}\.){1,5}[a-z]{2,12}/)[^\s\p{Z}\u200B<>"'«»“”]+""")
    private val invisible = Regex("""[\u200E\u200F\u202A-\u202E\u2066-\u2069\uFEFF]""")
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

    fun collection(url: String): Boolean = url.startsWith("https://www.youtube.com/") && !url.contains("/watch?")
    private val playlistId = Regex("[A-Za-z0-9_-]{8,100}")
    private data class SupportedLink(val canonical: String, val uri: URI, val original: String)

    private fun URI.playlist(): String? {
        val list = rawQuery?.split('&')?.firstOrNull { it.startsWith("list=") }?.drop(5)
        return list?.takeIf(playlistId::matches)?.let { "https://www.youtube.com/playlist?list=$it" }
    }

    private fun firstSupported(text: String): SupportedLink? {
        for (match in pattern.findAll(text.take(INPUT_LIMIT).replace(invisible, ""))) {
            val value = match.value.trimEnd('.', ',', '!', '?', ')', ']', '}', '…', '»', ';', ':')
            val uri = runCatching { URI(if (value.contains("://")) value else "https://$value") }
                .getOrNull() ?: continue
            val link = runCatching { canonical(uri) }.getOrNull() ?: continue
            return SupportedLink(link, uri, value)
        }
        return null
    }

    fun firstPasted(values: Sequence<CharSequence?>): String? =
        values.filterNotNull().firstNotNullOfOrNull { text ->
            firstSupported(text.take(INPUT_LIMIT).toString())?.original
        }

    fun playlistOf(text: String): String? {
        if ("list=" !in text) return null
        val link = firstSupported(text) ?: return null
        if (!link.canonical.startsWith("https://www.youtube.com/")) return null
        return link.uri.playlist()
    }

    fun extract(text: String): String? {
        // A catalog already emits this exact URL. All shared text still uses the general parser.
        if (text.startsWith(WATCH) && isVideoId(text, WATCH.length)) return text
        return firstSupported(text)?.canonical
    }

    private fun canonical(uri: URI): String? {
        if (uri.rawUserInfo != null || uri.port != -1) return null
        val path = uri.rawPath.trim('/').split('/')
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return null
        val id = when (host) {
            "youtu.be" -> path.singleOrNull()
            "youtube.com", "m.youtube.com", "music.youtube.com" -> when {
                path == listOf("playlist") -> return uri.playlist()
                path[0].startsWith("@") || path[0] in listOf("channel","c","user") -> {
                    val count = if (path[0].startsWith("@")) 1 else 2
                    if(path.size !in count..count+1 || path.size>count && path.last() !in listOf("videos","shorts","streams","featured")) return null
                    val key = java.net.URLDecoder.decode(path[count-1].removePrefix("@"),"UTF-8")
                    if (!Regex("""[\p{L}\p{N}_.-]{1,100}""").matches(key) || key=="." || key=="..") return null
                    val part = (if (path.size > count && path.last()=="featured") path.dropLast(1) else path).joinToString("/")
                    return URI("https://www.youtube.com/$part").toASCIIString()
                }
                path == listOf("watch") -> uri.rawQuery?.split('&')?.firstOrNull { it.startsWith("v=") }?.drop(2)
                path.size == 2 && path.first() in listOf("shorts","embed","live") -> path.last()
                else -> null
            }
            "instagram.com", "m.instagram.com" -> {
                val parts = if (path.size == 3 && path[0].matches(Regex("[A-Za-z0-9_.]+"))) path.drop(1) else path
                if (parts.size != 2 || parts.first() !in listOf("p","reel","reels","tv") || !postId.matches(parts.last())) return null
                val prefix = if (parts.first() == "reels") "reel" else parts.first()
                return "https://www.instagram.com/$prefix/${parts.last()}/"
            }
            else -> return VideoSites.canonical(uri, host)
        }
        return id?.takeIf { isVideoId(it) }?.let { WATCH + it }
    }
}
