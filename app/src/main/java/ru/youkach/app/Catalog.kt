package ru.youkach.app

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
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
    private var published=0
    private var name=state.value.name
    private val data=Channel<Pair<String,Entry>>(Channel.UNLIMITED)

    fun load(app: Context) {
        val scope=CoroutineScope(job+Dispatchers.Main.immediate)
        scope.launch(Dispatchers.IO) {
            try {
                Engine.list(app,url) { line -> parseEntry(line)?.let { data.trySend(it) } }
                data.close()
            } catch (e: Exception) { data.close(e) }
        }
        scope.launch {
            var problem:String?=null
            try {
                for ((title,item) in data) {
                    if(rows.isEmpty()) name=title
                    rows[item.url]=item
                    if(rows.size==1 || rows.size-published>=maxOf(50, published/8)) push()
                }
            } catch (e:CancellationException) { throw e }
            catch(e:Exception) { problem=userError(e) }
            if(rows.isEmpty() && problem==null) problem="В списке нет доступных видео."
            push(false,problem)
            onEnd?.invoke(problem)
            subscribed=null
            onEnd=null
        }
    }

    private fun push(loading:Boolean=true,problem:String?=null) {
        val snapshot=rows.values.toList()
        state.value=Listing(name,snapshot,loading,problem)
        if(snapshot.size>published) subscribed?.invoke(snapshot.subList(published,snapshot.size))
        published=snapshot.size
    }
    fun follow(add:(List<Entry>)->Unit,end:(String?)->Unit) { subscribed=add; onEnd=end }
    fun detach() { if (subscribed==null) job.cancel() }
    fun stop() { subscribed=null;onEnd=null;job.cancel() }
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
