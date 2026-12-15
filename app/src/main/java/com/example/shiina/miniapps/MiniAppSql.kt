package com.example.shiina.miniapps

import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteProgram
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.OperationCanceledException
import com.example.shiina.core.miniapp.SqlDb
import com.example.shiina.core.miniapp.SqlOpener
import com.example.shiina.core.miniapp.SqlRows
import com.example.shiina.core.miniapp.SqlTimeout
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * P211: `SqlDb` on the system SQLite (contract copied from Mika's app-side
 * `AndroidSqlDb`): one thread at a time, nested tx joins the outer one,
 * WAL for writable, OPEN_READONLY for read-only, no android_metadata table.
 */

/** App entry point the core `MiniAppStore` uses to open mini-app databases. */
object AndroidSqlOpener : SqlOpener {
    override fun open(file: File, readOnly: Boolean): SqlDb = AndroidSqlDb(file, readOnly)
}

class AndroidSqlDb(file: File, private val readOnly: Boolean) : SqlDb {
    private val lock = ReentrantLock()
    private var txDepth = 0
    private val db: SQLiteDatabase = SQLiteDatabase.openDatabase(
        file.absolutePath, null,
        SQLiteDatabase.NO_LOCALIZED_COLLATORS or if (readOnly) SQLiteDatabase.OPEN_READONLY
        else SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY or
            SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING,
    )

    override fun exec(sql: String, args: List<Any?>): Int = lock.withLock {
        when (DatabaseUtils.getSqlStatementType(sql)) {
            DatabaseUtils.STATEMENT_UPDATE -> db.compileStatement(sql).use { st ->
                bind(st, args)
                st.executeUpdateDelete()
            }
            DatabaseUtils.STATEMENT_SELECT, DatabaseUtils.STATEMENT_PRAGMA, DatabaseUtils.STATEMENT_OTHER -> {
                cursor(sql, args, null).use { it.count }
                0
            }
            else -> db.compileStatement(sql).use { st ->
                bind(st, args)
                st.execute()
                0
            }
        }
    }

    override fun query(sql: String, args: List<Any?>, maxRows: Int, timeoutMs: Long?): SqlRows = lock.withLock {
        val signal = timeoutMs?.let { CancellationSignal() }
        val fire = signal?.let { s -> Runnable { s.cancel() } }
        if (fire != null) TIMER.postDelayed(fire, timeoutMs!!)
        try {
            cursor(sql, args, signal).use { c ->
                val columns = c.columnNames.toList()
                val total = c.count
                val rows = ArrayList<List<Any?>>(minOf(total, maxRows))
                while (rows.size < maxRows && c.moveToNext()) rows += columns.indices.map { value(c, it) }
                SqlRows(columns, rows, total)
            }
        } catch (_: OperationCanceledException) {
            throw SqlTimeout()
        } finally {
            fire?.let(TIMER::removeCallbacks)
        }
    }

    override fun <T> tx(block: () -> T): T = lock.withLock {
        if (txDepth > 0) return block()
        db.beginTransactionNonExclusive()
        txDepth++
        try {
            val result = block()
            db.setTransactionSuccessful()
            result
        } finally {
            txDepth--
            db.endTransaction()
        }
    }

    override fun vacuumInto(target: File) = lock.withLock {
        check(txDepth == 0) { "vacuumInto inside a transaction" }
        if (VACUUM_INTO) {
            exec("VACUUM INTO ?", listOf(target.absolutePath))
            return@withLock
        }
        // Old Android SQLite (3.22) has no VACUUM INTO: checkpoint, then copy the file.
        val busy = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { c -> c.moveToFirst() && c.getInt(0) != 0 }
        check(!busy) { "the database is busy; try the snapshot again" }
        require(!target.exists() || target.length() == 0L) { "$target already exists" }
        File(db.path).copyTo(target, overwrite = true)
    }

    override fun checkpoint() {
        exec("PRAGMA wal_checkpoint(TRUNCATE)")
    }

    override fun close() = lock.withLock { db.close() }

    private fun cursor(sql: String, args: List<Any?>, signal: CancellationSignal?): Cursor =
        db.rawQueryWithFactory({ _, driver, table, query ->
            bind(query, args)
            SQLiteCursor(driver, table, query)
        }, sql, null, "", signal)

    private fun bind(p: SQLiteProgram, args: List<Any?>) {
        args.forEachIndexed { i, v ->
            val at = i + 1
            when (v) {
                null -> p.bindNull(at)
                is Boolean -> p.bindLong(at, if (v) 1 else 0)
                is Long -> p.bindLong(at, v)
                is Int, is Short, is Byte -> p.bindLong(at, (v as Number).toLong())
                is Double -> p.bindDouble(at, v)
                is Float -> p.bindDouble(at, v.toDouble())
                is ByteArray -> p.bindBlob(at, v)
                else -> p.bindString(at, v.toString())
            }
        }
    }

    private fun value(c: Cursor, i: Int): Any? = when (c.getType(i)) {
        Cursor.FIELD_TYPE_NULL -> null
        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
        Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
        else -> c.getString(i)
    }

    private companion object {
        val TIMER: Handler by lazy { Handler(HandlerThread("miniapp-sql-timeout").apply { start() }.looper) }

        val VACUUM_INTO: Boolean by lazy {
            val v = SQLiteDatabase.create(null).use { db ->
                db.rawQuery("SELECT sqlite_version()", null).use { c -> c.moveToFirst(); c.getString(0) }
            }
            val (major, minor) = v.split('.').map { it.toIntOrNull() ?: 0 } + listOf(0, 0)
            major > 3 || (major == 3 && minor >= 27)
        }
    }
}
