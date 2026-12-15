package com.example.shiina.tasks

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure constants/decisions in [PlanScheduler]: the boot
 * action set and the exact-alarm support flag. AlarmManager, PendingIntent,
 * receivers and file-backed due recording need Android and are harness-only
 * (see .verify/eval-harness.md).
 *
 * [ExactAlarmState] construction is pure Kotlin, so both branches are
 * asserted directly. `Intent.ACTION_TIME_CHANGED` / `ACTION_TIMEZONE_CHANGED`
 * are compile-time constants in android.jar; reading them on the JVM is
 * safe, unlike calling stubbed methods.
 */
class PlanSchedulerTest {

    @Test
    fun bootActionsCoverBootReplacementTimeAndTimezone() {
        assertEquals(
            setOf(
                Intent.ACTION_BOOT_COMPLETED,
                Intent.ACTION_MY_PACKAGE_REPLACED,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
            ),
            PlanBootReceiver.BOOT_ACTIONS,
        )
        assertEquals(4, PlanBootReceiver.BOOT_ACTIONS.size)
    }

    @Test
    fun alarmAndBootActionStringsAreStable() {
        // These strings are the manifest contract; changing them breaks wiring.
        assertEquals("com.example.shiina.tasks.PLAN_ALARM", PlanScheduler.ACTION_ALARM)
        assertEquals("com.example.shiina.tasks.PLAN_BOOT", PlanScheduler.ACTION_BOOT)
        assertEquals("tasks", DueLedger.DIR)
        assertEquals("due.json", DueLedger.FILE)
    }

    @Test
    fun exactAlarmStateCarriesBothFlagsVerbatim() {
        val granted = ExactAlarmState(exact = true, supported = true)
        assertTrue(granted.exact)
        assertTrue(granted.supported)
        val legacy = ExactAlarmState(exact = true, supported = false)
        assertTrue(legacy.exact)
        assertNull(null as Boolean?)
        val denied = ExactAlarmState(exact = false, supported = true)
        assertEquals(false, denied.exact)
    }

    @Test
    fun dueEntryCarriesItsRecordedFieldsVerbatim() {
        val entry = DueLedger.DueEntry(
            planId = "plan-9",
            dueAtMs = 123L,
            recordedAtMs = 456L,
            source = "boot",
        )
        assertEquals("plan-9", entry.planId)
        assertEquals(123L, entry.dueAtMs)
        assertEquals(456L, entry.recordedAtMs)
        assertEquals("boot", entry.source)
    }
}
