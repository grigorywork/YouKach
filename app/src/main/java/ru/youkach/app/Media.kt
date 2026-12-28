package ru.youkach.app

class UserProblem(message: String) : Exception(message)

// A mode for a collection, kept separate from the user's positive video quality cap.
internal const val AUDIO_LIMIT = -1
internal const val AUDIO_SELECTOR = "audio"
internal const val AUDIO_FILTER = "ba[ext=m4a]/ba/b"
internal const val AUDIO_MP3_LIMIT = -2
internal const val AUDIO_MP3_SELECTOR = "audio_mp3"
internal const val AUDIO_MP3_FILTER = "ba/b"
internal fun isAudioLimit(limit: Int) = limit == AUDIO_LIMIT || limit == AUDIO_MP3_LIMIT
internal fun audioOption(bytes: Long = 0L, mp3: Boolean = false) =
    if (mp3) Option(AUDIO_MP3_SELECTOR, 0, "mp3", bytes, false)
    else Option(AUDIO_SELECTOR, 0, "m4a", bytes, false)

data class Option(
    val selector: String, val quality: Int, val ext: String, val bytes: Long, val silent: Boolean,
    val portrait: Boolean = false
) {
    val isAudio get() = ext == "m4a" || ext == "mp3"
    val label: String get() = when {
        isAudio -> "Аудио " + ext.uppercase()
        quality <= 0 -> "Исходное"
        portrait -> "${quality}p"
        quality == 1080 -> "1080p · Full HD"
        quality == 720 -> "720p · HD"
        else -> "${quality}p"
    }
}

data class Video(val url: String, val title: String, val cover: String?, val seconds: Int, val options: List<Option>, val audio: Option? = null) {
    val platform get() = platformName(url)
    fun preferred(limit: Int): Option = when {
        audio != null && limit == AUDIO_MP3_LIMIT -> audioOption(mp3 = true)
        audio != null && (options.isEmpty() || limit == AUDIO_LIMIT) -> audio
        limit <= 0 -> options.first()
        else -> options.firstOrNull { it.quality in 1..limit } ?: options.last()
    }
}

/** A selection is one or two opaque ids, never an expression or command option. */
internal fun validFormatId(value: String, start: Int = 0, end: Int = value.length): Boolean {
    if (start < 0 || end > value.length || end - start !in 1..120) return false
    for (i in start until end) {
        val c = value[i]
        if (c in '0'..'9' || c in 'a'..'z' || c in 'A'..'Z' || c == '_') continue
        if (i == start || (c != '.' && c != '-')) return false
    }
    return true
}

internal fun validSelection(value: String): Boolean {
    if (value.length !in 1..241) return false
    val split = value.indexOf('+')
    if (split < 0) return validFormatId(value)
    return validFormatId(value, end = split) && validFormatId(value, start = split + 1)
}

internal fun displayTitle(value: String): String {
    val end = minOf(value.length, 180)
    var limit = end
    for (i in 0 until end) if (value[i] == '\n' || value[i] == '\r') {
        limit = i
        break
    }
    if (limit > 0 && value[limit - 1].isHighSurrogate()) limit--
    val line = value.substring(0, limit)
    val visible = if (line.any(::hiddenControl)) line.filterNot(::hiddenControl) else line
    // A description can become a notification or a public filename. Keep the text before any web link.
    if ("://" !in visible) return visible
    val link = webLink.find(visible) ?: return visible
    return visible.substring(0, link.range.first).trimEnd()
}

private val webLink = Regex("""https?://""", RegexOption.IGNORE_CASE)

private fun hiddenControl(c: Char): Boolean = c.isISOControl() || invisible(c)
internal fun invisible(c: Char): Boolean = c in '\u202A'..'\u202E' ||
    c in '\u2066'..'\u2069' || c in '\u200E'..'\u200F' || c == '\uFEFF'

/** Official handoff only. Never return this target from Links.extract or pass it to the downloader. */
fun yandexMusicLink(text: String): String? = Links.officialMusic(text)?.canonical

fun parseVideo(url: String, data: String): Video = VideoInfoReader.read(url, data)

private const val NAME_LENGTH = 55

fun cleanName(title: String): String {
    val result = StringBuilder(minOf(NAME_LENGTH, title.length))
    for (c in title) {
        val separator = c == ' ' || hiddenControl(c) || c in "\\/:*?\"<>|"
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

// Numeric video IDs and filenames can contain the same digits as a status code.
private val statusLine = Regex(
    """(?im)(?:^|\b(?:http(?:/[0-9](?:\.[0-9])?)?(?: error)?\s+|failed:\s*|status(?: code)?[: ]\s*))([45][0-9]{2})(?=$|[\s:),])"""
)
internal fun httpStatus(message: String): Int? = statusLine.find(message)?.groupValues?.get(1)?.toInt()

fun userError(ex: Exception): String {
    if (ex is UserProblem) return ex.message.orEmpty()
    val msg = generateSequence<Throwable>(ex) { it.cause }.take(6)
        .joinToString("\n") { it.message.orEmpty() }.lowercase()
    val status = httpStatus(msg)
    return when {
        "no space" in msg || "enospc" in msg -> "Недостаточно места. Освободите память и повторите."
        status == 429 || "rate-limit" in msg || "too many requests" in msg -> "Слишком много запросов. Попробуйте позже."
        status == 401 || "unauthorized" in msg || "login" in msg || "log in" in msg || "sign in" in msg ||
            "private" in msg || "cookies" in msg -> "Доступ ограничен или требуется вход в аккаунт."
        "no audio" in msg || "no suitable audio" in msg -> "У этой записи нет доступной звуковой дорожки."
        "unsupported url" in msg || "no video" in msg -> "В этой публикации нет доступного видео."
        status == 403 || "forbidden" in msg -> "Площадка отклонила запрос. Проверьте доступ к ролику или попробуйте позже."
        "unavailable" in msg || "not available" in msg || status == 404 -> "Видео или выбранное качество недоступно. Проверьте ссылку заново."
        "timeout" in msg || "timed out" in msg || "network" in msg || "resolve" in msg || "urlopen" in msg || "connection" in msg -> "Нет соединения с площадкой. Проверьте интернет и повторите."
        "ffmpeg" in msg -> "Не удалось объединить дорожки. Попробуйте другое качество."
        else -> "Не удалось обработать видео. Проверьте ссылку и повторите."
    }
}
