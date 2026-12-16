package com.example.shiina.core.miniapp

import java.io.Closeable
import java.io.File

/**
 * A mini app's SQLite database. The core recognizes only this interface: in the app it is Android's SQLite implementation,
 * in JVM tests testFixtures' JdbcSqlDb. On open it is always WAL with foreign keys off.
 */
interface SqlDb : Closeable {
    /** Execute a statement that returns no rows (create table, write, PRAGMA setting), returning the number of rows changed; statements that change no rows return 0. */
    fun exec(sql: String, args: List<Any?> = emptyList()): Int

    /**
     * Fetch rows. Keeps at most [maxRows] rows; [SqlRows.total] is still the total row count without truncation.
     * If [timeoutMs] is given, interrupt at the deadline and throw [SqlTimeout].
     */
    fun query(sql: String, args: List<Any?> = emptyList(), maxRows: Int = Int.MAX_VALUE, timeoutMs: Long? = null): SqlRows

    /** Run [block] in a transaction; throw to roll back the whole transaction. Nestable: the inner level merges directly into the outer level's execution. */
    fun <T> tx(block: () -> T): T

    /** Copy the whole database into a standalone database file (for snapshot, export); [target] must not already exist non-empty, and must not be called inside [tx]. */
    fun vacuumInto(target: File)

    /** Write the contents in the WAL back into the main database file. */
    fun checkpoint()
}

/** Query result. Values are only Long, Double, String, ByteArray, null; [total] is the row count without truncation. */
data class SqlRows(val columns: List<String>, val rows: List<List<Any?>>, val total: Int)

/** Query interrupted after exceeding its time limit. */
class SqlTimeout : Exception()

/** Open a database by file; a [readOnly] connection cannot write (guaranteed by the connection itself). */
fun interface SqlOpener {
    fun open(file: File, readOnly: Boolean): SqlDb
}
