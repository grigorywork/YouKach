package ru.youkach.app

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonToken
import java.io.IOException


data class Entry(val url: String, val title: String, val duration: Int) {
    fun task(limit: Int, folder: String = "") = Transfer(url,title,"auto",limit,"mp4",0, folder = folder)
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

private fun collectionTitle(url: String): String = when {
    url.startsWith("https://www.youtube.com/") -> if (Links.isPlaylist(url)) "Плейлист" else "YouTube"
    Links.isPlaylist(url) -> "Плейлист " + platformName(url)
    else -> "Канал " + platformName(url)
}

// The metadata stream starts with the first video, without fetching each watch page.
class Catalog(val url: String) {
    val state = MutableStateFlow(Listing(collectionTitle(url)))
    private val job=SupervisorJob()
    private val rows=LinkedHashMap<String,Entry>()
    private var subscribed: ((List<Entry>)->Unit)?=null
    private var onEnd: ((String?)->Unit)?=null
    private val pending = ArrayList<String>()
    private var name = state.value.name
    private val data = Channel<Pair<String, Entry>>(capacity = 256)

    fun load(app: Context) = loadFrom(Dispatchers.Main.immediate) { emit -> Engine.list(app, url, emit) }

    internal fun loadFrom(ui: CoroutineDispatcher, source: suspend ((String) -> Unit) -> Unit) {
        val scope = CoroutineScope(job + ui)
        scope.launch(Dispatchers.IO) {
            try {
                // yt-dlp calls back on its output reader. Slow that thread if the UI falls behind.
                source { line ->
                    if (job.isActive) parseEntry(line, url)?.let { data.trySendBlocking(it) }
                }
                data.close()
            } catch (e: Exception) {
                data.close(e)
            }
        }
        scope.launch {
            var problem: String? = null
            var processed = 0
            try {
                for ((title, item) in data) {
                    if (rows.isEmpty()) name = title
                    if (rows.put(item.url, item) == null) {
                        pending.add(item.url)
                        val published = rows.size - pending.size
                        val step = maxOf(50, published / 8)
                        val batchSize = if (subscribed == null) step else minOf(step, 512)
                        if (rows.size == 1 || rows.size == 10 || rows.size == 50 || pending.size >= batchSize) push()
                    }
                    if (++processed % 128 == 0) yield()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = userError(e)
            } finally {
                data.cancel()
            }
            if (rows.isEmpty() && problem == null) {
                problem = "В списке нет доступных видео. Проверьте, открывается ли он без входа."
            }
            push(false, problem)
            rows.clear()
            onEnd?.invoke(problem)
            subscribed = null
            onEnd = null
        }
    }

    private fun push(loading: Boolean = true, problem: String? = null) {
        val add = subscribed
        // Once the user starts downloading the whole feed, send only new rows to the queue.
        if (add == null || !loading) state.value = Listing(name, rows.values.toList(), loading, problem)
        if (add != null && pending.isNotEmpty()) add(pending.map(rows::getValue))
        pending.clear()
    }

    fun follow(add: (List<Entry>) -> Unit, end: (String?) -> Unit) {
        subscribed = add
        onEnd = end
    }

    fun detach() {
        if (subscribed == null) stop()
    }

    fun stop() {
        subscribed = null
        onEnd = null
        data.cancel()
        job.cancel()
    }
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
