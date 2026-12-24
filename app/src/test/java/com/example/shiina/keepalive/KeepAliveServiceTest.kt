package com.example.shiina.keepalive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves of the keep-alive package (P239):
 * [KeepAliveService.KeepAliveState] as a plain fact holder and the stable
 * notification/channel constants.
 *
 * Everything behavioural here is Android-bound and harness-only:
 * `onStartCommand`/`startForeground` typing, `onTrimMemory` stopSelf,
 * `isRunning` (ActivityManager), `readState` (PowerManager/AlarmManager/
 * permission dump) and the settings Intents. Constructing the data class
 * is honest plain-data construction.
 *
 * JVM-safety: only constants and the nested data class are touched; no
 * android.jar stub method runs.
 */
class KeepAliveServiceTest {

    private fun state(
        ignoring: Boolean = false,
        canExact: Boolean? = null,
        running: Boolean = false,
        declared: Boolean = false,
        canPost: Boolean = true,
    ) = KeepAliveState(
        ignoringBatteryOptimizations = ignoring,
        canScheduleExactAlarms = canExact,
        serviceRunning = running,
        foregroundServiceDeclared = declared,
        canPostNotifications = canPost,
    )

    @Test
    fun constantsAreStable() {
        assertEquals("shiina_keepalive", KeepAliveService.CHANNEL_ID)
        assertEquals(23901, KeepAliveService.NOTIFICATION_ID)
    }

    @Test
    fun stateCarriesLiveFactsVerbatim() {
        val allGood = state(ignoring = true, canExact = true, running = true, declared = true, canPost = true)
        assertTrue(allGood.ignoringBatteryOptimizations)
        assertEquals(true, allGood.canScheduleExactAlarms)
        assertTrue(allGood.serviceRunning)
        assertTrue(allGood.foregroundServiceDeclared)
        assertTrue(allGood.canPostNotifications)
    }

    @Test
    fun exactAlarmFactIsNullableBelowApi31() {
        assertNull(state(canExact = null).canScheduleExactAlarms)
        assertEquals(false, state(canExact = false).canScheduleExactAlarms)
    }

    @Test
    fun blockedStateReadsAsBlockedOnEveryAxis() {
        val blocked = state(ignoring = false, canExact = false, running = false, declared = false, canPost = false)
        assertFalse(blocked.ignoringBatteryOptimizations)
        assertFalse(blocked.serviceRunning)
        assertFalse(blocked.foregroundServiceDeclared)
        assertFalse(blocked.canPostNotifications)
    }

    @Test
    fun uiHiddenDoesNotStopKeepAlive() {
        // UI_HIDDEN (20) is a normal Home press, not critical memory pressure.
        assertFalse(shouldStopForTrim(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertFalse(shouldStopForTrim(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertTrue(shouldStopForTrim(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertTrue(shouldStopForTrim(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE))
    }
}
