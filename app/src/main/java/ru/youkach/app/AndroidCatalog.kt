package ru.youkach.app

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.MutableStateFlow

// The metadata stream starts with the first video, without fetching each watch page.
class Catalog(val url: String) {
    val state = MutableStateFlow(Listing(collectionTitle(url)))
    private val job=SupervisorJob()
    private val rows=LinkedHashMap<String,Entry>()
    private var subscribed: (suspend (List<Entry>) -> Unit)? = null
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

    private suspend fun push(loading: Boolean = true, problem: String? = null) {
        val add = subscribed
        // Once the user starts downloading the whole feed, send only new rows to the queue.
        if (add == null || !loading) state.value = Listing(name, rows.values.toList(), loading, problem)
        if (add != null && pending.isNotEmpty()) add(pending.map(rows::getValue))
        pending.clear()
    }

    fun follow(add: (List<Entry>) -> Unit, end: (String?) -> Unit) =
        followPages({ page -> add(page) }, end)

    internal fun followPages(add: suspend (List<Entry>) -> Unit, end: (String?) -> Unit) {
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
