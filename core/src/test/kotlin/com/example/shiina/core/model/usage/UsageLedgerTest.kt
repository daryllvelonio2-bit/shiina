package com.example.shiina.core.model.usage

import com.example.shiina.core.model.Usage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone

class UsageLedgerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val hour = UsageLedger.HOUR_MS
    private var clock = 1_000 * hour + 123
    private val file get() = File(tmp.root, "usage/usage.json")
    // Writing does not depend on the background timer: tests call flush directly
    private fun ledger() = UsageLedger(file, now = { clock }, flushDelayMs = 60_000)

    private val main = UsageSource("p1", "Provider A", "m1", UsagePurpose.Main)
    private val light = UsageSource("p1", "Provider A", "m1", UsagePurpose.Light)
    private val other = UsageSource("p2", "Provider B", "m9", UsagePurpose.Vision)
    private val proactive = main.copy(purpose = UsagePurpose.Proactive)

    private fun UsageLedger.row(h: Long, s: UsageSource): UsageCounts? =
        snapshot().rows.firstOrNull { it.hour == h && it.key == UsageKey(s.providerId, s.model, s.purpose) }?.counts

    @Test fun sameHourAndKeyAddsUp() {
        val l = ledger()
        l.record(main, Usage(100, 10, 40))
        l.record(main, Usage(50, 5))
        l.record(main, null)
        assertEquals(UsageCounts(150, 15, 40, calls = 3, callsWithoutUsage = 1), l.row(1000, main))
    }

    @Test fun compatibilityRetriesCountAttemptsWithoutDuplicatingFinalUsage() {
        val l = ledger()
        l.record(main, Usage(100, 10, 40), httpAttempts = 2)
        l.record(main, null, httpAttempts = 0)
        assertEquals(UsageCounts(100, 10, 40, calls = 2, callsWithoutUsage = 1), l.row(1000, main))
    }

    @Test fun localFailureWithoutHttpDoesNotCreateAnEmptyUsageRow() {
        val l = ledger()
        l.record(main, null, httpAttempts = 0)
        assertTrue(l.snapshot().rows.isEmpty())
    }

    @Test fun differentPurposeHourOrProviderAreSeparateCells() {
        val l = ledger()
        l.record(main, Usage(1, 1))
        l.record(light, Usage(2, 2))
        l.record(other, Usage(3, 3))
        clock += hour
        l.record(main, Usage(4, 4))
        assertEquals(4, l.snapshot().rows.size)
        assertEquals(UsageCounts(2, 2, 0, 1, 0), l.row(1000, light))
        assertEquals(UsageCounts(4, 4, 0, 1, 0), l.row(1001, main))
        assertEquals(mapOf("p1" to "Provider A", "p2" to "Provider B"), l.snapshot().providerNames)
    }

    @Test fun proactiveUsageIsSummedAcrossProvidersOnTheLocalDay() {
        val zone = ZoneId.of("Asia/Shanghai")
        // local 2026-11-10 23:30
        clock = Instant.parse("2026-11-10T15:30:00Z").toEpochMilli()
        val l = UsageLedger(file, now = { clock }, zone = { zone }, flushDelayMs = 60_000)
        l.record(main, Usage(100, 20))
        l.record(main.copy(purpose = UsagePurpose.Proactive), Usage(40, 2))
        l.record(other.copy(purpose = UsagePurpose.Proactive), Usage(7, 1))
        assertEquals("all providers together", 50L, l.proactiveTokensToday())
        assertEquals("still counted in the chart", 170L, l.snapshot().rows.sumOf { it.counts.input + it.counts.output })

        // counts restart after local midnight
        clock = Instant.parse("2026-11-10T16:00:00Z").toEpochMilli()
        assertEquals(0L, l.proactiveTokensToday())
        l.record(main.copy(purpose = UsagePurpose.Proactive), Usage(5, 5))
        assertEquals(10L, l.proactiveTokensToday())

        l.flush()
        val reopened = UsageLedger(file, now = { clock }, zone = { zone })
        assertEquals("purpose is written to the file and reads back as proactive", 10L, reopened.proactiveTokensToday())
    }

    @Test fun proactivePurposeKeyRoundTripsAndUnknownKeysStayOther() {
        assertEquals(UsagePurpose.Proactive, UsagePurpose.of(UsagePurpose.Proactive.key))
        assertEquals("proactive", UsagePurpose.Proactive.key)
        assertEquals(UsagePurpose.Other, UsagePurpose.of("from-a-later-version"))
    }

    @Test fun versionMovesOnEveryRecord() {
        val l = ledger()
        val v = l.version.value
        l.record(main, null)
        l.record(main, null)
        assertEquals(v + 2, l.version.value)
    }

    @Test fun localMidnightSplitsAnHourForTheBudgetButNotForTheChart() {
        val zone = ZoneId.of("Asia/Kolkata")
        clock = Instant.parse("2026-11-10T18:25:00Z").toEpochMilli()
        val l = UsageLedger(file, now = { clock }, zone = { zone }, flushDelayMs = 60_000)
        l.record(proactive, Usage(100, 10))
        clock = Instant.parse("2026-11-10T18:40:00Z").toEpochMilli()
        assertEquals(0L, l.proactiveTokensToday())
        l.record(proactive, Usage(10_000, 10))
        assertEquals(10_010L, l.proactiveTokensToday())
        assertEquals(10_120L, l.snapshot().rows.single().counts.let { it.input + it.output })
        l.flush()
        val reopened = UsageLedger(file, now = { clock }, zone = { zone })
        assertEquals(10_010L, reopened.proactiveTokensToday())
        assertEquals(l.snapshot().rows, reopened.snapshot().rows)
    }

    @Test fun todayFollowsTheTimeZoneChangedWhileRunning() {
        // The phone changed time zone without the process exiting (the system updates the process default):
        // "today" and the cells are computed with the new zone, not the one the ledger was built with.
        val before = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"))
            clock = Instant.parse("2026-11-10T15:30:00Z").toEpochMilli()
            val l = ledger()
            l.record(proactive, Usage(100, 10))
            clock = Instant.parse("2026-11-10T17:00:00Z").toEpochMilli()
            assertEquals("Shanghai is past midnight", 0L, l.proactiveTokensToday())
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"))
            assertEquals("Kolkata is still on Nov 10: the 15:30Z entry counts as today", 110L, l.proactiveTokensToday())
            clock = Instant.parse("2026-11-10T18:25:00Z").toEpochMilli()
            l.record(proactive, Usage(1_000, 0))
            clock = Instant.parse("2026-11-10T18:40:00Z").toEpochMilli()
            l.record(proactive, Usage(5, 5))
            assertEquals("this hour is split at Kolkata's midnight, 18:30Z", 10L, l.proactiveTokensToday())
        } finally {
            TimeZone.setDefault(before)
        }
    }

    @Test fun persistsAcrossInstances() {
        val l = ledger()
        l.record(main, Usage(100, 10, 40))
        l.record(other, null)
        clock += hour
        l.record(light, Usage(7, 3))
        l.flush()
        val back = ledger()
        assertEquals(l.snapshot().rows.toSet(), back.snapshot().rows.toSet())
        assertEquals(l.snapshot().providerNames, back.snapshot().providerNames)
        assertTrue("no temporary file is left behind", !File(file.parentFile, file.name + ".tmp").exists())
    }

    @Test fun flushWritesInBackgroundAfterTheDelay() {
        val l = UsageLedger(file, now = { clock }, flushDelayMs = 10)
        l.record(main, Usage(1, 2))
        val deadline = System.currentTimeMillis() + 5_000
        while (!file.isFile && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(UsageCounts(1, 2, 0, 1, 0), UsageLedger(file, now = { clock }).row(1000, main))
    }

    @Test fun prunesOlderThanKeepDays() {
        val l = UsageLedger(file, now = { clock }, flushDelayMs = 60_000, keepDays = 2)
        l.record(main, Usage(1, 1))
        clock += 49 * hour
        l.record(main, Usage(2, 2))
        l.flush()
        assertEquals("rows older than two days are dropped on write", listOf(1049L), l.snapshot().rows.map { it.hour })
        clock += 49 * hour
        val back = UsageLedger(file, now = { clock }, keepDays = 2)
        assertTrue("dropped on read too", back.snapshot().rows.isEmpty())
    }

    @Test fun corruptFileStartsEmpty() {
        file.parentFile.mkdirs()
        file.writeText("{not json")
        val l = ledger()
        assertTrue(l.snapshot().rows.isEmpty())
        l.record(main, Usage(1, 1))
        l.flush()
        assertEquals(1, ledger().snapshot().rows.size)
    }

    @Test fun concurrentRecordsAreAllCounted() {
        val l = ledger()
        val threads = 8
        val each = 2_000
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        repeat(threads) { t ->
            pool.execute {
                start.await()
                repeat(each) { i ->
                    l.record(if (t % 2 == 0) main else light, if (i % 4 == 0) null else Usage(10, 1, 2))
                    if (i % 500 == 0) l.flush()
                }
                done.countDown()
            }
        }
        start.countDown()
        assertTrue(done.await(30, TimeUnit.SECONDS))
        pool.shutdown()
        val rows = l.snapshot().rows
        assertEquals(threads * each.toLong(), rows.sumOf { it.counts.calls })
        assertEquals(threads * each / 4L, rows.sumOf { it.counts.callsWithoutUsage })
        assertEquals(threads * each * 3 / 4 * 10L, rows.sumOf { it.counts.input })
        l.flush()
        assertEquals(rows.toSet(), ledger().snapshot().rows.toSet())
    }
}
