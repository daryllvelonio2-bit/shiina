package com.example.shiina.memory

import android.content.Context
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteProgram
import com.example.shiina.core.learn.memory.MemoryDb

/** The Android framework-SQLite implementation of the core memory db seam.
 *  The database lives at `filesDir/memory/memory.db` — inside the `memory/`
 *  directory both backup rule files already exclude — so the plaintext
 *  SQLite store (live records live there; see [MemoryRuntime]) never enters
 *  cloud backup or device transfer. WAL sidecars sit beside it in the same
 *  excluded directory.
 *
 *  Opened directly on the absolute file path: `SQLiteOpenHelper` rejects
 *  any database *name* containing '/' ("File memory/memory.db contains a
 *  path separator"), which aborted every task at startup. */
class AndroidMemoryDb(context: Context) : MemoryDb {
    private val app = context.applicationContext
    private val dbFile = java.io.File(app.filesDir, "memory/memory.db")

    private val db: SQLiteDatabase by lazy {
        // One-time move: the DB used to live at the files root, outside the
        // backup-excluded memory/ directory. Move it (and WAL sidecars) in
        // before opening; parents are created for the new path.
        val legacy = java.io.File(app.filesDir, "memory.db")
        if (legacy.isFile && !dbFile.isFile) {
            dbFile.parentFile?.mkdirs()
            listOf("", "-wal", "-shm", "-journal").forEach { suffix ->
                val from = java.io.File(app.filesDir, "memory.db$suffix")
                if (from.isFile) {
                    val to = java.io.File(app.filesDir, "memory/memory.db$suffix")
                    runCatching { from.renameTo(to) }
                }
            }
        }
        dbFile.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(dbFile, null).apply {
            enableWriteAheadLogging()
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
        // IMP-151: bind through rawQueryWithFactory (same precedent as
        // MiniAppSql) so null binds as SQL NULL via bindNull, never "".
        // rawQuery(String[]) cannot express NULL, so the old bindArgs
        // turned nulls into empty strings on the read path.
        db.rawQueryWithFactory({ _, driver, table, query ->
            bindQuery(driver, bind)
            SQLiteCursor(driver, table, query)
        }, sql, null, null).use { rs ->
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
                    is Double -> stmt.bindDouble(idx + 1, v.toDouble())
                    is Float -> stmt.bindDouble(idx + 1, v.toDouble())
                    is ByteArray -> stmt.bindBlob(idx + 1, v)
                    else -> stmt.bindString(idx + 1, v.toString())
                }
            }
            return stmt.executeUpdateDelete()
        } finally { stmt.close() }
    }

    override fun close() {
        if (db.isOpen) db.close()
    }
}

/** IMP-151: typed bind for query args; null -> SQL NULL ([SQLiteProgram.bindNull]), matching [update]'s stmt.bindNull. */
private fun bindQuery(program: SQLiteProgram, bind: List<Any?>) {
    bind.forEachIndexed { idx, v ->
        val at = idx + 1
        when (v) {
            null -> program.bindNull(at)
            is Boolean -> program.bindLong(at, if (v) 1L else 0L)
            is Int -> program.bindLong(at, v.toLong())
            is Long -> program.bindLong(at, v)
            is Double -> program.bindDouble(at, v.toDouble())
            is Float -> program.bindDouble(at, v.toDouble())
            is ByteArray -> program.bindBlob(at, v)
            else -> program.bindString(at, v.toString())
        }
    }
}
