package com.example.shiina.keepalive

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure constants/data of [DeviceStateWatcher] (P30):
 * the watched-action set is a manifest-facing contract (screen, unlock,
 * time/timezone, power). Live reads (PowerManager/KeyguardManager/sticky
 * battery), receiver registration, AlarmManager arming and PlanStore file
 * IO are Android-bound and harness-only.
 */
class TriggerRuntimeTest {

    @Test
    fun watchedActionsCoverScreenUnlockTimeAndPower() {
        assertEquals(
            setOf(
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_SCREEN_OFF,
                Intent.ACTION_USER_PRESENT,
                Intent.ACTION_TIMEZONE_CHANGED,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_POWER_CONNECTED,
                Intent.ACTION_POWER_DISCONNECTED,
            ),
            DeviceStateWatcher.ACTIONS,
        )
        assertEquals(7, DeviceStateWatcher.ACTIONS.size)
    }

    @Test
    fun stateCarriesLiveFactsVerbatim() {
        val state = DeviceStateWatcher.State(
            interactive = false,
            keyguardLocked = true,
            deviceLocked = true,
            charging = true,
            timeZoneId = "Asia/Manila",
        )
        assertFalse(state.interactive)
        assertTrue(state.keyguardLocked)
        assertTrue(state.deviceLocked)
        assertTrue(state.charging)
        assertEquals("Asia/Manila", state.timeZoneId)
    }

    @Test
    fun noHandlerRegisteredByDefaultInTestProcess() {
        // fire() with no handler must claim nothing; the null default is the
        // mechanism (host registration is explicit). Other tests in this
        // process never register one.
        assertEquals(null, TriggerRuntime.dispatchHandler)
        assertEquals(null, TriggerRuntime.idleProvider)
    }
}
