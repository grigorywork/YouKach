package ru.youkach.app

import android.app.Application
import android.content.Intent
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.UUID

// Keep partial media out of cache eviction, public storage and device backups.
// Only a derived, fixed-width identifier is ever used as a path component.
internal fun partialFolder(app: Application, id: String): File =
    File(File(app.noBackupFilesDir, "transfers"), UUID.nameUUIDFromBytes(id.toByteArray()).toString())

enum class Submission { ADDED, DUPLICATE, FAILED }

open class YouKach : Application() {
    internal open suspend fun download(t: Transfer, directory: File, report: (DownloadProgress) -> Unit): File =
        Engine.download(this, t, directory, report)

    internal val folders by lazy { DownloadFolders(this) }
    val queue by lazy { TransferQueue(this) }
}

class TransferQueue(private val app: Application) {
    private val db=TransferDatabase(app)
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val storage = CoroutineScope(SupervisorJob() + io)
    private val state=MutableStateFlow<List<Transfer>>(emptyList())
    val items = state.asStateFlow()

    // At most two live counters. A new byte count must not copy or re-sort the whole history.
    private val counters = MutableStateFlow<Map<String, DownloadProgress>>(emptyMap())
    internal val progress = counters.asStateFlow()
    internal fun report(id: String, value: DownloadProgress?): Boolean {
        val old = counters.value
        if (old[id] == value) return false
        counters.value = if (value == null) old - id else old + (id to value)
        return true
    }
    internal var cancelDownload: ((String) -> Unit)? = null
    internal var pauseDownload: ((String) -> Unit)? = null
    internal val loaded = CompletableDeferred<Unit>()
    private var pauseIncoming = false
    // Pausing closes the downloader asynchronously. Keep a later "resume all" even if
    // the worker is still measuring its partial and the durable PAUSED row isn't ready.
    private val pausing = mutableSetOf<String>()
    private val restartAfterPause = mutableSetOf<String>()

    private fun pauseWorker(id: String) {
        val stop = pauseDownload ?: return
        pausing.add(id)
        restartAfterPause.remove(id)
        stop(id)
    }

    internal fun finishPause(id: String): Boolean {
        pausing.remove(id)
        return restartAfterPause.remove(id)
    }

    internal suspend fun awaitWrites() = withContext(io) { Unit }

    internal suspend fun prepare(id: String): File = withContext(io) {
        partialFolder(app, id).also { check(it.mkdirs() || it.isDirectory) }
    }

    private fun discard(id: String) {
        storage.launch { partialFolder(app, id).deleteRecursively() }
    }
    private val feeds=mutableSetOf<Catalog>()
    val scanning=MutableStateFlow(0)
    val warning=MutableStateFlow<String?>(null)
    val wake=kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    init {
        storage.launch {
            val past=runCatching { db.load() }.onFailure {
                warning.value = "Не удалось прочитать историю загрузок."
            }.getOrDefault(emptyList())
            withContext(Dispatchers.Main) { state.value=state.value + past; loaded.complete(Unit) }
        }
    }
    private fun persist(list:List<Transfer>,delete:Boolean=false) {
        if (list.isEmpty()) return
        storage.launch {
            try { db.write(list,delete) }
            catch(_:Exception){ warning.value="Не удалось сохранить историю загрузок." }
        }
    }
    fun change(t:Transfer,persist:Boolean=true) {
        val list=state.value
        val ix=list.indexOfFirst { it.id==t.id }
        if(ix<0) return
        if (list[ix] != t) state.value = list.toMutableList().apply { set(ix, t) }
        if(persist) persist(listOf(t))
    }
    private val deleting = MutableStateFlow(false)
    internal val removingFiles = deleting.asStateFlow()

    internal fun removeHistory(ids: Set<String>, includeFiles: Boolean) {
        if (ids.isEmpty() || deleting.value) return
        if (!includeFiles) {
            forget(ids)
            return
        }
        val selected = state.value.filter { !it.reserved && it.id in ids }
        deleting.value = true
        storage.launch {
            val result = removeSelectedFiles(selected) { deleteSavedVideo(app, it) }
            withContext(Dispatchers.Main) {
                forget(result.ids)
                if (result.failed > 0) {
                    warning.value = "Не удалось удалить файлов: ${result.failed}. Записи оставлены в списке. Проверьте доступ к папке и наличие файлов."
                }
                deleting.value = false
            }
        }
    }

    private fun forget(ids: Set<String>) {
        val (kept, removed) = removeFromHistory(state.value, ids)
        if (removed.isEmpty()) return
        persist(removed, delete = true)
        removed.filter { it.stage == Stage.FAILED }.forEach { discard(it.id) }
        state.value = kept
        warning.value = null
    }
    private fun add(tasks:List<Transfer>):List<Transfer> {
        val added=queueAdditions(state.value,tasks)
        if(added.isNotEmpty()){
            val current = state.value
            val ids = added.mapTo(hashSetOf()) { it.id }
            state.value = buildList(added.size + current.size) {
                for (i in added.indices.reversed()) add(added[i])
                current.filterNotTo(this) { it.id in ids }
            }
            persist(added)
            wake.trySend(Unit)
        }
        return added
    }
    fun start(tasks: List<Transfer>, feed:Catalog?=null,limit:Int=0):Submission {
        val added=add(tasks)
        if (added.isEmpty() && feed == null) return Submission.DUPLICATE
        if(feed!=null && feed.state.value.loading){
            feeds.add(feed)
            scanning.value=feeds.size
            val destination = tasks.firstOrNull()?.folder.orEmpty()
            feed.follow({ more -> add(more.map {
                val task = it.task(limit, destination)
                if (pauseIncoming) task.copy(stage = Stage.PAUSED) else task
            }) }) { message ->
                if(message!=null) warning.value=message
                feeds.remove(feed)
                if (feeds.isEmpty()) pauseIncoming = false
                scanning.value=feeds.size
                wake.trySend(Unit)
            }
        }
        return launch(added, feed)
    }

    internal fun pause(t: Transfer) {
        val task = state.value.find { it.id == t.id } ?: return
        when (task.stage) {
            Stage.WAIT -> change(task.copy(stage = Stage.PAUSED))
            Stage.FETCHING -> pauseWorker(task.id)
            else -> return
        }
        wake.trySend(Unit)
    }

    internal fun pauseAll() {
        pauseIncoming = feeds.isNotEmpty()
        updateBatch({ it.stage == Stage.WAIT }) { it.copy(stage = Stage.PAUSED) }
        state.value.filter { it.stage == Stage.FETCHING }.forEach { pauseWorker(it.id) }
        wake.trySend(Unit)
    }

    internal fun resume(id: String? = null): Submission {
        val tasks = state.value.filter { it.stage == Stage.PAUSED && (id == null || it.id == id) }
        if (id == null) {
            pauseIncoming = false
            restartAfterPause.addAll(pausing)
        }
        if (tasks.isEmpty()) {
            return if (id == null && pausing.isNotEmpty()) Submission.ADDED else Submission.DUPLICATE
        }
        updateBatch({ it.stage == Stage.PAUSED && (id == null || it.id == id) }) {
            it.copy(stage = Stage.WAIT, error = "")
        }
        wake.trySend(Unit)
        val result = launch(tasks, null)
        if (result == Submission.ADDED) TransferService.dismissPause(app, id)
        return result
    }

    private fun launch(added: List<Transfer>, feed: Catalog?): Submission {
        try {
            app.startForegroundService(Intent(app,TransferService::class.java))
        } catch (_:Exception) {
            feed?.stop()
            feeds.remove(feed)
            scanning.value=feeds.size
            val ids = added.mapTo(hashSetOf()) { it.id }
            val message = "Не удалось начать загрузку. Откройте приложение и повторите."
            updateBatch({ it.id in ids && it.stage == Stage.WAIT }) {
                it.copy(stage = if (added.firstOrNull()?.stage == Stage.PAUSED) Stage.PAUSED else Stage.FAILED, error = message)
            }
            warning.value = message
            return Submission.FAILED
        }
        return Submission.ADDED
    }

    fun stopFeeds() {
        feeds.forEach { it.stop() }
        feeds.clear()
        pauseIncoming = false
        scanning.value=0
        wake.trySend(Unit)
    }
    private fun updateBatch(match: (Transfer) -> Boolean, update: (Transfer) -> Transfer) {
        val changed = mutableListOf<Transfer>()
        val next = state.value.map { if (match(it)) update(it).also(changed::add) else it }
        if (changed.isNotEmpty()) {
            state.value = next
            persist(changed)
        }
    }

    fun interrupt() {
        stopFeeds()
        restartAfterPause.clear()
        pausing.clear()
        updateBatch({ it.stage == Stage.WAIT || it.stage == Stage.FETCHING }) {
            it.copy(stage = Stage.PAUSED)
        }
    }

    fun stopAll() {
        stopFeeds()
        state.value.filter { it.stage == Stage.WAIT && it.partialBytes > 0 }.forEach { discard(it.id) }
        updateBatch({ it.stage == Stage.WAIT }) { it.copy(stage = Stage.CANCELED, partialBytes = 0) }
        state.value.filter { it.stage == Stage.FETCHING }.forEach { cancelDownload?.invoke(it.id) }
        wake.trySend(Unit)
    }
    fun cancel(t: Transfer) {
        val current=state.value.find { it.id==t.id } ?: return
        when (current.stage) {
            Stage.WAIT, Stage.PAUSED, Stage.FAILED -> {
                discard(current.id)
                change(current.copy(stage = Stage.CANCELED, partialBytes = 0, error = ""))
                if (current.stage == Stage.PAUSED) TransferService.dismissPause(app, current.id)
                wake.trySend(Unit)
            }
            Stage.FETCHING -> cancelDownload?.invoke(current.id)
            else -> Unit
        }
    }
}
