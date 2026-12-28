package ru.youkach.app

import org.json.JSONObject
import java.util.BitSet
import java.util.UUID

enum class Stage { WAIT, FETCHING, SAVING, FINISHED, FAILED, CANCELED, PAUSED }

data class Transfer @JvmOverloads constructor(
    val url: String, val title: String, val selector: String, val quality: Int, val ext: String, val bytes: Long,
    val id: String = UUID.randomUUID().toString(), val stage: Stage = Stage.WAIT,
    val uri: String = "", val error: String = "", val folder: String = "",
    val partialBytes: Long = 0L
) {
    // Keep the two 16-bit bucket numbers next to stage. Scanning many pages then
    // touches only the Transfer object unless a full string comparison is needed.
    internal val buckets = (id.hashCode() shl 16) or (url.hashCode() and 0xffff)
    val isMp3 get() = ext == "mp3"
    val isAudio get() = ext == "m4a" || isMp3
    internal val mediaKind get() = when (ext) {
        "mp3" -> AUDIO_MP3_LIMIT
        "m4a" -> AUDIO_LIMIT
        else -> 0
    }
    val active get() = stage==Stage.WAIT || stage==Stage.FETCHING || stage==Stage.SAVING
    val reserved get() = active || stage == Stage.PAUSED
    val status get() = when(stage) {
        Stage.WAIT -> "В очереди"
        Stage.FETCHING -> if (isAudio) "Получаем аудио…" else "Получаем видео…"
        Stage.SAVING -> "Сохраняем…"
        Stage.FINISHED -> if (folder.isBlank()) "Сохранено в «Загрузки»" else "Сохранено в выбранной папке"
        Stage.FAILED -> error
        Stage.CANCELED -> "Отменено"
        Stage.PAUSED -> when {
            partialBytes <= 0 -> "На паузе"
            bytes >= partialBytes -> "На паузе · ${byteLabel(partialBytes)} из ${byteLabel(bytes)}"
            else -> "На паузе · ${byteLabel(partialBytes)}"
        }
    }
    fun json() = JSONObject().put("url", if (stage == Stage.FINISHED) Links.historySource(url) else url)
        .put("title",title).put("selector",selector).put("quality",quality)
        .put("ext",ext).put("bytes",bytes).put("id",id).put("stage",stage.name).put("uri",uri).put("error",error).put("folder",folder)
        .put("partialBytes",partialBytes)

    companion object {
        fun restore(o: JSONObject): Transfer {
            val t = Transfer(o.getString("url"),o.getString("title"),o.getString("selector"),o.getInt("quality"),
                o.getString("ext"),o.getLong("bytes"),o.getString("id"), Stage.valueOf(o.getString("stage")),
                uri=o.optString("uri"),error=o.optString("error"),folder=o.optString("folder"),
                partialBytes=o.optLong("partialBytes",0L).coerceAtLeast(0))
            return if (t.active) t.copy(stage=Stage.FAILED,error="Загрузка прервана. Можно повторить.") else t
        }
    }
}


/** Active automatic selections overlap all qualities of the same URL. */
internal fun queueAdditions(existing: List<Transfer>, tasks: List<Transfer>): List<Transfer> {
    if (tasks.isEmpty()) return emptyList()
    if (tasks.size == 1) {
        val next = tasks.first()
        val repeated = existing.any { it.reserved && (it.id == next.id ||
            it.url == next.url && it.mediaKind == next.mediaKind && (it.selector == "auto" || next.selector == "auto" || it.selector == next.selector)) }
        return if (repeated) emptyList() else tasks
    }
    val kind = tasks.first().mediaKind
    if (tasks.all { it.mediaKind == kind && (kind != 0 || it.selector == "auto") })
        return catalogAdditions(existing, tasks, kind)
    return explicitAdditions(existing, tasks)
}

// A channel can contain thousands of automatic jobs. Track only the ids and URLs
// of the incoming page, irrespective of how much history is already on screen.
private fun catalogAdditions(existing: List<Transfer>, tasks: List<Transfer>, kind: Int): List<Transfer> {
    val capacity = tasks.size + tasks.size / 3 + 1
    val availableIds = tasks.mapTo(HashSet(capacity)) { it.id }
    val availableUrls = tasks.mapTo(HashSet(capacity)) { it.url }
    if (existing.size >= 4096 && tasks.size <= 512) {
        // For a small page in a long queue, avoid two mostly unsuccessful hash-table
        // probes per row. A collision only causes an extra exact lookup.
        val possible = BitSet(1 shl 16)
        for (job in tasks) {
            possible.set(job.buckets ushr 16)
            possible.set(job.buckets and 0xffff)
        }
        for (job in existing) if (job.reserved) {
            if (possible[job.buckets ushr 16]) availableIds.remove(job.id)
            if (possible[job.buckets and 0xffff] && job.mediaKind == kind) availableUrls.remove(job.url)
        }
    } else {
        for (job in existing) if (job.reserved) {
            availableIds.remove(job.id)
            if (job.mediaKind == kind) availableUrls.remove(job.url)
        }
    }
    return tasks.filter { job ->
        // A rejected item must not consume the other key of a later item.
        if (job.id !in availableIds || !availableUrls.remove(job.url)) false
        else availableIds.remove(job.id)
    }
}

private fun explicitAdditions(existing: List<Transfer>, tasks: List<Transfer>): List<Transfer> {
    val ids = HashSet<String>()
    val urls = HashSet<String>()
    val audioUrls = HashSet<Pair<String,Int>>()
    val automatic = HashSet<String>()
    val exact = HashSet<Pair<String,String>>()

    fun record(t: Transfer) {
        ids.add(t.id)
        if (t.isAudio) {
            audioUrls.add(t.url to t.mediaKind)
            return
        }
        urls.add(t.url)
        if (t.selector == "auto") automatic.add(t.url) else exact.add(t.url to t.selector)
    }
    if (tasks.size < existing.size / 4) {
        val batchIds = tasks.mapTo(HashSet()) { it.id }
        val batchUrls = tasks.mapTo(HashSet()) { it.url }
        existing.forEach { if (it.reserved && (it.url in batchUrls || it.id in batchIds)) record(it) }
    } else {
        existing.forEach { if (it.reserved) record(it) }
    }
    return tasks.filter { task ->
        val repeated = task.id in ids || when {
            task.isAudio -> (task.url to task.mediaKind) in audioUrls
            task.url in automatic -> true
            task.selector == "auto" -> task.url in urls
            else -> (task.url to task.selector) in exact
        }
        if (!repeated) record(task)
        !repeated
    }
}

internal fun nextPending(items: List<Transfer>, running: Set<String>): Transfer? =
    items.lastOrNull { it.stage == Stage.WAIT && it.id !in running }

internal fun displayOrder(tasks: List<Transfer>): List<Transfer> {
    if (tasks.size < 2) return tasks
    // Database order is newest first. Paused and waiting sections each run oldest first.
    if (tasks.none { it.reserved }) return tasks
    val ordered = arrayOfNulls<Transfer>(tasks.size)
    val running = ArrayList<Transfer>(2)
    var paused: MutableList<Transfer>? = null
    var waitEnd = 0
    var historyStart = tasks.size
    // Walk the source once, growing the two sections towards each other.
    for (i in tasks.indices.reversed()) {
        val task = tasks[i]
        when (task.stage) {
            Stage.WAIT -> ordered[waitEnd++] = task
            Stage.PAUSED -> {
                if (paused == null) paused = ArrayList()
                paused.add(task)
            }
            Stage.FETCHING, Stage.SAVING -> running.add(task)
            else -> ordered[--historyStart] = task
        }
    }
    // Keep resume controls reachable even with a million waiting entries.
    val prefix = running.size + (paused?.size ?: 0)
    if (prefix > 0) {
        ordered.copyInto(ordered, destinationOffset = prefix, endIndex = waitEnd)
        for (i in running.indices) ordered[i] = running[running.lastIndex - i]
        paused?.forEachIndexed { index, task -> ordered[running.size + index] = task }
    }
    return ordered.requireNoNulls().asList()
}

internal fun historyIds(tasks: List<Transfer>): Set<String> = buildSet {
    for (task in tasks) if (!task.reserved) add(task.id)
}

/** The first list stays in the queue. The second contains database records only. */
internal fun removeFromHistory(tasks: List<Transfer>, ids: Set<String>) =
    tasks.partition { it.reserved || it.id !in ids }

internal const val RECENT_LIMIT = 3

private val Transfer.playable get() = stage == Stage.FINISHED && uri.isNotBlank()

// Transfers are stored newest first, including interrupted and in-flight work.
internal fun recentVideos(jobs: List<Transfer>, all: Boolean = false): List<Transfer> {
    var saved: ArrayList<Transfer>? = null
    for (job in jobs) {
        if (!job.playable) continue
        if (saved == null) saved = ArrayList(RECENT_LIMIT)
        saved.add(job)
        if (!all && saved.size == RECENT_LIMIT) break
    }
    return saved ?: emptyList()
}

// Waiting tasks contribute to the badge, but only running tasks have a progress row.
internal class QueueOverview(val jobs: List<Transfer>) {
    val count: Int
    val visible: List<Transfer>
    val recent: List<Transfer>

    init {
        var active = 0
        val rows = ArrayList<Transfer>(4)
        val held = ArrayList<Transfer>(2)
        val saved = ArrayList<Transfer>(RECENT_LIMIT)
        // One traversal even if the first saved item follows a million waiting entries.
        for (job in jobs) {
            when {
                job.active -> {
                    active++
                    if (job.stage != Stage.WAIT) rows.add(job)
                }
                job.stage == Stage.PAUSED -> if (held.size < 2) held.add(job)
                saved.size < RECENT_LIMIT && job.playable -> saved.add(job)
            }
        }
        count = active
        if (held.isNotEmpty()) rows.addAll(held)
        visible = rows
        recent = saved
    }
}
