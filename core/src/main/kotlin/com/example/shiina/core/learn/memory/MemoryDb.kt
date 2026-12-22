package com.example.shiina.core.learn.memory

import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet

/**
 * The tiny driver seam the SQLite memory store sits on: JDBC on JVM
 * (tests, tooling), Android framework `SQLiteDatabase` in :app — same SQL
 * both sides, no ORM. All values are bound as parameters (never string-
 * interpolated); identifiers (table/column names) are code constants.
 *
 * Public because the :app module supplies the Android implementation; the
 * JDBC implementation below remains internal to :core.
 */
interface MemoryDb {
    /** Run [block] inside one transaction; rolls back on throw. Nested calls re-enter. */
    fun <T> transaction(block: () -> T): T

    /** Every row of [sql] with [bind] parameters; column values by name. */
    fun query(sql: String, bind: List<Any?> = emptyList(), map: (ResultSet) -> Unit): Int

    /** One row as a map, or null. */
    fun queryOne(sql: String, bind: List<Any?> = emptyList()): Map<String, Any?>?

    /** Every row as maps. */
    fun queryAll(sql: String, bind: List<Any?> = emptyList()): List<Map<String, Any?>>

    /** Last inserted rowid (insert only). */
    fun lastInsertId(): Long

    /** Insert/update/delete; returns affected rows. */
    fun update(sql: String, bind: List<Any?> = emptyList()): Int

    fun close()
}

/** JDBC implementation over a single connection (serialized by the store's lock). */
internal class JdbcMemoryDb(url: String = "jdbc:sqlite::memory:") : MemoryDb {
    private val conn: Connection = DriverManager.getConnection(url).apply {
        createStatement().use { st ->
            st.execute("PRAGMA journal_mode=WAL")
            st.execute("PRAGMA foreign_keys=ON")
            st.execute("PRAGMA synchronous=NORMAL")
        }
    }
    private var depth = 0

    override fun <T> transaction(block: () -> T): T {
        if (depth > 0) return block()
        conn.autoCommit = false
        depth = 1
        return try {
            val r = block()
            conn.commit()
            r
        } catch (t: Throwable) {
            runCatching { conn.rollback() }
            throw t
        } finally {
            depth = 0
            conn.autoCommit = true
        }
    }

    private fun bind(ps: java.sql.PreparedStatement, values: List<Any?>) {
        values.forEachIndexed { i, v ->
            when (v) {
                null -> ps.setObject(i + 1, null)
                is Int -> ps.setInt(i + 1, v)
                is Long -> ps.setLong(i + 1, v)
                is Double -> ps.setDouble(i + 1, v)
                is Boolean -> ps.setInt(i + 1, if (v) 1 else 0)
                is String -> ps.setString(i + 1, v)
                else -> ps.setString(i + 1, v.toString())
            }
        }
    }

    private fun ResultSet.toMap(): Map<String, Any?> {
        val md = metaData
        val out = LinkedHashMap<String, Any?>()
        for (i in 1..md.columnCount) {
            val name = md.getColumnLabel(i)
            val v = getObject(i)
            out[name] = when (v) {
                is Int -> v.toLong()
                else -> v
            }
        }
        return out
    }

    override fun query(sql: String, bind: List<Any?>, map: (ResultSet) -> Unit): Int {
        var n = 0
        conn.prepareStatement(sql).use { ps ->
            bind(ps, bind)
            ps.executeQuery().use { rs -> while (rs.next()) { map(rs); n++ } }
        }
        return n
    }

    override fun queryOne(sql: String, bind: List<Any?>): Map<String, Any?>? {
        var row: Map<String, Any?>? = null
        conn.prepareStatement(sql).use { ps ->
            bind(ps, bind)
            ps.executeQuery().use { rs -> if (rs.next()) row = rs.toMap() }
        }
        return row
    }

    override fun queryAll(sql: String, bind: List<Any?>): List<Map<String, Any?>> {
        val out = mutableListOf<Map<String, Any?>>()
        conn.prepareStatement(sql).use { ps ->
            bind(ps, bind)
            ps.executeQuery().use { rs -> while (rs.next()) out += rs.toMap() }
        }
        return out
    }

    override fun update(sql: String, bind: List<Any?>): Int =
        conn.prepareStatement(sql).use { ps -> bind(ps, bind); ps.executeUpdate() }

    override fun lastInsertId(): Long =
        queryOne("SELECT last_insert_rowid() AS id")?.get("id") as? Long ?: 0L

    override fun close() { runCatching { conn.close() } }
}

/** Convenience: a file-backed JDBC db (tests + tooling). */
internal fun jdbcMemoryDb(file: java.io.File): MemoryDb {
    file.parentFile?.mkdirs()
    return JdbcMemoryDb("jdbc:sqlite:${file.absolutePath}")
}
