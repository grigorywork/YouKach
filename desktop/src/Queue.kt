package ru.youkach.app

import java.nio.file.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

internal data class Destination(val folder: String, val quality: Int)
internal fun location(home: Path): Path = home.resolve("Downloads").resolve("YouKach")
internal fun prepareDirectory(folder: String): String {
    val dir = Files.createDirectories(Path.of(folder)).toRealPath()
    if (!Files.isDirectory(dir) || !Files.isWritable(dir)) throw UserProblem("Выберите доступную папку для загрузок.")
    return dir.toString()
}

/** One owner for SQLite and queue transitions. The workers never touch UI nodes. */
internal class Queue(val library: Library, private val tools: Tools, private val changed: () -> Unit,
                     private val notify: (String) -> Unit) : AutoCloseable {
    private val serial = Executors.newSingleThreadExecutor()
    private val workers = Executors.newVirtualThreadPerTaskExecutor()
    private val running = mutableMapOf<String, Stop>()
    private val previews = Executors.newSingleThreadExecutor()
    private val previewStop = Stop()
    private val closed = AtomicBoolean()
    private var limit = library.preference("parallel")?.toIntOrNull()?.coerceIn(1,2) ?: 2
    private var lookup: Stop? = null
    private var pending: Future<*>? = null
    private var follow: Destination? = null
    private var pauseIncoming = false
    private var cursor = 0
    var source = ""; private set
    var heading = ""; private set
    var problem = ""; private set
    var video: Video? = null; private set
    val inspecting get() = lookup != null
    val subscribed get() = follow != null
    val progress = ConcurrentHashMap<String, DownloadProgress>()
    val cache: Path = Files.createDirectories(library.home.resolve("covers"))

    fun action(block: Queue.() -> Unit) {
        if (closed.get()) return
        try {
            serial.execute {
                if (!closed.get()) try { block() } catch (e: Exception) { notify(userError(e)) }
            }
        } catch (_: RejectedExecutionException) { if (!closed.get()) throw IllegalStateException() }
    }

    fun setParallel(count: Int) {
        limit = count.coerceIn(1,2)
        library.preference("parallel", limit.toString())
        pump()
    }

    fun cancelLookup() {
        lookup?.cancel()
        pending?.cancel(true)
        lookup = null
        pending = null
        follow = null
        pauseIncoming = false
        changed()
    }

    fun inspect(url: String) {
        require(Links.extract(url) == url)
        cancelLookup()
        source = url
        library.clearCatalog()
        cursor = 0
        heading = ""
        problem = ""
        video = null
        val stop = Stop()
        lookup = stop
        changed()
        pending = workers.submit {
            var failure = ""
            var info: Video? = null
            try {
                if (Links.collection(url)) {
                    tools.catalog(url, library.home, stop) { title, entries ->
                        // Apply backpressure when a local catalog is faster than SQLite.
                        serial.submit {
                            if (lookup === stop && !closed.get()) {
                                library.append(entries)
                                if (heading.isEmpty()) heading = title
                                follow?.let { addCatalog(it) }
                                changed()
                            }
                        }.get()
                    }
                } else info = tools.inspect(url, library.home, stop)
            } catch (ex: Exception) { failure = userError(ex) }
            action {
                if (lookup === stop) {
                    lookup = null
                    pending = null
                    follow = null
                    pauseIncoming = false
                    video = info
                    problem = failure
                    changed()
                }
            }
        }
    }

    private fun addCatalog(dest: Destination): Int {
        val n = library.enqueueAll(dest.folder, dest.quality, cursor, pauseIncoming)
        cursor = library.endOfCatalog()
        if (n > 0) pump()
        return n
    }
    fun enqueueList(expected: String, folder: String, quality: Int, entries: List<Entry>? = null) {
        if (expected != source || !Links.collection(source)) return
        val dest = Destination(prepareDirectory(folder), quality)
        val count = if (entries == null) {
            cursor = 0
            if (inspecting) follow = dest
            addCatalog(dest)
        } else {
            entries.count { library.enqueue(it.task(quality, dest.folder)) }.also { pump() }
        }
        notify(if (count > 0) "Добавлено в очередь · $count" else "Эти видео уже в очереди")
        changed()
    }

    fun enqueueVideo(v: Video, format: Option, folder: String) {
        if (video != v || format !in v.options) return
        val job = Transfer(v.url, v.title, format.selector, format.quality, format.ext,
            format.bytes.coerceAtLeast(0), folder = prepareDirectory(folder))
        notify(if (library.enqueue(job)) "Видео добавлено в очередь" else "Это видео уже в очереди")
        pump()
        changed()
    }

    private fun partial(t: Transfer): Long = runCatching {
        val dir = workFolder(t)
        if (Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) Resume.bytes(dir.toFile()) else 0L
    }.getOrDefault(0)

    fun pause(id: String) {
        val t = library.lookup(id)?.task ?: return
        if (!t.active) return
        running[id]?.cancel()
        library.pause(id, partial(t), progress[id]?.total ?: 0L)
        changed()
    }
    fun pauseAll() {
        pauseIncoming = follow != null
        library.pauseWaiting()
        running.keys.toList().forEach { pause(it) }
        changed()
    }
    fun resume(id: String? = null) {
        if (id == null) pauseIncoming = false
        library.resume(id)
        pump()
    }
    fun cancel(id: String) {
        val t = library.lookup(id)?.task ?: return
        if (!t.reserved) return
        running[id]?.cancel()
        library.cancel(id)
        if (id !in running) clearParts(t)
        changed()
    }
    fun cancelAll() {
        if (follow != null) cancelLookup()
        running.values.forEach { it.cancel() }
        library.cancelAll(running.keys)
        changed()
    }
    fun retry(id: String) {
        if (id in running) { notify("Дождитесь остановки загрузки"); return }
        if (!library.retry(id)) notify("Это видео уже в очереди")
        pump()
        changed()
    }
    fun remove(ids: Set<String>, delete: Boolean) {
        val removable = ids - running.keys
        val failures = library.forget(removable, delete) + ids.size - removable.size
        removable.filter { library.lookup(it) == null }.forEach { Files.deleteIfExists(cache.resolve("$it.jpg")) }
        if (failures != 0) notify("Не удалось удалить · $failures. Проверьте файлы и доступ к папке.")
        changed()
    }

    fun pump() {
        while (!closed.get() && running.size < limit) {
            val t = library.claim(running.keys) ?: break
            val stop = Stop()
            running[t.id] = stop
            workers.submit {
                val result = runCatching { tools.download(t, stop) { progress[t.id] = it } }
                action {
                    running.remove(t.id)
                    progress.remove(t.id)
                    try {
                        val stage = library.lookup(t.id)?.task?.stage
                        if (stage == Stage.PAUSED) library.pause(t.id, partial(t), 0L)
                        if (stage == Stage.CANCELED) clearParts(t)
                        if (stage == Stage.FETCHING) {
                            val ready = result.getOrThrow()
                            val path = publish(t, ready)
                            library.complete(t, path, ready.title)
                            clearParts(t)
                            cover(t.id, path)
                        }
                    } catch (e: Exception) {
                        library.fail(t.id, userError(e))
                    } finally {
                        changed()
                        pump()
                    }
                }
            }
        }
        changed()
    }

    private fun cover(id: String, path: Path) {
        previews.execute {
            val file = cache.resolve("$id.jpg")
            runCatching {
                tools.preview(path, file, previewStop)
                action { if (library.lookup(id) == null) Files.deleteIfExists(file) else changed() }
            }.onFailure { Files.deleteIfExists(file) }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false,true)) return
        serial.submit {
            cancelLookup()
            running.values.forEach { it.cancel() }
            previewStop.cancel()
            workers.shutdownNow()
            previews.shutdownNow()
            library.close()
        }.get()
        serial.shutdown()
    }
}
