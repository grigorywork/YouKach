package ru.youkach.app

import android.app.Instrumentation
import android.os.Bundle
import androidx.core.net.toUri
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
import java.net.ServerSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Two independent instrumentation processes. The previous loopback media URL dies on exit. */
class ResumeProbe : Instrumentation() {
    private var pause = false
    private var hours = 0
    private val result = Bundle()
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        pause = arguments?.getString("phase") == "pause"
        hours = arguments?.getString("hours")?.toIntOrNull() ?: 0
        start()
    }
    override fun onStart() {
        try {
            require(hours == 48 || hours == 72)
            runBlocking { withTimeout(480_000) { exercise(targetContext.applicationContext as TestApp) } }
            result.putString("check","PASS")
        } catch (e: Exception) {
            result.putString("check","FAILED " + e.stackTraceToString().take(900))
        }
        finish(if (result.getString("check") == "PASS") -1 else 1, result)
    }

    private suspend fun exercise(app: TestApp) {
        val queue = app.queue
        queue.loaded.await()
        val id = "39d2bd19-f412-42dc-bfc8-64d47a0347$hours"
        val dir = partialFolder(app,id)
        val seed = app.assets.open("check.mp4").use { it.readBytes() }
        val pad = 4*1024*1024
        val movie = ByteBuffer.allocate(seed.size + pad + 8)
            .put(seed).putInt(pad+8).put("free".toByteArray()).put(ByteArray(pad) { it.toByte() }).array()
        val task = Transfer(Links.WATCH+"abcdefghijk","Pause-$hours", "v",180,"mp4",movie.size.toLong(),id=id)
        val offsets = CopyOnWriteArrayList<Int>()
        val server = ServerSocket(0,4,InetAddress.getByName("127.0.0.1"))
        val tag = if (pause) "old" else "new"
        val url = "http://127.0.0.1:${server.localPort}/$tag.mp4"
        val info = File(app.cacheDir,"resume-test.json")
        info.writeText("""{"id":"local","title":"Pause","extractor":"generic","extractor_key":"Generic","webpage_url":"$url","formats":[{"format_id":"v","url":"$url","ext":"mp4","vcodec":"avc1","acodec":"none","width":320,"height":180,"filesize":${movie.size}}]}""")
        thread(isDaemon=true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    socket.use { s ->
                        s.soTimeout = 240_000
                        val input = s.getInputStream().bufferedReader()
                        check(input.readLine().startsWith("GET /$tag.mp4 "))
                        val headers = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                        val range = headers.find { it.startsWith("Range:",true) }
                        val start = range?.substringAfter("bytes=")?.substringBefore("-")?.toInt() ?: 0
                        offsets.add(start)
                        val head = if (start == 0) "200 OK" else
                            "206 Partial Content\r\nContent-Range: bytes $start-${movie.lastIndex}/${movie.size}"
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 $head\r\nConnection: close\r\nContent-Type: video/mp4\r\nContent-Length: ${movie.size-start}\r\n\r\n".toByteArray())
                        out.write(movie,start,if (pause) pad/2 else movie.size-start)
                        out.flush()
                        if (pause) input.read()
                    }
                }
            }
        }
        fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        app.testFetch = { t,folder,report ->
            check(t.id==id && folder==dir)
            withContext(Dispatchers.IO) {
                Engine.warm(app)
                Engine.fetch(t,folder,info,report)
                DownloadRequests.output(folder)
            }
        }
        val database = TransferDatabase(app)
        try {
            result.putString("phase",tag)
            result.putInt("hours",hours)
            if (pause) {
                // Only reset a previous interrupted run of this debug fixture.
                queue.items.value.find { it.id == id }?.let { prior ->
                    check(prior.url == task.url && prior.title == task.title && !prior.active && prior.uri.isEmpty())
                    withContext(Dispatchers.Main) {
                        if (prior.stage == Stage.PAUSED) queue.cancel(prior)
                        queue.removeHistory(setOf(id),false)
                    }
                    queue.awaitWrites()
                }
                check(queue.items.value.none { it.id==id })
                withContext(Dispatchers.Main) { check(queue.start(listOf(task)) == Submission.ADDED) }
                while (Resume.bytes(dir) < 512*1024) {
                    check(queue.items.value.none { it.id==id && it.stage==Stage.FAILED }) { "Initial download failed" }
                    delay(200)
                }
                withContext(Dispatchers.Main) { if (hours==48) queue.pause(task) else queue.pauseAll() }
                val record = withTimeout(60_000) {
                    queue.items.first { list -> list.any { it.id==id && it.stage==Stage.PAUSED } }.single { it.id==id }
                }
                withTimeout(60_000) {
                    while (database.load().none { it.id==id && it.stage==Stage.PAUSED }) delay(150)
                }
                val part = File(dir,"clip.mp4.part")
                check(part.length()==record.partialBytes && part.length() in 1 until movie.size.toLong())
                check(movie.copyOf(part.length().toInt()).contentEquals(part.readBytes()))
                check(offsets.toList()==listOf(0))
                val past = System.currentTimeMillis() - hours*3600_000L
                dir.listFiles()!!.forEach { check(it.setLastModified(past)) }
                check(dir.setLastModified(past))
                result.putLong("partial",part.length())
                result.putString("prefix",hash(part.readBytes()))
            } else {
                val record = queue.items.value.single { it.id==id }
                check(record.stage==Stage.PAUSED)
                val part = File(dir,"clip.mp4.part")
                check(part.length()==record.partialBytes && record.partialBytes>0)
                check(System.currentTimeMillis()-part.lastModified() >= hours*3600_000L-1000L)
                result.putString("prefix",hash(part.readBytes()))
                withContext(Dispatchers.Main) {
                    check(queue.resume(if (hours==48) id else null)==Submission.ADDED)
                }
                val saved = queue.items.first { list -> list.any { it.id==id && it.stage in setOf(Stage.FINISHED,Stage.FAILED) } }.single { it.id==id }
                check(saved.stage==Stage.FINISHED) { "Resume failed: " + saved.error }
                val uri = saved.uri.toUri()
                try {
                    val bytes = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                    check(hash(bytes)==hash(movie))
                    check(offsets.single().toLong()==record.partialBytes)
                    result.putLong("offset",record.partialBytes)
                    result.putInt("bytes",bytes.size)
                    result.putString("sha256",hash(bytes))
                } finally { app.contentResolver.delete(uri,null,null) }
                while (database.load().none { it.id==id && it.stage==Stage.FINISHED } || dir.exists()) delay(100)
                database.write(listOf(task),delete=true)
            }
        } finally {
            app.testFetch = null
            database.close()
            server.close()
            info.delete()
        }
    }
}
