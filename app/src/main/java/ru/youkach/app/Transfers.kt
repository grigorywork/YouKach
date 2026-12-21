package ru.youkach.app

import org.json.JSONObject
import java.util.UUID

enum class Stage { WAIT, FETCHING, SAVING, FINISHED, FAILED, CANCELED }

data class Transfer(
    val url: String, val title: String, val selector: String, val quality: Int, val ext: String, val bytes: Long,
    val id: String = UUID.randomUUID().toString(), val stage: Stage = Stage.WAIT,
    val progress: Int = -1, val uri: String = "", val error: String = ""
) {
    val active get() = stage==Stage.WAIT || stage==Stage.FETCHING || stage==Stage.SAVING
    val status get() = when(stage) {
        Stage.WAIT -> "В очереди"
        Stage.FETCHING -> when(progress) {
            -2 -> "Объединяем дорожки…"
            -1 -> "Получаем видео…"
            else -> "Загрузка · $progress%"
        }
        Stage.SAVING -> "Сохраняем…"
        Stage.FINISHED -> "Сохранено в «Загрузки»"
        Stage.FAILED -> error
        Stage.CANCELED -> "Отменено"
    }
    fun json() = JSONObject().put("url",url).put("title",title).put("selector",selector).put("quality",quality)
        .put("ext",ext).put("bytes",bytes).put("id",id).put("stage",stage.name).put("uri",uri).put("error",error)

    companion object {
        fun restore(o: JSONObject): Transfer {
            val t = Transfer(o.getString("url"),o.getString("title"),o.getString("selector"),o.getInt("quality"),
                o.getString("ext"),o.getLong("bytes"),o.getString("id"), Stage.valueOf(o.getString("stage")),
                uri=o.optString("uri"),error=o.optString("error"))
            return if (t.active) t.copy(stage=Stage.FAILED,error="Загрузка прервана. Можно повторить.") else t
        }
    }
}


/** Active automatic selections overlap all qualities of the same URL. */
internal fun queueAdditions(existing: List<Transfer>, tasks: List<Transfer>): List<Transfer> {
    if (tasks.isEmpty()) return emptyList()
    val ids = HashSet<String>()
    val urls = HashSet<String>()
    val automatic = HashSet<String>()
    val exact = HashSet<Pair<String,String>>()

    fun record(t: Transfer) {
        ids.add(t.id)
        urls.add(t.url)
        if (t.selector == "auto") automatic.add(t.url) else exact.add(t.url to t.selector)
    }
    // For a small addition, retain only existing jobs that could overlap this batch.
    if (tasks.size < existing.size / 4) {
        val batchIds = tasks.mapTo(HashSet()) { it.id }
        val batchUrls = tasks.mapTo(HashSet()) { it.url }
        existing.forEach { if (it.active && (it.url in batchUrls || it.id in batchIds)) record(it) }
    } else {
        existing.forEach { if (it.active) record(it) }
    }
    return tasks.filter { task ->
        val repeated = task.id in ids || task.url in automatic ||
            (task.selector == "auto" && task.url in urls) || (task.url to task.selector) in exact
        if (!repeated) record(task)
        !repeated
    }
}

internal fun nextPending(items: List<Transfer>, running: Set<String>): Transfer? =
    items.lastOrNull { it.stage == Stage.WAIT && it.id !in running }

internal fun displayOrder(tasks: List<Transfer>): List<Transfer> {
    // The database presents newest first. Show waiting jobs in execution order.
    val result = ArrayList<Transfer>(tasks.size)
    tasks.filterTo(result) { it.stage == Stage.FETCHING || it.stage == Stage.SAVING }
    val iterator = tasks.listIterator(tasks.size)
    while (iterator.hasPrevious()) {
        val job = iterator.previous()
        if (job.stage == Stage.WAIT) result.add(job)
    }
    if (result.size < tasks.size) tasks.filterTo(result) { !it.active }
    return result
}
