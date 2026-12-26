package ru.youkach.app

import java.net.URI
import java.util.Locale

/** Public list URLs accepted by the bundled TikTok and Instagram extractors. */
internal object SocialCollections {
    private const val TIKTOK = "https://www.tiktok.com/"
    private const val INSTAGRAM = "https://www.instagram.com/"
    private val hosts = setOf("tiktok.com", "m.tiktok.com", "instagram.com", "m.instagram.com")
    private val tiktokUser = Regex("""@[A-Za-z0-9_.-]{1,128}""")
    private val tiktokId = Regex("""[1-9][0-9]{0,22}""")
    private val instagramUser = Regex("""[A-Za-z0-9_][A-Za-z0-9_.]{0,28}[A-Za-z0-9_]""")
    private val tag = Regex("""[\p{L}\p{N}_]{1,100}""")
    private val shortcode = Regex("""[A-Za-z0-9_-]{5,32}""")
    private val reserved = setOf(
        "about", "accounts", "ads", "api", "archive", "ar", "blog", "business", "challenge",
        "channels", "contact", "create", "developer", "developers", "direct", "directory",
        "emails", "explore", "graphql", "help", "home", "igtv", "legal", "login", "logout",
        "nametag", "oauth", "privacy", "professional_dashboard", "reel", "reels", "search",
        "settings", "share", "shop", "stories", "tags", "terms", "tv", "web"
    )

    private fun URI.webHost(): String? {
        if (!scheme.equals("https", true) && !scheme.equals("http", true)) return null
        if (host == null || !host.equals(rawAuthority, true)) return null
        return host.lowercase(Locale.ROOT).removePrefix("www.")
    }

    private fun account(name: String) = tiktokUser.matches(name) && !name.endsWith('.')
    private fun profile(name: String) = instagramUser.matches(name) && ".." !in name &&
        name.lowercase(Locale.ROOT) !in reserved

    fun canonical(uri: URI, host: String): String? {
        if (host !in hosts || host != uri.webHost() || uri.rawPath.length > 1024) return null
        val path = uri.rawPath.removePrefix("/").removeSuffix("/")
        if (host == "tiktok.com" || host == "m.tiktok.com") {
            val user = path.substringBefore('/')
            if (!account(user)) return null
            if (path == user) return TIKTOK + user
            // A creator's /playlist/ and a public /collection/ are different lists.
            if (!path.startsWith("$user/collection/")) return null
            val slug = path.substringAfter("/collection/")
            if ('/' in slug || !tiktokId.matches(slug.substringAfterLast('-', ""))) return null
            val title = uri.path.substringAfter("/collection/").substringBeforeLast('-')
            if (title.isBlank() || title.any { it in "/\\%?#" || it.isISOControl() || it == '\uFFFD' }) return null
            return URI(TIKTOK + path).toASCIIString().takeIf { it.length <= 1024 }
        }
        if (path.startsWith("explore/tags/")) {
            if (path.contains("%2F", ignoreCase = true)) return null
            val name = uri.path.removePrefix("/explore/tags/").removeSuffix("/")
            return if (tag.matches(name)) URI("${INSTAGRAM}explore/tags/$name/").toASCIIString() else null
        }
        // The user extractor returns videos from the profile, not a separate Reels-only list.
        val name = path.removeSuffix("/reels")
        return if (profile(name)) "$INSTAGRAM$name/" else null
    }

    fun isChannel(url: String): Boolean = when {
        url.startsWith(TIKTOK) -> account(url.removePrefix(TIKTOK))
        url.startsWith(INSTAGRAM) -> profile(url.removePrefix(INSTAGRAM).removeSuffix("/"))
        else -> false
    }

    fun isPlaylist(url: String): Boolean {
        if (!(url.startsWith(TIKTOK) && "/collection/" in url || url.startsWith("${INSTAGRAM}explore/tags/"))) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        return canonical(uri, uri.webHost() ?: return false) == url
    }

    /** Flat metadata is untrusted. Never pass through a redirect, CDN link or another list. */
    fun entryUrl(source: String, id: String, candidate: String?): String? {
        val channel = isChannel(source)
        if (!channel && !isPlaylist(source)) return null
        val tiktok = source.startsWith(TIKTOK)
        val validId = if (tiktok) tiktokId else shortcode
        if (!validId.matches(id)) return null
        if (candidate.isNullOrBlank()) {
            if (!tiktok) return "${INSTAGRAM}p/$id/"
            val owner = if (channel) source.removePrefix(TIKTOK) else "share"
            return "$TIKTOK$owner/video/$id"
        }
        if (candidate.length > 2048) return null
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val host = uri.webHost() ?: return null
        if (tiktok) {
            if (host != "tiktok.com" && host != "m.tiktok.com") return null
            return VideoSites.canonical(uri, host)?.takeIf { it.endsWith("/video/$id") }
        }
        if (host != "instagram.com" && host != "m.instagram.com") return null
        val parts = uri.rawPath.removePrefix("/").removeSuffix("/").split('/')
        if (parts.size != 2 && !(parts.size == 3 && profile(parts.first()))) return null
        if (parts.last() != id) return null
        val type = when (val kind = parts[parts.size - 2]) {
            "p", "tv", "reel" -> kind
            "reels" -> "reel"
            else -> return null
        }
        return "$INSTAGRAM$type/$id/"
    }
}
