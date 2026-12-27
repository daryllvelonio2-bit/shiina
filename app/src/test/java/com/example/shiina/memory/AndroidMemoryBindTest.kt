package com.example.shiina.memory

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * IMP-151 ground truth for the typed binder: [bindParams] must dispatch
 * null to bindNull (SQL NULL) — never the empty string the old rawQuery
 * string-args path produced — and each other type to its typed bind.
 * Robolectric's real framework SQLite executes the statements, so a
 * wrong bind (e.g. "" for null) fails the IS NULL / round-trip checks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AndroidMemoryBindTest {

    private fun freshDb(): SQLiteDatabase {
        val db = SQLiteDatabase.openOrCreateDatabase(":memory:", null)
        db.execSQL("CREATE TABLE t (n, i INTEGER, f REAL, b BLOB, s TEXT)")
        return db
    }

    @Test
    fun nullBindsAsSqlNullNotEmptyString() {
        val db = freshDb()
        try {
            db.compileStatement("INSERT INTO t VALUES (?, ?, ?, ?, ?)").use { stmt ->
                bindParams(stmt, listOf(null, 7, 2.5, byteArrayOf(1, 2), "hi"))
                stmt.executeUpdateDelete()
            }
            db.rawQuery("SELECT n IS NULL AS isn, i, f, b, s FROM t", null).use { rs ->
                assertTrue(rs.moveToFirst())
                assertEquals(1, rs.getInt(0))
                assertEquals(7L, rs.getLong(1))
                assertEquals(2.5, rs.getDouble(2), 0.0)
                assertArrayEquals(byteArrayOf(1, 2), rs.getBlob(3))
                assertEquals("hi", rs.getString(4))
            }
            // The query path uses the same binder through rawQueryWithFactory
            // (mirrors AndroidMemoryDb.queryAll: bind the SQLiteQuery program).
            db.rawQueryWithFactory({ _, driver, table, query ->
                bindParams(query, listOf(null))
                android.database.sqlite.SQLiteCursor(driver, table, query)
            }, "SELECT COUNT(*) AS c FROM t WHERE n IS ? ", null, "", null).use { rs ->
                assertTrue(rs.moveToFirst())
                assertEquals(1L, rs.getLong(0))
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun boolAndIntAndFloatBindAsNumbers() {
        val db = freshDb()
        try {
            val stmt: SQLiteStatement = db.compileStatement("INSERT INTO t VALUES (?, ?, ?, ?, ?)")
            try {
                bindParams(stmt, listOf(true, 3, 1.5f, byteArrayOf(9), 42))
                stmt.executeUpdateDelete()
            } finally {
                stmt.close()
            }
            db.rawQuery("SELECT n, i, f, b, s FROM t", null).use { rs ->
                assertTrue(rs.moveToFirst())
                assertEquals(1L, rs.getLong(0)) // Boolean true -> 1
                assertEquals(3L, rs.getLong(1))
                assertEquals(1.5, rs.getDouble(2), 0.0)
                assertArrayEquals(byteArrayOf(9), rs.getBlob(3))
                assertEquals("42", rs.getString(4)) // fallback: toString
            }
        } finally {
            db.close()
        }
    }
}
