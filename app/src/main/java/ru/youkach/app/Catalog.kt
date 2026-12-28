package ru.youkach.app

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonToken
import java.io.IOException


data class Entry(val url: String, val title: String, val duration: Int) {
    fun task(limit: Int, folder: String = "") = when (limit) {
        AUDIO_MP3_LIMIT -> Transfer(url, title, AUDIO_MP3_SELECTOR, 0, "mp3", 0, folder = folder)
        AUDIO_LIMIT -> Transfer(url, title, AUDIO_SELECTOR, 0, "m4a", 0, folder = folder)
        else -> Transfer(url, title, "auto", limit, "mp4", 0, folder = folder)
    }
}
data class Listing(val name: String, val videos: List<Entry> = emptyList(), val loading: Boolean = true, val problem: String? = null)

// Read only the scalar fields printed by the flat playlist template. Avoid constructing a JSON object tree per video.
private val playlistParser by lazy { JsonFactory() }

fun parseEntry(line: String): Pair<String, Entry>? = parseEntry(line, Links.WATCH)

internal fun parseEntry(line: String, source: String): Pair<String, Entry>? {
    if (line.length > 128 * 1024) return null
    var candidate: String? = null
    var webpage: String? = null
    if (!line.startsWith("{")) return null
    var id = ""
    var title = ""
    var playlist = ""
    var duration = 0
    try {
        playlistParser.createParser(line).use { parser ->
            if (parser.nextToken() != JsonToken.START_OBJECT) return null
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                val key = parser.currentName()
                val token = parser.nextToken() ?: return null
                if (token.isStructStart) {
                    parser.skipChildren()
                    continue
                }
                when (key) {
                    "id" -> id = parser.getValueAsString("")
                    "url" -> candidate = parser.valueAsString
                    "webpage_url" -> webpage = parser.valueAsString
                    "title" -> title = displayTitle(parser.getValueAsString(""))
                    "playlist_title" -> playlist = displayTitle(parser.getValueAsString(""))
                    "duration" -> duration = parser.valueAsInt
                    "live_status" -> when (parser.valueAsString) {
                        "is_live", "is_upcoming", "post_live" -> return null
                    }
                    "availability" -> when (parser.valueAsString) {
                        "private", "premium_only", "subscriber_only", "needs_auth" -> return null
                    }
                }
            }
            if (parser.currentToken() != JsonToken.END_OBJECT || parser.nextToken() != null) return null
        }
    } catch (_: IOException) {
        return null
    }
    val url = VideoCollections.entryUrl(source, id, candidate ?: webpage) ?: return null
    if (title.startsWith("[Private video]") || title.startsWith("[Deleted video]")) return null
    val name = playlist.takeUnless { it.isBlank() || it == "null" } ?: collectionTitle(source)
    val label = title.takeUnless { it.isBlank() || it == "null" || it == id }
        ?: if (id.isBlank()) "Видео" else "Видео ${displayTitle(id)}"
    return name to Entry(url, label, duration)
}

internal fun collectionTitle(url: String): String = when {
    url.startsWith("https://www.youtube.com/") -> if (Links.isPlaylist(url)) "Плейлист" else "YouTube"
    Links.isPlaylist(url) -> "Плейлист " + platformName(url)
    else -> "Канал " + platformName(url)
}

// A 720 × 1280 Short is 720p. Test the portrait width before falling back to height.
fun autoSelector(limit: Int): String {
    val filters = if (limit > 0) listOf("[aspect_ratio<1][width<=$limit]", "[height<=$limit]") else listOf("")
    return buildList {
        for (q in filters) {
            add("bv[ext=mp4]$q+ba[ext=m4a]")
            add("b[ext=mp4]$q")
            add("bv$q+ba")
            add("b$q")
        }
    }.joinToString("/")
}
