package ru.youkach.app

import java.nio.file.*
import java.util.concurrent.TimeUnit
import java.util.concurrent.CompletableFuture

/** New JVM for each phase. Only the source lookup is redirected to an isolated local clip. */
fun main(args: Array<String>) {
    val root = Path.of(args[0]).toRealPath()
    val phase = args[1]
    val minimum = args.getOrNull(2)?.toLongOrNull() ?: (1024*1024L)
    val job = Transfer(Links.WATCH+"abcdefghijk", "Resume", if (minimum > Int.MAX_VALUE) "v" else "auto", 0, "mp4", 0L,
        id = "65898bbb-cb02-40c1-b934-fa43aa0da896", folder = root.toString())
    val tools = object : Tools(Path.of("bin").toAbsolutePath()) {
        override fun source(url: String) = listOf("--no-clean-info-json", "--load-info-json", root.resolve("info.json").toString())
    }
    val errors = java.util.concurrent.ConcurrentLinkedQueue<String>()
    val store = Library(root)
    Queue(store,tools,{}, { errors.add(it) }).use { queue ->
        fun <T> serial(task: Queue.() -> T): T {
            val result = CompletableFuture<T>()
            queue.action { try { result.complete(task()) } catch (e: Throwable) { result.completeExceptionally(e) } }
            return result.get(15,TimeUnit.SECONDS)
        }
        fun await(test: Queue.() -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(if (minimum > Int.MAX_VALUE) 1200 else 70)
            while (!serial(test)) {
                if (errors.isNotEmpty() || System.nanoTime() > deadline) {
                    error("Timed out in $phase: " + serial { library.lookup(job.id)?.error } + " " + errors)
                }
                Thread.sleep(60)
            }
        }
        if (phase == "pause") {
            serial { check(library.enqueue(job)); pump() }
            await { Resume.bytes(workFolder(job).toFile()) > minimum }
            serial { if (minimum > Int.MAX_VALUE) pauseAll() else pause(job.id) }
            await { library.lookup(job.id)?.task?.stage == Stage.PAUSED && !progress.containsKey(job.id) }
            serial {
                check(!library.enqueue(job.copy(id = "f".repeat(32))))
                check(library.shelf(0).paused == 1 && library.shelf(0).active == 0)
                check(library.lookup(job.id)!!.task.partialBytes > 0)
            }
        } else {
            serial {
                val previous = library.lookup(job.id)!!.task
                if (previous.stage == Stage.FAILED) retry(job.id) else {
                    check(previous.stage == Stage.PAUSED && previous.partialBytes > 0)
                    if (minimum > Int.MAX_VALUE) resume() else resume(job.id)
                }
            }
            if (phase == "changed") {
                await { library.lookup(job.id)?.task?.stage == Stage.FAILED }
                serial { check(library.lookup(job.id)!!.error.contains("изменились")) }
            } else {
                await { library.lookup(job.id)?.task?.stage == Stage.FINISHED }
                serial { check(!Files.exists(workFolder(job)) && library.shelf(0).paused == 0) }
            }
        }
        check(errors.isEmpty())
    }
}
