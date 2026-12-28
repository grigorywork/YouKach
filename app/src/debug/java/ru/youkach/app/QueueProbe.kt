package ru.youkach.app

import android.app.Instrumentation
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.core.net.toUri
import android.os.Bundle
import android.provider.MediaStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

// Only this debug application can substitute the source. Service, database and storage are real.
class TestApp : YouKach() {
    internal var testFetch: (suspend (Transfer, File, (DownloadProgress) -> Unit) -> File)? = null
    override suspend fun download(t: Transfer, directory: File, report: (DownloadProgress) -> Unit): File =
        testFetch?.invoke(t,directory,report) ?: super.download(t,directory,report)
}

class QueueProbe : Instrumentation() {
    private val result = Bundle()
    private var managed = false
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        managed = arguments?.getString("managed") == "yes"
        start()
    }
    override fun onStart() {
        try {
            runBlocking {
                withTimeout(300_000) {
                    val app = targetContext.applicationContext as TestApp
                    if (managed) pauseChecks(app)
                    exercise(app)
                }
            }
            result.putString("check","PASS")
        } catch (e: Exception) {
            result.putString("check","FAILED ${e.javaClass.simpleName}")
            result.putString("line",e.stackTrace.firstOrNull { it.fileName=="QueueProbe.kt" }.toString())
        }
        finish(if (result.getString("check") == "PASS") -1 else 1, result)
    }

    /** Two local transfers and their real notification actions on the disposable CI emulator. */
    private suspend fun pauseChecks(app: TestApp) {
        check(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish")
        val queue = app.queue
        queue.loaded.await()
        check(app.folders.current.name == "YouKachQA" && queue.items.value.isEmpty())
        val manager = app.getSystemService(NotificationManager::class.java)
        check(manager.areNotificationsEnabled())
        val key = UUID.randomUUID().toString()
        val tasks = listOf("Aa", "BB").mapIndexed { i, suffix ->
            Transfer("https://vkvideo.ru/video-900_${10+i}", "Проверка $suffix", "auto", 720, "mp4", 10000,
                id = key + suffix)
        }
        val (one, two) = tasks
        check(one.id.hashCode() == two.id.hashCode())
        val attempts = tasks.associate { it.id to AtomicInteger() }
        val gate = CompletableDeferred<Unit>()
        suspend fun until(phase: String, ready: () -> Boolean) {
            result.putString("phase", phase)
            withTimeout(25_000) { while (!ready()) delay(100) }
        }
        fun notice(task: Transfer) = manager.activeNotifications.firstOrNull { it.tag == task.id }?.notification
        fun stage(task: Transfer) = queue.items.value.first { it.id == task.id }.stage
        app.testFetch = { task, dir, report ->
            val n = attempts.getValue(task.id).incrementAndGet()
            withContext(Dispatchers.IO) {
                val part = File(dir, "clip.mp4.part")
                if (n == 1) part.writeBytes(ByteArray(4096))
                else check(part.length() == 4096L)
            }
            report(DownloadProgress(4096, 10000))
            try { awaitCancellation() } finally {
                if (n == 1) withContext(NonCancellable) { gate.await() }
            }
        }
        try {
            withContext(Dispatchers.Main) { check(queue.start(tasks) == Submission.ADDED) }
            until("beforePause") { queue.progress.value.size == 2 }
            withContext(Dispatchers.Main) {
                queue.pauseAll()
                check(queue.resume() == Submission.ADDED)
            }
            gate.complete(Unit)
            until("quickResume") {
                attempts.values.all { it.get() == 2 } && queue.progress.value.size == 2
            }
            check(tasks.all { notice(it) == null })
            withContext(Dispatchers.Main) { queue.pauseAll() }
            until("bothNotices") { tasks.all { stage(it) == Stage.PAUSED && notice(it) != null } }
            val resume = tasks.map { task ->
                val n = checkNotNull(notice(task))
                check(n.extras.getCharSequence(Notification.EXTRA_TEXT).toString().startsWith("На паузе"))
                check(queue.items.value.single { it.id == task.id }.partialBytes == 4096L)
                checkNotNull(n.actions.single { it.title.toString() == "Продолжить" }.actionIntent)
            }
            check(resume[0] != resume[1])
            resume.first().send()
            until("resumeFromNotice") {
                queue.progress.value.containsKey(one.id) && notice(one) == null
            }
            check(stage(two) == Stage.PAUSED && notice(two) != null)
            withContext(Dispatchers.Main) {
                queue.cancel(two)
                queue.pause(one)
            }
            until("cancelOnePause") { notice(two) == null && notice(one) != null }
            withContext(Dispatchers.Main) { check(queue.resume(one.id) == Submission.ADDED) }
            until("resumeFromApp") { notice(one) == null && queue.progress.value.containsKey(one.id) }
            withContext(Dispatchers.Main) { queue.cancel(one) }
            until("partsRemoved") { tasks.all { stage(it) == Stage.CANCELED && !partialFolder(app, it.id).exists() } }
            result.putString("quickResume", "PASS")
            result.putString("pauseNotices", "PASS")
        } finally {
            gate.complete(Unit)
            withContext(NonCancellable) {
                withContext(Dispatchers.Main) { tasks.forEach(queue::cancel) }
                withTimeout(20_000) { queue.items.first { it.none(Transfer::active) } }
                withContext(Dispatchers.Main) {
                    tasks.forEach(queue::cancel)
                    queue.removeHistory(attempts.keys, includeFiles = false)
                }
                queue.awaitWrites()
                app.testFetch = null
            }
        }
    }

    private suspend fun exercise(app: TestApp) {
        if (Build.VERSION.SDK_INT < 29) error("This test requires an API 29+ emulator")
        val key = UUID.randomUUID().toString().take(6)
        val tasks=(1..4).map { n ->
            val entry = requireNotNull(parseEntry("""{"id":"-900_$n","title":"YouKach-$key"}""", source = VkLinks.PLAYLIST)).second
            entry.task(180)
        }
        val ids=tasks.mapTo(hashSetOf()) { it.id }
        val queue=app.queue
        val release=CompletableDeferred<Unit>()
        val started=CompletableDeferred<Unit>()
        val retried=CompletableDeferred<Unit>()
        val current=AtomicInteger(0)
        val peak=AtomicInteger(0)
        val attempts=AtomicInteger(0)
        val bytes=app.assets.open("check.mp4").use { it.readBytes() }
        // Add an empty ISO BMFF free atom so the two MP4 files remain valid and distinct.
        val second = bytes + byteArrayOf(0,0,0,8,102,114,101,101)
        fun expected(id: String) = if (id == tasks[2].id) second else bytes
        val db=TransferDatabase(app)
        app.testFetch={ t,dir,report ->
            check(t.id in ids)
            val active=current.incrementAndGet()
            peak.updateAndGet { maxOf(it,active) }
            try {
                check(active<=2)
                if (active == 2) started.complete(Unit)
                report(DownloadProgress(15000L, 100000L))
                if (t.id==tasks[2].id) {
                    if (attempts.incrementAndGet() == 1) throw IOException("network disconnected")
                    retried.complete(Unit)
                }
                check(t.id!=tasks.last().id)
                release.await()
                withContext(Dispatchers.IO) { File(dir,"clip.mp4").apply { writeBytes(expected(t.id)) } }
            } finally { current.decrementAndGet() }
        }

        try {
            result.putString("phase","start")
            withContext(Dispatchers.Main) {
                check(queue.start(tasks)==Submission.ADDED)
                check(queue.start(tasks)==Submission.DUPLICATE)
            }
            started.await()
            result.putString("phase", "counters")
            queue.progress.first { it.size == 2 && it.values.all { p -> p.downloaded == 15000L && p.total == 100000L } }
            result.putString("parallelBytes","PASS")
            result.putString("phase","cancel")
            withContext(Dispatchers.Main) {
                queue.cancel(tasks[3])
                queue.cancel(tasks[0])
            }
            fun List<Transfer>.state(i: Int) = firstOrNull { it.id==tasks[i].id }?.stage
            queue.items.first {
                it.state(0)==Stage.CANCELED && it.state(3)==Stage.CANCELED && it.state(2)==Stage.FAILED
            }
            result.putString("phase","retry")
            withContext(Dispatchers.Main) { check(queue.start(listOf(tasks[2])) == Submission.ADDED) }
            retried.await()
            release.complete(Unit)
            result.putString("phase","publication")
            val finished=queue.items.first { it.state(1)==Stage.FINISHED && it.state(2)==Stage.FINISHED }
                .filter { it.id in ids && it.stage==Stage.FINISHED }
            result.putInt("unique_uris", finished.map { it.uri }.distinct().size)
            check(finished.size==2 && result.getInt("unique_uris")==2)
            val names = mutableSetOf<String>()
            for (record in finished) {
                val fields=arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.IS_PENDING)
                app.contentResolver.query(record.uri.toUri(),fields,null,null,null)!!.use { cursor ->
                    check(cursor.moveToFirst())
                    val name=cursor.getString(0)
                    result.putString("phase", "publishedName")
                    check(name.startsWith("YouKach-$key") && name.endsWith(".mp4"))
                    result.putString("phase", "publishedVisibility")
                    check(cursor.getInt(1) == 0)
                    names.add(name)
                }
                result.putString("phase", "publishedBytes")
                val read=app.contentResolver.openInputStream(record.uri.toUri())!!.use { it.readBytes() }
                check(expected(record.id).contentEquals(read))
            }
            result.putInt("unique_names", names.size)
            check(names.size==2)
            result.putString("phase","history")
            while (true) {
                val saved=db.load().filter { it.id in ids }
                if (saved.state(0)==Stage.CANCELED && saved.state(3)==Stage.CANCELED &&
                    saved.state(1)==Stage.FINISHED && saved.state(2)==Stage.FINISHED) break
                delay(150)
            }
            check(peak.get()==2 && attempts.get()==2)
            check(queue.progress.value.isEmpty())
            result.putInt("peak",peak.get())
            result.putInt("retry_attempts",attempts.get())
            check(tasks.all { it.url.startsWith("https://vkvideo.ru/video-900_") })
            result.putString("vkTasks", "PASS")
            result.putInt("canceled",2)
            result.putInt("saved",finished.size)
            result.putString("phase","done")
        } finally {
            app.testFetch=null
            withContext(NonCancellable) {
                withContext(Dispatchers.Main) { tasks.forEach { queue.cancel(it) } }
                release.complete(Unit)
                queue.items.value.filter { it.id in ids && it.uri.isNotBlank() }.forEach {
                    app.contentResolver.delete(it.uri.toUri(),null,null)
                }
                db.write(tasks,delete=true)
                db.close()
            }
        }
    }
}
