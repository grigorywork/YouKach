package ru.youkach.app

import java.nio.file.*
import java.util.concurrent.TimeUnit

/** New JVM for each phase. Only the source lookup is redirected to an isolated local clip. */
fun main(args: Array<String>) {
    val root = Path.of(args[0]).toRealPath()
    val phase = args[1]
    val minimum = args.getOrNull(2)?.toLongOrNull() ?: (1024*1024L)
    val ext = args.getOrNull(3) ?: "mp4"
    val audio = ext != "mp4"
    val selector = when (ext) {
        "mp3" -> AUDIO_MP3_SELECTOR
        "m4a" -> AUDIO_SELECTOR
        else -> if (minimum > Int.MAX_VALUE) "v" else "auto"
    }
    val job = Transfer(Links.WATCH+"abcdefghijk", "Resume", selector, 0, ext, 0L,
        id = "65898bbb-cb02-40c1-b934-fa43aa0da896", folder = prepareDirectory(root.toString(),audio))
    val tools = object : Tools(Path.of("bin").toAbsolutePath()) {
        override fun source(url: String) = listOf("--no-clean-info-json", "--load-info-json", root.resolve("info.json").toString())
    }
    val errors = java.util.concurrent.ConcurrentLinkedQueue<String>()
    val store = Library(root)
    Queue(store,tools,{}, { errors.add(it) }).use { queue ->
        fun await(test: Queue.() -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(if (minimum > Int.MAX_VALUE) 1200 else 70)
            while (!queue.serialTest(test)) {
                if (errors.isNotEmpty() || System.nanoTime() > deadline) {
                    error("Timed out in $phase: " + queue.serialTest { library.lookup(job.id)?.error } + " " + errors)
                }
                Thread.sleep(60)
            }
        }
        if (phase == "pause") {
            queue.serialTest { check(library.enqueue(job)); pump() }
            await { Resume.bytes(workFolder(job).toFile()) > minimum }
            queue.serialTest { if (audio) pauseAll(MediaFilter.AUDIO) else if (minimum > Int.MAX_VALUE) pauseAll() else pause(job.id) }
            await { library.lookup(job.id)?.task?.stage == Stage.PAUSED && !progress.containsKey(job.id) }
            queue.serialTest {
                check(!library.enqueue(job.copy(id = "f".repeat(32))))
                check(library.shelf(0).paused == 1 && library.shelf(0).active == 0)
                check(library.lookup(job.id)!!.task.partialBytes > 0)
            }
        } else {
            queue.serialTest {
                val previous = library.lookup(job.id)!!.task
                if (previous.stage == Stage.FAILED) retry(job.id) else {
                    check(previous.stage == Stage.PAUSED && previous.partialBytes > 0)
                    if (audio) resume(filter=MediaFilter.AUDIO) else if (minimum > Int.MAX_VALUE) resume() else resume(job.id)
                }
            }
            if (phase == "changed") {
                await { library.lookup(job.id)?.task?.stage == Stage.FAILED }
                queue.serialTest { check(library.lookup(job.id)!!.error.contains("изменились")) }
            } else {
                await { library.lookup(job.id)?.task?.stage == Stage.FINISHED }
                queue.serialTest { check(!Files.exists(workFolder(job)) && library.shelf(0).paused == 0) }
            }
        }
        check(errors.isEmpty())
    }
}
