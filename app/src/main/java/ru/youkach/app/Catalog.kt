package ru.youkach.app

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject


data class Entry(val url: String, val title: String, val duration: Int) {
    fun task(limit: Int) = Transfer(url,title,"auto",limit,"mp4",0)
}
data class Listing(val name: String, val videos: List<Entry> = emptyList(), val loading: Boolean = true, val problem: String? = null)
fun parseEntry(line: String): Pair<String,Entry>? {
    if (!line.startsWith("{")) return null
    val o = runCatching { JSONObject(line) }.getOrNull() ?: return null
    val id=o.optString("id")
    if (!Links.isVideoId(id)) return null
    when (o.optString("live_status")) {
        "is_live", "is_upcoming", "post_live" -> return null
    }
    when (o.optString("availability")) {
        "private", "premium_only", "subscriber_only", "needs_auth" -> return null
    }
    val title=o.optString("title").take(180)
    if (title.startsWith("[Private video]") || title.startsWith("[Deleted video]")) return null
    val name=o.optString("playlist_title").takeUnless { it.isBlank() || it=="null" } ?: "YouTube"
    return name to Entry(Links.WATCH + id,title.ifBlank { "Видео $id" },o.optInt("duration"))
}

// The metadata stream starts with the first video, without fetching each watch page.
class Catalog(val url: String) {
    val state=MutableStateFlow(Listing(if (url.contains("/playlist?")) "Плейлист" else "Канал"))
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
                    if (job.isActive) parseEntry(line)?.let { data.trySendBlocking(it) }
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
            if (rows.isEmpty() && problem == null) problem = "В списке нет доступных видео."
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
