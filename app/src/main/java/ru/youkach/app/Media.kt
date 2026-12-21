package ru.youkach.app

import org.json.JSONObject
import java.net.URI
import java.util.Locale

class UserProblem(message: String) : Exception(message)

object Links {
    private val pattern = Regex("""(?i)(?:https?://|(?<![\w@./-])(?:(?:www|m|music)\.)?(?:youtube\.com|youtu\.be|instagram\.com)/)[^\s<>"']+""")
    private val youtubeId = Regex("""[a-zA-Z0-9_-]{11}""")
    private val postId = Regex("""[a-zA-Z0-9_-]{5,32}""")

    fun collection(url: String): Boolean = url.startsWith("https://www.youtube.com/") && !url.contains("/watch?")
    fun playlistOf(text: String): String? {
        val link = pattern.find(text.take(8192))?.value ?: return null
        if (extract(link)?.startsWith("https://www.youtube.com/") != true) return null
        val id = link.substringAfter('?',"").split('&').firstOrNull { it.startsWith("list=") }?.drop(5)
        return id?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{8,100}")) }?.let { "https://www.youtube.com/playlist?list=$it" }
    }
    fun extract(text: String): String? =
        pattern.findAll(text.take(8192)).mapNotNull { canonical(it.value.trimEnd('.', ',', '!', '?', ')', ']', '}', '…', '»', ';', ':')) }.firstOrNull()

    private fun canonical(value: String): String? {
        val uri = runCatching { URI(if (value.contains("://")) value else "https://$value") }.getOrNull() ?: return null
        if (uri.rawUserInfo != null || uri.port != -1) return null
        val path = uri.rawPath.trim('/').split('/')
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return null
        val id = when (host) {
            "youtu.be" -> path.singleOrNull()
            "youtube.com", "m.youtube.com", "music.youtube.com" -> when {
                path == listOf("playlist") -> {
                    val list=uri.rawQuery?.split('&')?.firstOrNull { it.startsWith("list=") }?.drop(5) ?: return null
                    if (!list.matches(Regex("[a-zA-Z0-9_-]{8,100}"))) return null
                    return "https://www.youtube.com/playlist?list=$list"
                }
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
            else -> null
        }
        return id?.takeIf(youtubeId::matches)?.let { "https://www.youtube.com/watch?v=$it" }
    }
}

data class Option(
    val selector: String, val quality: Int, val ext: String, val bytes: Long, val silent: Boolean,
    val portrait: Boolean = false
) {
    val label: String get() = when {
        quality <= 0 -> "Исходное"
        portrait -> "${quality}p"
        quality == 1080 -> "1080p · Full HD"
        quality == 720 -> "720p · HD"
        else -> "${quality}p"
    }
}

data class Video(val url: String, val title: String, val cover: String?, val seconds: Int, val options: List<Option>) {
    val platform get() = platformName(url)
    fun preferred(limit: Int) = if (limit == 0) options.first() else options.firstOrNull { it.quality in 1..limit } ?: options.last()
}
fun platformName(url: String) = if (url.startsWith("https://www.instagram.com/")) "Instagram" else "YouTube"

private data class Track(val id: String, val w: Int, val h: Int, val ext: String, val size: Long, val video: Boolean, val audio: Boolean, val avc: Boolean)
private fun JSONObject.string(key: String) = optString(key).takeUnless { it.isBlank() || it == "null" }

fun parseVideo(url: String, data: String): Video {
    val obj = JSONObject(data)
    if (obj.has("entries")) throw UserProblem("Выберите отдельный ролик. Публикации с несколькими файлами пока не поддерживаются.")
    if (obj.optBoolean("is_live") || obj.optString("live_status") == "is_upcoming") throw UserProblem("Дождитесь окончания трансляции.")
    val values = obj.optJSONArray("formats")
    val validId = Regex("[a-zA-Z0-9._-]{1,120}")
    val tracks = (0 until (values?.length() ?: 0)).mapNotNull { i ->
        val f = values!!.optJSONObject(i) ?: return@mapNotNull null
        val id = f.string("format_id")?.takeIf(validId::matches) ?: return@mapNotNull null
        if (f.optBoolean("has_drm") || f.optString("protocol") == "mhtml") return@mapNotNull null
        val ext = f.optString("ext")
        val audio = f.string("acodec") != "none"
        val video = f.string("vcodec") != "none" && ext in listOf("mp4", "webm", "mov", "mkv")
        Track(id, f.optInt("width"), f.optInt("height"), ext, f.optLong("filesize", f.optLong("filesize_approx")), video, audio, f.optString("vcodec").startsWith("avc"))
    }
    val audio = tracks.filter { it.audio && !it.video && it.ext in listOf("m4a","webm","mp4","opus") }
    val choices = tracks.filter { it.video }.map { v ->
        val a = if (v.audio) null else audio.lastOrNull {
            if (v.ext == "mp4") it.ext in listOf("m4a","mp4") else it.ext in listOf("webm","opus")
        } ?: audio.lastOrNull()
        val out = when {
            a == null -> v.ext
            v.ext == "mp4" && a.ext in listOf("m4a","mp4") -> "mp4"
            v.ext == "webm" && a.ext in listOf("webm","opus") -> "webm"
            else -> "mkv"
        }
        val dim = if (v.h > 0 && v.w > 0) minOf(v.w, v.h) else v.h
        val size = if (a == null) v.size else if (a.size > 0 && v.size > 0) a.size + v.size else 0L
        val option = Option(v.id + (a?.let { "+${it.id}" } ?: ""), dim, out, size, !v.audio && a == null, v.w in 1 until v.h)
        val rank = (if (out == "mp4") 8 else 0) + (if (v.avc) 4 else 0) + (if (v.audio) 1 else 0)
        option to rank
    }
    val sound = choices.any { !it.first.silent }
    val known = choices.filter { !sound || !it.first.silent }
    val options = known.asReversed().filter { it.first.quality > 0 || known.none { pair -> pair.first.quality > 0 } }
        .sortedByDescending { it.second }.distinctBy { it.first.quality }.map { it.first }.sortedByDescending { it.quality }
    if (options.isEmpty()) throw UserProblem("В публикации нет доступного видео.")
    val title = obj.string("title") ?: obj.string("description") ?: "Видео из ${platformName(url)}"
    return Video(url, title.lineSequence().first().take(180), obj.string("thumbnail"), obj.optInt("duration"), options)
}

fun cleanName(title: String): String {
    val text = title.replace(Regex("""[\p{Cc}\\/:*?"<>|\u202A-\u202E\u2066-\u2069]"""), " ").replace(Regex("""\s+""")," ").trim(' ','.')
    return text.take(55).trimEnd { it.isHighSurrogate() || it==' ' || it=='.' }.ifBlank { "YouKach" }
}

fun userError(ex: Exception): String {
    if (ex is UserProblem) return ex.message.orEmpty()
    val msg = ex.message.orEmpty().lowercase()
    return when {
        "no space" in msg || "enospc" in msg -> "Недостаточно места. Освободите память и повторите."
        "rate-limit" in msg || "429" in msg -> "Слишком много запросов. Попробуйте позже."
        "login" in msg || "log in" in msg || "sign in" in msg || "private" in msg || "cookies" in msg -> "Доступ ограничен или требуется вход в аккаунт."
        "unsupported url" in msg || "no video" in msg -> "В этой публикации нет доступного видео."
        "403" in msg || "forbidden" in msg -> "Площадка отклонила запрос. Проверьте доступ к ролику или попробуйте позже."
        "unavailable" in msg || "not available" in msg || "404" in msg -> "Видео или выбранное качество недоступно. Проверьте ссылку заново."
        "timeout" in msg || "timed out" in msg || "network" in msg || "resolve" in msg || "urlopen" in msg || "connection" in msg -> "Нет соединения с площадкой. Проверьте интернет и повторите."
        "ffmpeg" in msg -> "Не удалось объединить дорожки. Попробуйте другое качество."
        else -> "Не удалось обработать видео. Проверьте ссылку и повторите."
    }
}
