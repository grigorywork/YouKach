package ru.youkach.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

class TransferDatabase(c: Context) : SQLiteOpenHelper(c,"history.db",null,1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE task (id TEXT PRIMARY KEY, payload TEXT NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion:Int,newVersion:Int) = Unit
    fun load(): List<Transfer> = readableDatabase.rawQuery("SELECT payload FROM task ORDER BY rowid DESC",null).use { rows ->
        buildList {
            while(rows.moveToNext()) {
                runCatching { Transfer.restore(JSONObject(rows.getString(0))) }.getOrNull()?.let { add(it) }
            }
        }
    }
    fun write(tasks: List<Transfer>, delete:Boolean=false) {
        val db=writableDatabase
        db.beginTransaction()
        try {
            for(t in tasks) {
                val where=arrayOf(t.id)
                if(delete) db.delete("task","id=?",where)
                else {
                    val values=ContentValues().apply { put("id",t.id); put("payload",t.json().toString()) }
                    if(db.update("task",values,"id=?",where)==0) db.insertOrThrow("task",null,values)
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
}
