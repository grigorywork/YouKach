package ru.youkach.app

import java.io.IOException
import java.nio.file.*
import java.util.concurrent.atomic.AtomicInteger

/** Leave four real jobs in SQLite for another JVM. The fixture server will be gone on restart. */
internal fun prepareOfflineAudio(tools: Tools, root: Path) {
    val home = Files.createDirectories(root.resolve("restart"))
    val target = prepareDirectory(home.toString(),true)
    Library(home).use { db ->
        for ((n,mode) in listOf(1 to AUDIO_MP3_LIMIT,5 to AUDIO_LIMIT,4 to AUDIO_LIMIT,9 to AUDIO_MP3_LIMIT)) {
            val job = Entry(Links.WATCH+"qa00000000$n","Initial title",2).task(mode,target)
            check(db.enqueue(job))
            val t = checkNotNull(db.claim())
            val work = workFolder(t)
            val output = work.resolve("clip.audio." + t.ext)
            val checkpoint = AudioCheckpoint(db.audioProof(t.id)) { title, proof -> db.saveAudio(t,title,proof) }
            val stop = Stop()
            val result = runCatching {
                tools.download(t,stop,checkpoint) { p ->
                    if (p.conversion.isNotEmpty()) when (n) {
                        1 -> stop.cancel()
                        // Force a real FFmpeg -n failure instead of pretending the encoder failed.
                        5 -> Files.writeString(output,"busy",StandardOpenOption.CREATE_NEW)
                    }
                }
            }
            check(!db.audioProof(t.id).isNullOrEmpty())
            check(db.lookup(t.id)?.task?.title=="Локальный ролик $n")
            when (n) {
                1 -> {
                    check(result.exceptionOrNull() is InterruptedException && !Files.exists(output))
                    val input = work.resolve("clip.mp4")
                    check(Files.mismatch(input,root.resolve("mixed-aac.mp4")) == -1L)
                    db.pause(t.id,Files.size(input),Files.size(input))
                    Files.writeString(output,"incomplete output")
                }
                5 -> {
                    check(result.exceptionOrNull() is IOException && !Files.exists(output))
                    db.fail(t.id,"Encoder failure")
                }
                4 -> {
                    val direct = result.getOrThrow()
                    check(direct.file==work.resolve("clip.m4a"))
                    val unavailable = Files.move(work,work.resolveSibling("unavailable"))
                    check(runCatching { publish(t,direct) }.isFailure)
                    Files.move(unavailable,work)
                    db.fail(t.id,"Publish failure")
                }
                9 -> {
                    check(result.getOrThrow().file==output)
                    Files.writeString(output,"stale conversion")
                    // Simulate process death between preparing the MP3 and publishing it.
                }
            }
        }
    }
}

private fun rejectChanges(t: Transfer, proof: String, tools: Tools) {
    val work = workFolder(t)
    val source = work.resolve("clip.mp4")
    val original = Files.readAllBytes(source)
    val stamp = Files.getLastModifiedTime(source)
    val checkpoint = AudioCheckpoint(proof) { _,_ -> error("Replaced a saved checkpoint") }
    fun reject(job: Transfer = t) {
        val error = runCatching { tools.download(job,Stop(),checkpoint) {} }.exceptionOrNull()
        check(error is UserProblem && "изменился" in error.message.orEmpty()) { "Accepted damaged input: $error" }
    }
    Files.write(source,original.clone().apply { this[lastIndex] = (last()+1).toByte() })
    Files.setLastModifiedTime(source,stamp)
    reject()
    Files.write(source,original)
    Files.move(source,work.resolve("clip.mov"))
    reject()
    Files.move(work.resolve("clip.mov"),source)
    val part = Files.writeString(work.resolve("clip.mp4.part"),"fragment")
    reject()
    Files.delete(part)
    if (!windows) {
        val outside = Files.move(source,work.resolveSibling("substituted.mp4"))
        Files.createSymbolicLink(source,outside)
        reject()
        Files.delete(source)
        Files.move(outside,source)
    }
    reject(t.copy(url=Links.WATCH+"qa000000008"))
    reject(t.copy(ext="m4a",selector=AUDIO_SELECTOR))
    val foreign = t.copy(id=java.util.UUID.randomUUID().toString())
    Files.copy(source,Files.createDirectory(workFolder(foreign)).resolve("clip.mp4"))
    reject(foreign)
    clearParts(foreign)
}

fun main(args: Array<String>) {
    val home = Path.of(args[0]).toRealPath().resolve("restart")
    val requests = AtomicInteger()
    val offline = object : Tools(Path.of("bin").toAbsolutePath()) {
        override fun source(url: String): List<String> {
            requests.incrementAndGet()
            error("Offline retry requested the remote source")
        }
    }
    val db = Library(home)
    val tasks = db.shelf(0).history.rows.map { it.task }
    check(tasks.size==4 && tasks.count { it.stage==Stage.FAILED }==3)
    val paused = tasks.single { it.stage==Stage.PAUSED }
    rejectChanges(paused,checkNotNull(db.audioProof(paused.id)),offline)
    Queue(db,offline,{},{ error(it) }).use { queue ->
        queue.serialTest {
            for (t in tasks) {
                if (t.stage==Stage.PAUSED) resume(t.id) else retry(t.id)
            }
        }
        val end = System.nanoTime()+60_000_000_000L
        while (queue.serialTest { library.shelf(0).active > 0 }) {
            check(System.nanoTime()<end)
            Thread.sleep(50)
        }
        queue.serialTest {
            for (t in tasks) {
                val item = checkNotNull(library.lookup(t.id))
                check(item.task.stage==Stage.FINISHED) { item.error }
                check(verifiedFile(item).fileName.toString()==t.title+"."+t.ext)
                check(!Files.exists(workFolder(t)) && library.audioProof(t.id)==null)
            }
        }
    }
    check(requests.get()==0)
    println("Offline audio retry PASS · network lookups 0")
}
