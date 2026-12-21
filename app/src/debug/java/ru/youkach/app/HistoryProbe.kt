package ru.youkach.app

import android.app.Instrumentation
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.os.SystemClock
import androidx.core.database.sqlite.transaction
import java.util.UUID

/** Compare both implementations in the same process, on a dedicated throwaway database. */
class HistoryProbe : Instrumentation() {
    private val result = Bundle()
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val name = "bench-${UUID.randomUUID()}.db"
        try {
            TransferDatabase(targetContext, name).use { store ->
                val rows = List(500) { i ->
                    Entry(Links.WATCH + "qa${100000000 + i}", "Видео № $i", 90).task(720)
                        .copy(stage = Stage.FINISHED)
                }
                val updated = rows.map { it.copy(stage = Stage.CANCELED) }
                run(store, rows.take(20), updated.take(20), false)
                run(store, rows.take(20), updated.take(20), true)
                for (i in 0 until 6) {
                    for (compiled in listOf(i % 2 == 0, i % 2 != 0)) {
                        val label = if (compiled) "compiled" else "original"
                        result.putLong("${label}_${i}_ms", run(store, rows, updated, compiled))
                    }
                }
                result.putInt("rows_per_batch", rows.size)
            }
            result.putString("check", "PASS")
        } catch (e: Exception) {
            result.putString("check", "FAILED ${e.javaClass.simpleName}")
            result.putString("line", e.stackTrace.firstOrNull { it.fileName == "HistoryProbe.kt" }.toString())
        } finally {
            targetContext.deleteDatabase(name)
        }
        finish(if (result.getString("check") == "PASS") -1 else 1, result)
    }

    private fun run(store: TransferDatabase, rows: List<Transfer>, updated: List<Transfer>, compiled: Boolean): Long {
        fun write(batch: List<Transfer>, delete: Boolean = false) {
            if (compiled) store.write(batch, delete) else legacy(store.writableDatabase, batch, delete)
        }
        var start = SystemClock.elapsedRealtime()
        write(rows)
        var elapsed = SystemClock.elapsedRealtime() - start
        check(store.load() == rows.asReversed())
        // Updating a subset must preserve the original database order.
        val changed = updated.filterIndexed { index, _ -> index % 2 == 0 }
        start = SystemClock.elapsedRealtime()
        write(changed)
        elapsed += SystemClock.elapsedRealtime() - start
        check(store.load() == rows.mapIndexed { i, t -> if (i % 2 == 0) updated[i] else t }.asReversed())
        start = SystemClock.elapsedRealtime()
        write(rows, delete = true)
        elapsed += SystemClock.elapsedRealtime() - start
        check(store.load().isEmpty())
        return elapsed
    }

    private fun legacy(db: SQLiteDatabase, tasks: List<Transfer>, delete: Boolean) {
        db.transaction {
            for (t in tasks) {
                val where = arrayOf(t.id)
                if (delete) db.delete("task", "id=?", where)
                else {
                    val values = ContentValues().apply { put("id", t.id); put("payload", t.json().toString()) }
                    if (db.update("task", values, "id=?", where) == 0) db.insertOrThrow("task", null, values)
                }
            }
        }
    }
}
