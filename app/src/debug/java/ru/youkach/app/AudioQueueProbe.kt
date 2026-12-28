package ru.youkach.app

import android.app.Instrumentation
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.net.toUri
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Local fixture bytes and JSON only. Exercise the real service, SQLite, MediaStore and read grants. */
class AudioQueueProbe : Instrumentation() {
    private val result = Bundle()
    private val prefix = "YKQ-" + UUID.randomUUID().toString().take(12)
    private lateinit var assets: Map<String, ByteArray>
    private val attempts = ConcurrentHashMap<String, AtomicInteger>()
    private val active = AtomicInteger()
    private val peak = AtomicInteger()
    private val releaseVideo = CompletableDeferred<Unit>()
    private val continueListing = CompletableDeferred<Unit>()

    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val start = SystemClock.elapsedRealtime()
        try {
            phase("guard")
            if (Build.VERSION.SDK_INT < 29) error("This test requires an API 29+ emulator")
            check(Build.HARDWARE in setOf("ranchu", "goldfish"))
            val app = targetContext.applicationContext as TestApp
            check(app.folders.current.name == "YouKachQA" && app.testFetch == null)
            assets = listOf("mp4", "m4a", "mp3").associateWith { ext ->
                app.assets.open("check.$ext").use { it.readBytes() }.also { check(it.size > PART) }
            }
            runBlocking { withTimeout(if (Build.VERSION.SDK_INT == 30) 480_000L else 180_000L) { exercise(app) } }
            phase("done")
            result.putString("check", "PASS")
        } catch (e: Exception) {
            result.putString("check", "FAILED " + e.javaClass.simpleName)
            result.putString("line", e.stackTrace.firstOrNull { it.fileName == "AudioQueueProbe.kt" }.toString())
        }
        result.putLong("elapsed_ms", SystemClock.elapsedRealtime() - start)
        finish(if (result.getString("check") == "PASS") -1 else 1, result)
    }

    private fun phase(name: String) = result.putString("phase", name)

    // Adjacent rows share a name but contain distinct, valid ISO free atoms or ID3v1 tags.
    private fun row(n: Int) = """{"id":"-900_$n","title":"$prefix-${(n - 1) / 2}"}"""
    private fun payload(task: Transfer): ByteArray {
        val n = task.url.substringAfterLast('_').toByte()
        val tag = if (task.isMp3) ByteArray(128).apply {
            "TAG$n".toByteArray().copyInto(this)
        } else byteArrayOf(0, 0, 0, 9, 102, 114, 101, 101, n)
        return assets.getValue(task.ext) + tag
    }

    private suspend fun fetch(task: Transfer, directory: File, report: (DownloadProgress) -> Unit, single: String): File {
        val current = active.incrementAndGet()
        peak.updateAndGet { maxOf(current, it) }
        try {
            check(current <= 2)
            val attempt = attempts.computeIfAbsent(task.id) { AtomicInteger() }.incrementAndGet()
            val bytes = payload(task)
            val part = File(directory, "clip.${task.ext}.part")
            withContext(Dispatchers.IO) {
                if (attempt == 1) part.outputStream().use { it.write(bytes, 0, PART) }
                else check(task.id == single && attempt == 2 && part.readBytes().contentEquals(bytes.copyOf(PART)))
            }
            report(DownloadProgress(PART.toLong(), bytes.size.toLong()))
            if (task.id == single && attempt == 1) awaitCancellation()
            if (!task.isAudio) releaseVideo.await()
            return withContext(Dispatchers.IO) {
                FileOutputStream(part, true).use { it.write(bytes, PART, bytes.size - PART) }
                File(directory, "clip.${task.ext}").also { check(part.renameTo(it)) }
            }
        } finally { active.decrementAndGet() }
    }

    // Hold each listing after the preview. Remaining rows must inherit an audio-only pause.
    private suspend fun subscribe(queue: TransferQueue, source: String, range: IntRange, limit: Int, tree: String) {
        val feed = Catalog(source)
        feed.loadFrom(Dispatchers.Main.immediate) { emit ->
            emit(row(range.first))
            continueListing.await()
            for (n in range) emit(row(n)) // includes one duplicate
        }
        try {
            val first = feed.state.first { it.videos.isNotEmpty() || !it.loading }
            check(first.loading)
            val preview = first.videos.single().task(limit, tree)
            withContext(Dispatchers.Main) { check(queue.start(listOf(preview), feed, limit) == Submission.ADDED) }
        } finally { withContext(NonCancellable + Dispatchers.Main) { feed.detach() } }
    }

    @androidx.annotation.RequiresApi(29)
    private suspend fun exercise(app: TestApp) {
        val queue = app.queue
        queue.loaded.await()
        // An interrupted previous test may have left its own generated fixtures behind.
        // Never delete a file until both the private test tag and the exact generated bytes match.
        val left = queue.items.value
        if (left.isNotEmpty()) {
            val marker = Regex("YKQ-[a-f0-9]{8}-[a-f0-9]{3}-[0-9]+")
            check(left.size <= 28 && left.all { task ->
                task.stage == Stage.FINISHED && marker.matches(task.title) &&
                    task.url.substringAfterLast('_').toIntOrNull() in 1..14 && task.bytes == payload(task).size.toLong() &&
                    savedDocument(app.packageName, task)?.let { uri ->
                        app.contentResolver.openInputStream(uri)?.use { it.readBytes().contentEquals(payload(task)) }
                    } == true
            })
            remove(queue, left)
            result.putInt("recovered", left.size)
        }
        check(queue.items.value.isEmpty() && queue.scanning.value == 0)
        val playlist = VkLinks.PLAYLIST + "-900_1"
        val channel = VkLinks.CHANNEL + "youkachqa"
        val videos = (1..14).map { n -> checkNotNull(parseEntry(row(n), if (n <= 7) playlist else channel)).second }
        val single = videos.first().task(AUDIO_LIMIT)
        val paired = videos.map { it.task(720) }
        val urls = videos.mapTo(hashSetOf()) { it.url }
        fun ours(t: Transfer) = t.title.startsWith(prefix) && t.url in urls
        val tree = app.folders.current.tree.takeIf { value ->
            val uri = value.toUri()
            uri.authority == "com.android.externalstorage.documents" && DocumentsContract.isTreeUri(uri) &&
                DocumentsContract.getTreeDocumentId(uri).substringAfterLast('/').substringAfterLast(':') == "YouKachQA" &&
                app.contentResolver.persistedUriPermissions.any {
                    it.isReadPermission && it.isWritePermission && it.uri.toString() == value
                }
        }.orEmpty()
        val db = TransferDatabase(app)
        app.testFetch = { t, directory, report ->
            check(ours(t))
            fetch(t, directory, report, single.id)
        }
        try {
            phase("single")
            withContext(Dispatchers.Main) {
                check(queue.start(listOf(single)) == Submission.ADDED)
                check(queue.start(listOf(videos.first().task(AUDIO_LIMIT))) == Submission.DUPLICATE)
                check(queue.start(paired) == Submission.ADDED)
            }
            queue.progress.first { it.keys == setOf(single.id, paired.first().id) }
            phase("subscribe")
            subscribe(queue, playlist, 2..7, AUDIO_LIMIT, tree)
            subscribe(queue, channel, 8..14, AUDIO_MP3_LIMIT, "")
            phase("pause-audio")
            withContext(Dispatchers.Main) {
                check(queue.scanning.value == 2)
                queue.pauseAll(DownloadFilter.AUDIO)
            }
            continueListing.complete(Unit)
            queue.scanning.first { it == 0 }
            queue.progress.first { it.keys == setOf(paired[0].id, paired[1].id) }
            val mixed = queue.items.value
            check(mixed.size == 28 && mixed.all(::ours))
            val audio = DownloadFilter.AUDIO.visible(mixed)
            check(audio.size == 14 && audio.all { it.stage == Stage.PAUSED })
            check(audio.single { it.id == single.id }.partialBytes == PART.toLong())
            check(audio.count { it.isMp3 } == 7)
            check(DownloadFilter.VIDEO.visible(mixed).all { it.active })
            withContext(Dispatchers.Main) { queue.awaitWrites() }
            check(db.load().filter { it.stage == Stage.PAUSED }.toSet() == audio.toSet())
            result.putInt("paused", audio.size)
            phase("resume-audio")
            withContext(Dispatchers.Main) { check(queue.resume(filter = DownloadFilter.AUDIO) == Submission.ADDED) }
            releaseVideo.complete(Unit)
            val saved = queue.items.first { rows -> rows.none { it.active } }
            check(saved.size == 28 && saved.all { it.stage == Stage.FINISHED && ours(it) })
            check(peak.get() == 2 && active.get() == 0 && queue.progress.value.isEmpty())
            check(saved.all { attempts[it.id]?.get() == (if (it.id == single.id) 2 else 1) })
            check(saved.map { it.uri }.distinct().size == saved.size)
            check(saved.groupBy { it.url }.values.all { pair -> pair.size == 2 && pair.count { it.isAudio } == 1 })
            // The service sets StateFlow.value on Main immediately before enqueuing the write.
            withContext(Dispatchers.Main) { queue.awaitWrites() }
            check(db.load().toSet() == saved.toSet())
            result.putString("resume", "PASS")
            result.putString("sqlite", "PASS")
            result.putInt("peak", peak.get())
            result.putInt("saved", saved.size)
            result.putInt("unique_uris", saved.map { it.uri }.distinct().size)
            result.putInt("single", 1)
            result.putInt("playlist", audio.count { it.ext == "m4a" && it.id != single.id })
            result.putInt("channel", audio.count { it.ext == "mp3" })
            result.putInt("videos", paired.size)
            result.putLong("bytes", saved.sumOf { it.bytes })
            phase("integrity")
            val names = saved.map { verify(app, it) }
            check(names.distinct().size == saved.size)
            result.putString("mediaStore", "PASS")
            result.putString("grants", "PASS")
            result.putString("saf", if (tree.isEmpty()) "SKIPPED no local grant" else "PASS")
            phase("delete-audio")
            val tracks = DownloadFilter.AUDIO.visible(saved)
            val clips = DownloadFilter.VIDEO.visible(saved)
            remove(queue, tracks)
            check(queue.items.value.toSet() == clips.toSet() && db.load().toSet() == clips.toSet())
            clips.forEach { verify(app, it) }
            phase("delete-video")
            remove(queue, clips)
            check(db.load().isEmpty() && queue.items.value.isEmpty())
            for (t in saved.filter { it.folder.isEmpty() }) {
                app.contentResolver.query(t.uri.toUri(), arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                    check(it.count == 0)
                }
            }
            while (saved.any { partialFolder(app, it.id).exists() }) delay(50)
            result.putString("cleanup", "PASS")
        } finally {
            try {
                withContext(NonCancellable) {
                    continueListing.complete(Unit)
                    releaseVideo.complete(Unit)
                    withContext(Dispatchers.Main) { queue.items.value.filter(::ours).forEach(queue::cancel) }
                    withTimeout(20_000) {
                        queue.scanning.first { it == 0 }
                        queue.items.first { rows -> rows.none { ours(it) && it.active } }
                        queue.removingFiles.first { !it }
                        remove(queue, queue.items.value.filter(::ours))
                    }
                }
            } finally {
                app.testFetch = null
                db.close()
                val manager = app.getSystemService(NotificationManager::class.java)
                for (notice in manager.activeNotifications) {
                    if (notice.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.startsWith(prefix) == true)
                        manager.cancel(notice.tag, notice.id)
                }
            }
        }
    }

    private suspend fun remove(queue: TransferQueue, rows: List<Transfer>) {
        if (rows.isEmpty()) return
        val ids = rows.mapTo(hashSetOf()) { it.id }
        withContext(Dispatchers.Main) { queue.removeHistory(ids, includeFiles = true) }
        queue.removingFiles.first { !it }
        queue.awaitWrites()
        check(queue.items.value.none { it.id in ids })
    }

    @androidx.annotation.RequiresApi(29)
    private fun verify(app: TestApp, t: Transfer): String {
        val uri = checkNotNull(savedDocument(app.packageName, t))
        val resolver = app.contentResolver
        val index = t.url.substringAfterLast('_').toInt()
        check(t.ext == when {
            !t.isAudio -> "mp4"
            index <= 7 -> "m4a"
            else -> "mp3"
        })
        val mime = when (t.ext) {
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            else -> "video/mp4"
        }
        check(t.matchesSavedDocument(app, uri))
        val player = playbackIntent(app, uri, t)
        check(player.type == mime && player.flags == 0 && player.data == null)
        check(player.getStringExtra(PlayerActivity.EXTRA_DOCUMENT) == t.uri)
        for (share in listOf(false, true)) {
            val read = readIntent(uri, mime, share)
            check(read.type == mime && read.flags == Intent.FLAG_GRANT_READ_URI_PERMISSION)
            check(read.clipData?.itemCount == 1 && read.clipData?.getItemAt(0)?.uri == uri)
            check(read.action == if (share) Intent.ACTION_SEND else Intent.ACTION_VIEW)
        }
        val fields = if (t.folder.isEmpty()) arrayOf(OpenableColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
            MediaStore.MediaColumns.IS_PENDING) else arrayOf(OpenableColumns.DISPLAY_NAME)
        val name = checkNotNull(resolver.query(uri, fields, null, null, null)).use {
            check(it.count == 1 && it.moveToFirst())
            if (t.folder.isEmpty()) {
                val root = "${Environment.DIRECTORY_DOWNLOADS}/YouKach"
                check(it.getString(1).trimEnd('/') == if (t.isAudio) "$root/Аудио" else root)
                check(it.getString(2) == app.packageName && it.getInt(3) == 0)
            } else {
                val tree = DocumentsContract.getTreeDocumentId(t.folder.toUri())
                check(DocumentsContract.getDocumentId(uri).substringBeforeLast('/') == "$tree/Аудио")
            }
            it.getString(0)
        }
        check(name.startsWith(prefix) && name.endsWith(".${t.ext}"))
        val data = checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
        check(data.size.toLong() == t.bytes && data.contentEquals(payload(t)))
        return "${t.folder}/$name"
    }

    private companion object { const val PART = 4096 }
}
