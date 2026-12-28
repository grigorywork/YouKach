package ru.youkach.app

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonToken
import java.io.IOException

/** Read only the fields needed for inspection. Never materialize fragments, headers or subtitles. */
internal object VideoInfoReader {
    private val factory = JsonFactory()
    private val videoTypes = setOf("mp4", "webm", "mov", "mkv")
    private val audioTypes = setOf("m4a", "webm", "mp4", "opus", "mp3", "aac", "ogg")
    private val mp4Audio = setOf("m4a", "mp4", "aac")
    private val webmAudio = setOf("webm", "opus")
    private val live = setOf("is_live", "is_upcoming", "post_live")

    private fun JsonParser.string() = valueAsString?.takeUnless { it.isBlank() || it == "null" }

    private class Track {
        var id = ""
        var ext = ""
        var width = 0
        var height = 0
        var size = -1L
        var estimate = 0L
        var explicitAudio = false
        var audio = true
        var video = true
        var avc = false
        var excluded = false
        val bytes get() = if (size >= 0L) size else estimate
        val resolution get() = if (width > 0 && height > 0) minOf(width, height) else height
        fun field(parser: JsonParser, key: String) {
            when (key) {
                "format_id" -> id = parser.string().orEmpty()
                "ext" -> ext = parser.string().orEmpty()
                "height" -> height = parser.valueAsInt.coerceAtLeast(0)
                "width" -> width = parser.valueAsInt.coerceAtLeast(0)
                "filesize" -> size = parser.getValueAsLong(-1)
                "filesize_approx" -> estimate = parser.valueAsLong.coerceAtLeast(0)
                "vcodec" -> {
                    val codec = parser.string()
                    video = codec != "none"
                    avc = codec?.startsWith("avc") == true
                }
                "acodec" -> {
                    val codec = parser.string()
                    audio = codec != "none"
                    explicitAudio = audio && codec != null
                }
                "has_drm" -> if (parser.valueAsBoolean || parser.valueAsString.equals("true", true)) excluded = true
                "protocol" -> if (parser.valueAsString == "mhtml") excluded = true
            }
        }
    }

    private class Tracks {
        val videos = ArrayList<Track>()
        var mp4: Track? = null
        var webm: Track? = null
        var any: Track? = null
        var hasAudio = false
        var directM4a: Track? = null
        fun audio(): Option? = when {
            directM4a != null -> audioOption(directM4a?.bytes ?: 0L)
            any != null || hasAudio -> audioOption()
            else -> null
        }

        fun add(t: Track, direct: Boolean = false) {
            if (t.excluded || direct && !t.video && t.ext in videoTypes && !t.explicitAudio) return
            if (!validFormatId(t.id)) {
                if (!direct) return
                t.id = "best"
            }
            if (t.video && t.ext in videoTypes) {
                videos.add(t)
                if (t.audio) hasAudio = true
            } else if (t.audio && t.ext in audioTypes) {
                any = t
                if (t.ext == "m4a") directM4a = t
                if (t.ext in mp4Audio) mp4 = t
                if (t.ext in webmAudio) webm = t
            }
        }

        // yt-dlp returns formats in ascending preference. Later tracks win ties.
        fun options(): List<Option> {
            val ranked = HashMap<Int, Pair<Int, Option>>()
            for (v in videos) {
                if (!v.audio && any == null && hasAudio) continue
                val a = if (v.audio) null else if (v.ext == "mp4") mp4 ?: any else webm ?: any
                val ext = when {
                    a == null -> v.ext
                    v.ext == "mp4" && a.ext in mp4Audio -> "mp4"
                    v.ext == "webm" && a.ext in webmAudio -> "webm"
                    else -> "mkv"
                }
                val rank = (if (ext == "mp4") 8 else 0) + (if (v.avc) 4 else 0) + (if (v.audio) 1 else 0)
                val resolution = v.resolution
                if ((ranked[resolution]?.first ?: -1) > rank) continue
                val size = when {
                    a == null -> v.bytes
                    a.bytes <= 0 || v.bytes <= 0 || a.bytes > Long.MAX_VALUE - v.bytes -> 0L
                    else -> a.bytes + v.bytes
                }
                val selector = if (a == null) v.id else "${v.id}+${a.id}"
                ranked[resolution] = rank to Option(selector, resolution, ext, size,
                    !v.audio && a == null, v.width in 1 until v.height)
            }
            if (ranked.size > 1) ranked.remove(0)
            if (ranked.isEmpty() && any == null) throw UserProblem("В публикации нет доступного видео.")
            return ranked.values.map { it.second }.sortedByDescending { it.quality }
        }
    }

    private fun readFormats(parser: JsonParser, tracks: Tracks): Boolean {
        var present = false
        while ((parser.nextToken() ?: throw IOException()) != JsonToken.END_ARRAY) {
            present = true
            if (parser.currentToken() != JsonToken.START_OBJECT) {
                parser.skipChildren()
                continue
            }
            val track = Track()
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                val key = parser.currentName()
                val token = parser.nextToken() ?: throw IOException()
                if (token.isStructStart) parser.skipChildren() else track.field(parser, key)
            }
            if (parser.currentToken() != JsonToken.END_OBJECT) throw IOException()
            tracks.add(track)
        }
        return present
    }

    private fun JsonParser.readVideo(url: String): Video {
        if (nextToken() != JsonToken.START_OBJECT) throw IOException()
        val tracks = Tracks()
        val direct = Track()
        var title: String? = null
        var description: String? = null
        var thumbnail: String? = null
        var seconds = 0
        var isLive = false
        var hasFile = false
        var formats = false
        while (nextToken() == JsonToken.FIELD_NAME) {
            val key = currentName()
            val token = nextToken() ?: throw IOException()
            if (key == "entries") throw UserProblem("Выберите отдельный ролик. Публикации с несколькими файлами пока не поддерживаются.")
            if (key == "formats" && token == JsonToken.START_ARRAY) {
                formats = readFormats(this, tracks)
                continue
            }
            if (token.isStructStart) {
                skipChildren()
                continue
            }
            when (key) {
                "title" -> title = string()
                "description" -> if (title == null) description = string()
                "thumbnail" -> thumbnail = string()?.takeIf { it.length <= Links.INPUT_LIMIT }
                "duration" -> seconds = valueAsInt
                "has_drm" -> if (valueAsBoolean || valueAsString.equals("true", true))
                    throw UserProblem("Защищённая запись недоступна для скачивания.")
                "is_live" -> if (valueAsBoolean || valueAsString.equals("true", true)) isLive = true
                "live_status" -> if (valueAsString in live) isLive = true
                "url" -> if (!formats) hasFile = string() != null
                else -> if (!formats) direct.field(this, key)
            }
        }
        if (currentToken() != JsonToken.END_OBJECT || nextToken() != null) throw IOException()
        if (isLive) throw UserProblem("Дождитесь окончания трансляции и обработки записи.")
        if (!formats && hasFile) tracks.add(direct, direct = true)
        val label = displayTitle(title ?: description.orEmpty()).ifBlank { "Видео из ${platformName(url)}" }
        return Video(url, label, thumbnail, seconds, tracks.options(), tracks.audio())
    }

    fun read(url: String, data: String): Video = try {
        factory.createParser(data).use { it.readVideo(url) }
    } catch (_: IOException) {
        throw UserProblem("Площадка вернула неполные данные о видео. Повторите попытку.")
    }
}
