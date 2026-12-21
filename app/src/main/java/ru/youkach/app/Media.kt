package ru.youkach.app

import org.json.JSONObject

class UserProblem(message: String) : Exception(message)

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
    if (obj.optBoolean("is_live") || obj.optString("live_status") in listOf("is_live", "is_upcoming", "post_live")) throw UserProblem("Дождитесь окончания трансляции и обработки записи.")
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
    val hasResolution = known.any { it.first.quality > 0 }
    val options = known.asReversed().filter { !hasResolution || it.first.quality > 0 }
        .sortedByDescending { it.second }.distinctBy { it.first.quality }.map { it.first }.sortedByDescending { it.quality }
    if (options.isEmpty()) throw UserProblem("В публикации нет доступного видео.")
    val title = obj.string("title") ?: obj.string("description") ?: "Видео из ${platformName(url)}"
    return Video(url, title.lineSequence().first().take(180), obj.string("thumbnail"), obj.optInt("duration"), options)
}

private const val NAME_LENGTH = 55

fun cleanName(title: String): String {
    val result = StringBuilder(minOf(NAME_LENGTH, title.length))
    for (c in title) {
        val separator = c == ' ' || c.isISOControl() || c in "\\/:*?\"<>|" ||
            c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'
        if (separator) {
            if (result.isEmpty() || result.last() == ' ') continue
            result.append(' ')
        } else {
            if (result.isEmpty() && c == '.') continue
            result.append(c)
        }
        if (result.length == NAME_LENGTH) break
    }
    while (result.isNotEmpty() && (result.last().isHighSurrogate() || result.last() == ' ' || result.last() == '.')) {
        result.setLength(result.length - 1)
    }
    return result.toString().ifBlank { "YouKach" }
}

fun userError(ex: Exception): String {
    if (ex is UserProblem) return ex.message.orEmpty()
    val msg = generateSequence<Throwable>(ex) { it.cause }.take(6)
        .joinToString(" ") { it.message.orEmpty() }.lowercase()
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
