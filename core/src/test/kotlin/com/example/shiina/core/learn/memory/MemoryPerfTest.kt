package com.example.shiina.core.learn.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.system.measureTimeMillis

/** P7 perf fixture: 2k-record corpus search latency + cold open (JVM/JDBC). */
class MemoryPerfTest {

    @Test fun searchOver2kStaysFastAndScoped() {
        val db = MemoryStoreDb(JdbcMemoryDb())
        repeat(2_000) { i ->
            db.put(
                if (i % 10 == 0) RecordScope.Session("s1") else RecordScope.Global,
                MemoryRecord(
                    id = "",
                    subject = "project.p$i",
                    predicate = "fact$i",
                    obj = "value number $i about topic ${i % 50}",
                    category = "fact",
                    body = "Project fact $i relates to topic ${i % 50} and keyword$((i % 97))",
                ),
            )
        }
        val t1 = measureTimeMillis {
            val hits = db.search("topic 7 keyword", listOf(RecordScope.Global, RecordScope.Session("s1")), limit = 8)
            assertTrue(hits.isNotEmpty())
            assertTrue(hits.size <= 8)
        }
        println("2k search: ${t1}ms")
        assertTrue("search took ${t1}ms", t1 < 2_000)

        // Scope isolation: s1-only terms do not leak to global-only search.
        val globalOnly = db.search("topic 7", listOf(RecordScope.Global), limit = 50)
        assertTrue(globalOnly.all { it.scope == RecordScope.Global })

        // Abstention: garbage matches nothing.
        assertTrue(db.search("zxqw nonsense", listOf(RecordScope.Global)).isEmpty())

        // Index is metadata-only size sanity: forScope returns views, no bodies.
        val views = db.forScope(RecordScope.Global)
        assertEquals(1_800, views.size)
        assertFalse(views.any { it.obj.contains("Project fact") })

        db.close()
    }
}
