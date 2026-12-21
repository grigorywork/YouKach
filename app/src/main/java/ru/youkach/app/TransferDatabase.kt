package ru.youkach.app

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteStatement
import androidx.core.database.sqlite.transaction
import org.json.JSONObject

class TransferDatabase(c: Context, name: String = "history.db") : SQLiteOpenHelper(c, name, null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE task (id TEXT PRIMARY KEY, payload TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun load(): List<Transfer> =
        readableDatabase.rawQuery("SELECT payload FROM task ORDER BY rowid DESC", null).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    runCatching { Transfer.restore(JSONObject(rows.getString(0))) }.getOrNull()?.let { add(it) }
                }
            }
        }

    fun write(tasks: List<Transfer>, delete: Boolean = false) {
        if (tasks.isEmpty()) return
        writableDatabase.transaction {
            if (delete) {
                compileStatement("DELETE FROM task WHERE id=?").use { remove ->
                    for (t in tasks) {
                        remove.bindString(1, t.id)
                        remove.executeUpdateDelete()
                    }
                }
            } else {
                // Keep rowid stable on retry. SQLite on Android 8 predates ON CONFLICT DO UPDATE.
                compileStatement("UPDATE task SET payload=? WHERE id=?").use { update ->
                    compileStatement("INSERT INTO task (payload,id) VALUES (?,?)").use { insert ->
                        for (t in tasks) {
                            val data = t.json().toString()
                            update.bindTask(data, t.id)
                            if (update.executeUpdateDelete() == 0) {
                                insert.bindTask(data, t.id)
                                insert.executeInsert()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun SQLiteStatement.bindTask(payload: String, id: String) {
        bindString(1, payload)
        bindString(2, id)
    }
}
