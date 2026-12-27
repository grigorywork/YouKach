package ru.youkach.app

import android.app.Instrumentation
import android.os.Build
import android.os.Bundle
import android.os.SystemClock

/** Uses the production queue and SQLite helper inside an isolated, offline test APK. */
class HardHistoryProbe : Instrumentation() {
    private val result = Bundle()
    private var count = 0
    private val fullSize = (5L shl 30) + 103L

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        count = arguments?.getString("count")?.toIntOrNull() ?: 50_000
        start()
    }

    override fun onStart() {
        val context = targetContext
        val name = "stress.db"
        try {
            check(context.packageName == "ru.youkach.lab.history")
            check(count in 100..100_000)
            check(!context.getDatabasePath(name).exists())
            try {
                runTest(name)
            } finally {
                check(context.deleteDatabase(name))
            }
            result.putString("check", "PASS")
        } catch (e: Exception) {
            result.putString("check", "FAIL")
            result.putString("reason", e.javaClass.simpleName)
            result.putString("line", e.stackTrace.firstOrNull { it.fileName == "HardHistoryProbe.kt" }.toString())
        }
        finish(if (result.getString("check") == "PASS") -1 else 1, result)
    }

    private fun row(i: Int, updated: Boolean = false): Transfer {
        val phase = when {
            updated -> Stage.FINISHED
            i % 2 == 1 -> Stage.WAIT
            else -> Stage.FINISHED
        }
        return Transfer("https://example.invalid/clip/$i", "Серия $i · 8K", "auto", 4320,
            "mp4", fullSize + i, "row-$i", phase,
            uri = if (phase == Stage.FINISHED) "content://example.invalid/video/$i" else "")
    }

    private fun seed(name: String) {
        val tasks = ArrayList<Transfer>(count)
        TransferDatabase(targetContext, name).use { db ->
            for (start in 0 until count step 512) {
                val page = (start until minOf(start + 512, count)).map { row(it) }
                val added = queueAdditions(tasks, page)
                check(added == page)
                tasks.addAll(added)
                check(queueAdditions(tasks, page.filter { it.active }).isEmpty())
                db.write(added)
            }
            check(tasks.size == count && QueueOverview(tasks).count == count / 2)
            check(nextPending(tasks.asReversed(), emptySet())?.id == "row-1")
            val ordered = displayOrder(tasks.asReversed())
            for (i in 0 until count / 2) check(ordered[i].id == "row-${i * 2 + 1}")
            // Update interrupted items without moving their positions in history.
            db.write((1 until count step 10).map { row(it, updated = true) })
        }
    }

    private fun validate(name: String, afterDeletion: Boolean) {
        TransferDatabase(targetContext, name).use { db ->
            val actual = db.load()
            var position = 0
            var failures = 0
            for (i in count - 1 downTo 0) {
                if (afterDeletion && i % 4 == 0) continue
                val item = actual[position++]
                val source = row(i, updated = i % 10 == 1)
                if (source.active) {
                    check(item.stage == Stage.FAILED && item.error.isNotBlank())
                    check(item.copy(stage = source.stage, error = "") == source)
                    failures++
                } else check(item == source)
            }
            check(position == actual.size)
            check(QueueOverview(actual).count == 0)
            check(recentVideos(actual) == actual.filter { it.stage == Stage.FINISHED }.take(3))
            if (afterDeletion) {
                result.putInt("remaining", actual.size)
            } else {
                result.putInt("recovered_as_interrupted", failures)
                val ids = (0 until count step 4).mapTo(hashSetOf()) { "row-$it" }
                val (keep, remove) = removeFromHistory(actual, ids)
                check(remove.size == ids.size && keep.size + remove.size == count)
                db.write(remove, delete = true)
                result.putInt("deleted", remove.size)
            }
        }
    }

    private fun runTest(name: String) {
        val start = SystemClock.elapsedRealtime()
        result.putInt("api", Build.VERSION.SDK_INT)
        result.putLong("heap_limit_bytes", Runtime.getRuntime().maxMemory())
        result.putLong("first_file_bytes", fullSize)
        result.putInt("rows", count)
        seed(name)
        result.putLong("db_bytes", targetContext.getDatabasePath(name).length())
        validate(name, false)
        validate(name, true)
        result.putLong("elapsed_ms", SystemClock.elapsedRealtime() - start)
    }
}
