package ru.youkach.app

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

// All three editions can extract sound from these containers. Never count the encoder's
// temporary output towards the source offset or the amount downloaded.
internal val audioSources = setOf("mp3","m4a","mp4","webm","mkv","mov","opus","ogg","oga","mka",
    "aac","flac","wav","m4v","ts","weba")

/** Only compare stable fields. CDN addresses and tokens expire independently of the media. */
internal object Resume {
    const val FILE = "clip.resume"
    const val SIGNATURE = "YK1|%(format_id)j|%(id)j|%(width)s|%(height)s|%(vcodec)j|%(acodec)j|%(filesize)s|%(requested_formats.0.filesize)s|%(requested_formats.1.filesize)s|%(protocol)j"

    private fun parts(directory: File) = directory.listFiles().orEmpty().filter {
        it.name.startsWith("clip.") && it.name != FILE &&
            Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS)
    }

    fun bytes(directory: File): Long = parts(directory).sumOf {
        if (it.name.startsWith("clip.audio.")) 0L
        else if (it.name.endsWith(".part") || it.extension in audioSources) it.length() else 0L
    }

    /** yt-dlp appends the signature before writing the first byte. No time-based eviction. */
    fun expected(directory: File): String? {
        val record = File(directory, FILE)
        if (parts(directory).none { it.length() > 0 }) {
            Files.deleteIfExists(record.toPath())
            return null
        }
        if (!Files.isRegularFile(record.toPath(), LinkOption.NOFOLLOW_LINKS) || record.length() !in 1..1_048_576)
            throw UserProblem("Не удалось проверить сохранённую часть. Для загрузки заново отмените её и добавьте ссылку.")
        val saved = record.bufferedReader().use { it.readLine() }
        if (saved == null || !saved.startsWith("YK1|") || saved.length > 8192) throw mismatch()
        return saved
    }

    fun selector(task: Transfer, signature: String?): String {
        val original = signature?.substringAfter("YK1|")?.substringBefore('|')?.removeSurrounding("\"")
        if (original != null && validSelection(original)) return original
        if (task.isAudio) return if (task.isMp3) AUDIO_MP3_FILTER else AUDIO_FILTER
        return if (task.selector == "auto") autoSelector(task.quality) else task.selector
    }

    fun verify(expected: String, fresh: String?) {
        if (fresh != expected) throw mismatch()
    }

    private fun mismatch() = UserProblem("Параметры видео изменились. Скачанная часть сохранена. Проверьте ссылку перед загрузкой заново.")
}
