package com.example.shiina.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.example.shiina.core.learn.memory.MemoryDb

/** The Android framework-SQLite implementation of the core memory db seam.
 *  The database lives at `filesDir/memory/memory.db` — inside the `memory/`
 *  directory both backup rule files already exclude — so the plaintext
 *  SQLite store (live records live there; see [MemoryRuntime]) never enters
 *  cloud backup or device transfer. WAL sidecars sit beside it in the same
 *  excluded directory. */
class AndroidMemoryDb(context: Context) : MemoryDb {
    private val app = context.applicationContext
    private val helper = MemoryHelper(app)
    private val db: SQLiteDatabase get() = helper.writableDatabase

    init {
        // One-time move: the DB used to live at the files root, outside the
        // backup-excluded memory/ directory. Move it (and WAL sidecars) in
        // before the helper opens it; SQLiteOpenHelper creates the parent
        // directory for the new path.
        val legacy = java.io.File(app.filesDir, "memory.db")
        val current = java.io.File(app.filesDir, "memory/memory.db")
        if (legacy.isFile && !current.isFile) {
            current.parentFile?.mkdirs()
            listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
                val from = java.io.File(app.filesDir, "memory.db$suffix")
                if (from.isFile) {
                    val to = java.io.File(app.filesDir, "memory/memory.db$suffix")
                    runCatching { from.renameTo(to) }
                }
            }
        }
    }

    override fun <T> transaction(block: () -> T): T {
        if (db.inTransaction()) return block()
        db.beginTransaction()
        try {
            val result = block()
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    override fun queryOne(sql: String, bind: List<Any?>) = queryAll(sql, bind).firstOrNull()

    override fun queryAll(sql: String, bind: List<Any?>): List<Map<String, Any?>> {
        val out = mutableListOf<Map<String, Any?>>()
        db.rawQuery(sql, bindArgs(bind)).use { rs ->
            while (rs.moveToNext()) {
                val row = HashMap<String, Any?>()
                for (i in 0 until rs.columnCount) {
                    val name = rs.columnNames[i]
                    row[name] = when (rs.getType(i)) {
                        android.database.Cursor.FIELD_TYPE_NULL -> null
                        android.database.Cursor.FIELD_TYPE_INTEGER -> rs.getLong(i)
                        android.database.Cursor.FIELD_TYPE_FLOAT -> rs.getDouble(i)
                        android.database.Cursor.FIELD_TYPE_BLOB -> rs.getBlob(i)
                        else -> rs.getString(i)
                    }
                }
                out += row
            }
        }
        return out
    }

    override fun lastInsertId(): Long = queryOne("SELECT last_insert_rowid() AS id")?.get("id") as? Long ?: 0L

    override fun update(sql: String, bind: List<Any?>): Int {
        val stmt = db.compileStatement(sql)
        try {
            bind.forEachIndexed { idx, v ->
                when (v) {
                    null -> stmt.bindNull(idx + 1)
                    is Boolean -> stmt.bindLong(idx + 1, if (v) 1L else 0L)
                    is Int -> stmt.bindLong(idx + 1, v.toLong())
                    is Long -> stmt.bindLong(idx + 1, v)
                    is Double -> stmt.bindDouble(idx + 1, v)
                    is Float -> stmt.bindDouble(idx + 1, v.toDouble())
                    is ByteArray -> stmt.bindBlob(idx + 1, v)
                    else -> stmt.bindString(idx + 1, v.toString())
                }
            }
            return stmt.executeUpdateDelete()
        } finally { stmt.close() }
    }

    override fun close() { helper.close() }

    private class MemoryHelper(context: Context) : SQLiteOpenHelper(context, "memory/memory.db", null, 2) {
        override fun onCreate(db: SQLiteDatabase) { db.enableWriteAheadLogging() }
        override fun onConfigure(db: SQLiteDatabase) { db.enableWriteAheadLogging() }
        override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) { }
        override fun onDowngrade(db: SQLiteDatabase, old: Int, new: Int) { }
    }
}

private fun bindArgs(bind: List<Any?>): Array<String> =
    bind.map { v ->
        when (v) {
            null -> ""
            is Boolean -> if (v) "1" else "0"
            else -> v.toString()
        }
    }.toTypedArray()
