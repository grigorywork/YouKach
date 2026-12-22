package ru.youkach.app

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** Only pass standalone video URLs to the single-video engine. Never forward arbitrary redirects. */
internal object VideoSites {
    private val rutube = Regex("""(?:live/)?video/([a-z0-9]{32})|(?:shorts|(?:play/)?embed|video/embed)/([a-z0-9]{32})""")
    private val rutubeEmbed = Regex("""(?:video|play)/embed/([0-9]{1,20})""")
    private val vkVideo = Regex("""(?:video|clip)-?[0-9]{1,20}_[0-9]{1,20}""")
    private val vkList = Regex("""(?:[0-9a-f]{1,128}|ln-[A-Za-z0-9]{1,128})""")
    private val owner = Regex("""-?[0-9]{1,20}""")
    private val number = Regex("""[0-9]{1,20}""")
    private val okVideo = Regex("""(?:video|videoembed|web-api/video/moviePlayer|shorts|live)/([0-9]{1,20}(?:-[0-9]+)?)""")
    private val okId = Regex("""[0-9]{1,20}(?:-[0-9]+)?""")
    private val mailEmbed = Regex("""(?:video/embed|\+/video/meta)/([0-9]{1,20})""")
    private val mailVideo = Regex("""(?:videos/embed/)?([a-zA-Z0-9_-][a-zA-Z0-9_.-]{0,99}/[a-zA-Z0-9_-][a-zA-Z0-9_.-]{0,99})/(?:video/(?:embed/)?)?([a-zA-Z0-9_-][a-zA-Z0-9_.-]{0,149}/[0-9]{1,20})(?:\.html)?""")
    private val tiktok = Regex("""(@[a-zA-Z0-9_.-]{1,128}|share)/video/([0-9]{1,23})""")
    private val tiktokEmbed = Regex("""(?:embed(?:/v2)?|v|video|player/v1)/([0-9]{1,23})(?:\.html)?""")
    private val shortCode = Regex("""[a-zA-Z0-9_]{5,64}""")
    private val dzenVideo = Regex("""(?:video/watch|watch|(?:video/)?shorts)/([a-z0-9-]{8,100})""")
    private val dzenStory = Regex("""(?:video/)?media/(?:id/[A-Za-z0-9_-]+/|[A-Za-z0-9_-]+/)?(?:[a-z0-9-]+-)?[a-z0-9]{16,64}""")
    private val yandexPreview = Regex("""video/(?:touch/)?preview/([0-9]{1,20})""")
    private val yandexStream = Regex("""(?:[a-f0-9]{32}|[a-zA-Z0-9_-]{12})""")
    private val disk = Regex("""[di]/[a-zA-Z0-9_-]{5,180}""")
    private val diskHash = Regex("""(?:[a-zA-Z0-9_+=-]|%[a-fA-F0-9]{2}){8,512}""")
    private val diskDomain = Regex("""(?:yadi\.sk|disk\.(?:360\.)?yandex\.(?:ru|com|by|kz|uz|az|am|com\.tr))""")
    private val yandexHosts = setOf("ya.ru", "yandex.ru", "yandex.com", "yandex.kz", "yandex.by", "yandex.uz")
    private val previewPaths = setOf("video", "video/preview", "video/search", "video/touch/preview", "video/touch/search")

    private fun URI.parameter(name: String): String? =
        rawQuery?.splitToSequence('&')?.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')

    private fun vk(uri: URI, path: String): String? {
        if (path == "video_ext.php") {
            val user = uri.parameter("oid")?.takeIf(owner::matches) ?: return null
            val id = uri.parameter("id")?.takeIf(number::matches) ?: return null
            val hash = uri.parameter("hash")?.takeIf(shortCode::matches)
            return "https://vk.com/video_ext.php?oid=$user&id=$id" + (hash?.let { "&hash=$it" } ?: "")
        }
        val nested = uri.parameter("z")?.let { URLDecoder.decode(it, "UTF-8") }?.substringBefore('/')
        val item = nested?.takeIf(vkVideo::matches) ?: path.takeIf(vkVideo::matches) ?: return null
        val list = uri.parameter("list")?.takeIf(vkList::matches)
        return "https://vkvideo.ru/$item" + (list?.let { "?list=$it" } ?: "")
    }

    private fun mail(uri: URI, path: String): String? {
        mailEmbed.matchEntire(path)?.let { return "https://my.mail.ru/video/embed/" + it.groupValues[1] }
        val fragment = uri.rawFragment
        val key = if (path.startsWith("video/") && fragment?.startsWith("video=") == true)
            fragment.removePrefix("video=").trimStart('/').substringBefore('&') else path
        val match = mailVideo.matchEntire(key) ?: return null
        return "https://my.mail.ru/" + match.groupValues[1] + "/video/" + match.groupValues[2] + ".html"
    }

    private fun yandex(uri: URI, path: String): String? {
        val film = yandexPreview.matchEntire(path)?.groupValues?.get(1)
            ?: if (path in previewPaths) uri.parameter("filmId")?.takeIf(number::matches) else null
        if (film != null) return "https://yandex.ru/video/preview/$film"
        if (path !in listOf("", "portal/efir", "portal/video", "efir", "video")) return null
        val id = uri.parameter("stream_id")?.takeIf(yandexStream::matches) ?: return null
        return "https://yandex.ru/portal/video?stream_id=$id"
    }

    fun canonical(uri: URI, host: String): String? {
        val path = uri.rawPath.trim('/')
        return when (host) {
            "rutube.ru", "m.rutube.ru" -> when {
                rutube.matches(path) -> "https://rutube.ru/video/" + path.substringAfterLast('/') + "/"
                rutubeEmbed.matches(path) -> "https://rutube.ru/play/embed/" + path.substringAfterLast('/')
                else -> null
            }
            "vk.com", "vk.ru", "vkvideo.ru", "m.vk.com", "m.vk.ru", "m.vkvideo.ru",
            "new.vk.com", "vksport.vk.com" -> vk(uri, path)
            "my.mail.ru", "m.my.mail.ru", "videoapi.my.mail.ru", "video.mail.ru" -> mail(uri, path)
            "ok.ru", "m.ok.ru", "odnoklassniki.ru", "m.odnoklassniki.ru" -> {
                val id = if (path == "dk") uri.parameter("st.mvId")?.takeIf(okId::matches)
                    else okVideo.matchEntire(path)?.groupValues?.get(1)
                id?.let { "https://ok.ru/video/$it" }
            }
            "tiktok.com", "m.tiktok.com" -> when {
                tiktok.matches(path) -> "https://www.tiktok.com/$path"
                tiktokEmbed.matches(path) -> "https://www.tiktok.com/share/video/" + path.substringAfterLast('/').removeSuffix(".html")
                path.startsWith("t/") && shortCode.matches(path.drop(2)) -> "https://www.tiktok.com/$path/"
                else -> null
            }
            "vm.tiktok.com", "vt.tiktok.com" -> path.takeIf(shortCode::matches)?.let { "https://$host/$it/" }
            "dzen.ru", "m.dzen.ru", "zen.yandex.ru" -> when {
                dzenVideo.matches(path) -> "https://dzen.ru/video/watch/" + path.substringAfterLast('/')
                dzenStory.matches(path) -> "https://dzen.ru/$path"
                else -> null
            }
            in yandexHosts -> yandex(uri, path)
            "frontend.vh.yandex.ru" -> if (path.startsWith("player/") && yandexStream.matches(path.drop(7)))
                "https://yandex.ru/portal/video?stream_id=" + path.drop(7) else null
            else -> if (diskDomain.matches(host)) when {
                disk.matches(path) -> "https://$host/$path"
                path == "public" -> uri.parameter("hash")?.takeIf(diskHash::matches)?.let { "https://$host/public?hash=$it" }
                else -> null
            } else null
        }
    }

    private val covers = setOf(
        "ytimg.com", "ggpht.com", "cdninstagram.com", "fbcdn.net", "rutube.ru", "rutubelist.ru",
        "vkuserphoto.ru", "vkuserlive.net", "userapi.com", "vkuser.net", "vkvideo.ru",
        "mycdn.me", "okcdn.ru", "imgsmail.ru", "img.mail.ru", "yandex.net", "yastatic.net",
        "dzeninfra.ru", "tiktokcdn.com", "tiktokcdn-us.com", "tiktokcdn-eu.com", "tiktokv.com"
    )
    fun coverHost(value: String): Boolean {
        val host = value.lowercase(Locale.ROOT)
        return covers.any { host == it || host.endsWith(".$it") }
    }
}

fun platformName(url: String): String {
    val host = url.substringAfter("://", "").substringBefore('/').lowercase(Locale.ROOT).removePrefix("www.").removePrefix("m.")
    return when (host) {
        "youtube.com", "youtu.be", "music.youtube.com" -> "YouTube"
        "instagram.com" -> "Instagram"
        "rutube.ru" -> "RUTUBE"
        "vkvideo.ru", "vk.com", "vk.ru" -> "VK Видео"
        "my.mail.ru", "video.mail.ru", "videoapi.my.mail.ru" -> "Mail.ru"
        "ok.ru", "odnoklassniki.ru" -> "Одноклассники"
        "tiktok.com", "vm.tiktok.com", "vt.tiktok.com" -> "TikTok"
        "dzen.ru", "zen.yandex.ru" -> "Дзен"
        "ya.ru", "yandex.ru", "frontend.vh.yandex.ru" -> "Яндекс Видео"
        else -> if (host == "yadi.sk" || host.startsWith("disk.")) "Яндекс Диск" else "Видео"
    }
}
