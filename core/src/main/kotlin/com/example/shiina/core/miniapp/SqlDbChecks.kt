package com.example.shiina.core.miniapp

import java.io.File

/**
 * [SqlDb]'s contract checks, without depending on JUnit: value-type normalization, transaction rollback, WAL and foreign keys, read-only, truncation counting, timeouts, VACUUM INTO, VACUUM outside a transaction.
 * The tests' `SqlDbContract` (core testFixtures, shared by JVM and the real-device androidTest) calls [check] item by item;
 * the App developer menu's "miniapp database self-check" calls [run]. Add checks only here; both sides get them.
 */
object SqlDbChecks {
    /** A check failed; extends [AssertionError] so JUnit reports it as a failure rather than an error. */
    class Failed(message: String) : AssertionError(message)

    private class Ctx(val dir: File, private val opener: SqlOpener) {
        fun db(name: String = "app.db", readOnly: Boolean = false) = opener.open(dir.resolve(name), readOnly)
    }

    private val CASES: Map<String, Ctx.() -> Unit> = linkedMapOf(
        "roundTripsTypes" to {
            db().use { db ->
                db.exec("CREATE TABLE t (i INTEGER, r REAL, s TEXT, n TEXT, b BLOB)")
                eq(1, db.exec("INSERT INTO t VALUES (?, ?, ?, ?, ?)", listOf(42L, 1.5, "Hello", null, byteArrayOf(1, 2))))
                // Small integers read back from JDBC as Integer; normalize them to Long here
                db.exec("INSERT INTO t (i) VALUES (7)")
                val r = db.query("SELECT i, r, s, n, b FROM t ORDER BY rowid")
                eq(listOf("i", "r", "s", "n", "b"), r.columns)
                eq(listOf(42L, 1.5, "Hello", null), r.rows[0].take(4))
                ensure((r.rows[0][4] as? ByteArray)?.contentEquals(byteArrayOf(1, 2)) == true) { "blob was ${r.rows[0][4]}" }
                eq(7L, r.rows[1][0])
                eq(2, r.total)
            }
        },
        "txRollsBackOnThrow" to {
            db().use { db ->
                db.exec("CREATE TABLE t (x INTEGER)")
                val e = thrown {
                    db.tx {
                        db.exec("INSERT INTO t VALUES (1)")
                        // The inner transaction merges straight into the outer one and rolls back together when the outer throws
                        db.tx { db.exec("INSERT INTO t VALUES (2)") }
                        error("boom")
                    }
                }
                ensure(e is IllegalStateException) { "expected IllegalStateException but was $e" }
                eq(listOf(listOf<Any?>(0L)), db.query("SELECT count(*) FROM t").rows)
                eq(3, db.tx { db.exec("INSERT INTO t VALUES (3)"); 3 })
                eq(listOf(listOf<Any?>(1L)), db.query("SELECT count(*) FROM t").rows)
            }
        },
        "opensInWalWithForeignKeysOff" to {
            db().use { db ->
                eq("wal", db.query("PRAGMA journal_mode").rows.single().single())
                eq(0L, db.query("PRAGMA foreign_keys").rows.single().single())
            }
        },
        "readOnlyRejectsWrites" to {
            db().use { it.exec("CREATE TABLE t (x INTEGER)"); it.exec("INSERT INTO t VALUES (1)") }
            db(readOnly = true).use { db ->
                eq(listOf(listOf<Any?>(1L)), db.query("SELECT x FROM t").rows)
                ensure(thrown { db.exec("INSERT INTO t VALUES (2)") } is Exception) { "the read-only connection accepted a write" }
            }
            db().use { eq(1, it.query("SELECT x FROM t").total) }
        },
        "maxRowsKeepsTotal" to {
            db().use { db ->
                db.exec("CREATE TABLE t (x INTEGER)")
                db.tx { repeat(120) { db.exec("INSERT INTO t VALUES (?)", listOf(it)) } }
                val r = db.query("SELECT x FROM t ORDER BY x", maxRows = 50)
                eq(50, r.rows.size)
                eq(120, r.total)
                eq(49L, r.rows.last().single())
            }
        },
        "timeoutThrowsSqlTimeout" to {
            db().use { db ->
                val sql = "WITH RECURSIVE c(x) AS (SELECT 1 UNION ALL SELECT x + 1 FROM c WHERE x < 1000000000) SELECT count(*) FROM c"
                val start = System.nanoTime()
                val e = thrown { db.query(sql, timeoutMs = 200) }
                ensure(e is SqlTimeout) { "expected SqlTimeout but was $e" }
                val ms = (System.nanoTime() - start) / 1_000_000
                ensure(ms < 1500) { "took $ms ms" }
                // An interrupted connection still works normally
                eq(listOf(listOf<Any?>(1L)), db.query("SELECT 1").rows)
            }
        },
        "vacuumIntoCopies" to {
            db().use { db ->
                db.exec("CREATE TABLE t (x TEXT)")
                db.exec("INSERT INTO t VALUES ('a')")
                db.checkpoint()
                db.vacuumInto(dir.resolve("snap.db"))
            }
            db("snap.db", readOnly = true).use { eq(listOf(listOf<Any?>("a")), it.query("SELECT x FROM t").rows) }
        },
        // At export, VACUUM runs one final time on the copied database (outside a transaction); a PRAGMA returning rows can also run via exec
        "vacuumAndPragmaRunThroughExec" to {
            db().use { db ->
                db.exec("CREATE TABLE t (x TEXT)")
                db.exec("INSERT INTO t VALUES ('a')")
                db.exec("DELETE FROM t")
                db.exec("INSERT INTO t VALUES ('b')")
                // Return values are not compared: sqlite-jdbc reports VACUUM's count as the previous write's changed-row count
                db.exec("VACUUM")
                db.exec("PRAGMA wal_checkpoint(TRUNCATE)")
                eq(listOf(listOf<Any?>("b")), db.query("SELECT x FROM t").rows)
            }
        },
    )

    /** All check names, in order. */
    val names: List<String> get() = CASES.keys.toList()

    /** Runs one check in an empty directory [dir]; a failed check throws [Failed], exceptions from the database itself propagate as-is. */
    fun check(name: String, opener: SqlOpener, dir: File) {
        val case = CASES[name] ?: throw IllegalArgumentException("no check named $name")
        Ctx(dir, opener).case()
    }

    /** Each check uses a fresh directory under [dir], deleted afterwards; returns "name: reason", an empty list meaning all passed. */
    fun run(opener: SqlOpener, dir: File): List<String> {
        dir.deleteRecursively()
        return try {
            names.mapNotNull { name ->
                val d = dir.resolve(name).apply { mkdirs() }
                try {
                    check(name, opener, d)
                    null
                } catch (e: Throwable) {
                    "$name: ${if (e is Failed) e.message else e.toString()}"
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun ensure(ok: Boolean, what: () -> String) {
        if (!ok) throw Failed(what())
    }

    private fun eq(expected: Any?, actual: Any?) = ensure(expected == actual) { "expected $expected but was $actual" }

    private inline fun thrown(block: () -> Unit): Throwable? = try {
        block()
        null
    } catch (e: Throwable) {
        e
    }
}
