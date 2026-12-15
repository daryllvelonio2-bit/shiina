package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves of the P103/P104 stores: pace-label
 * normalisation, pace-override JSON round-trip and defensive parsing,
 * the settings-label ↔ core-pace mapping, screen-off readiness wording,
 * and the app-access snapshot mapping. Android SharedPreferences and
 * Keyguard reads are not exercised here.
 */
class PhoneOpsPrefsTest {

    // ---- pace labels + overrides -------------------------------------------

    @Test
    fun normalizePaceLabelIsCaseInsensitive() {
        assertEquals("Standard", PhoneOpsPrefs.normalizePaceLabel(" standard "))
        assertEquals("Careful", PhoneOpsPrefs.normalizePaceLabel("CAREFUL"))
        assertEquals("Slow", PhoneOpsPrefs.normalizePaceLabel("slow"))
        assertNull(PhoneOpsPrefs.normalizePaceLabel("fast"))
        assertNull(PhoneOpsPrefs.normalizePaceLabel(""))
        assertNull(PhoneOpsPrefs.normalizePaceLabel("   "))
    }

    @Test
    fun paceOverridesRoundTripSortedByPackage() {
        val stored = PhoneOpsPrefs.paceOverridesJson(
            listOf(
                AppPaceOverride("com.zeta", "Slow"),
                AppPaceOverride("com.alpha", "Standard"),
            ),
        )
        val parsed = PhoneOpsPrefs.parsePaceOverrides(stored)
        assertEquals(
            listOf(AppPaceOverride("com.alpha", "Standard"), AppPaceOverride("com.zeta", "Slow")),
            parsed,
        )
    }

    @Test
    fun parsePaceOverridesIsDefensive() {
        assertEquals(emptyList<AppPaceOverride>(), PhoneOpsPrefs.parsePaceOverrides(null))
        assertEquals(emptyList<AppPaceOverride>(), PhoneOpsPrefs.parsePaceOverrides(""))
        assertEquals(emptyList<AppPaceOverride>(), PhoneOpsPrefs.parsePaceOverrides("not json"))
        assertEquals(emptyList<AppPaceOverride>(), PhoneOpsPrefs.parsePaceOverrides("[]"))
        // Unknown paces and blank packages drop out; first duplicate wins.
        val raw = """[{"pkg":"com.a","pace":"Careful"},{"pkg":"com.b","pace":"Zoom"},{"pkg":"","pace":"Slow"},{"pkg":"com.a","pace":"Slow"}]"""
        assertEquals(
            listOf(AppPaceOverride("com.a", "Careful")),
            PhoneOpsPrefs.parsePaceOverrides(raw),
        )
    }

    // ---- core pace mapping ---------------------------------------------------

    @Test
    fun toCorePaceMapsLabelsOntoCorePaces() {
        assertEquals(
            com.example.shiina.core.cap.phone.OperatingPace.STANDARD,
            AppPaceStore.toCorePace("Standard"),
        )
        assertEquals(
            com.example.shiina.core.cap.phone.OperatingPace.HUMAN,
            AppPaceStore.toCorePace("Careful"),
        )
        assertEquals(
            com.example.shiina.core.cap.phone.OperatingPace.HUMAN,
            AppPaceStore.toCorePace("Slow"),
        )
        assertEquals(
            com.example.shiina.core.cap.phone.OperatingPace.FAST,
            AppPaceStore.toCorePace(null),
        )
        assertEquals(
            com.example.shiina.core.cap.phone.OperatingPace.FAST,
            AppPaceStore.toCorePace("nonsense"),
        )
    }

    @Test
    fun toLabelMapsCorePacesBack() {
        assertEquals("Fast", AppPaceStore.toLabel(com.example.shiina.core.cap.phone.OperatingPace.FAST))
        assertEquals("Standard", AppPaceStore.toLabel(com.example.shiina.core.cap.phone.OperatingPace.STANDARD))
        assertEquals("Careful", AppPaceStore.toLabel(com.example.shiina.core.cap.phone.OperatingPace.HUMAN))
    }

    // ---- screen-off readiness wording ----------------------------------------

    @Test
    fun unlockLabelCoversAllStates() {
        assertEquals("No lock set", ScreenOffChecker.unlockLabel(false, false, false))
        assertEquals("No lock set", ScreenOffChecker.unlockLabel(false, true, true))
        assertEquals("Ready", ScreenOffChecker.unlockLabel(true, true, true))
        assertEquals("Not set", ScreenOffChecker.unlockLabel(true, true, false))
        assertEquals("Not set", ScreenOffChecker.unlockLabel(true, false, false))
        assertEquals("Wake is off", ScreenOffChecker.unlockLabel(true, false, true))
    }

    @Test
    fun summaryLineNamesTheBlocker() {
        fun state(
            interactive: Boolean = false,
            secure: Boolean = true,
            wake: Boolean = false,
            configured: Boolean = false,
        ) = ScreenOffReadiness(
            interactive = interactive,
            keyguardShowing = false,
            deviceLocked = secure,
            secure = secure,
            wakeForTask = wake,
            recovery = RecoveryMode.PAUSE_ASK,
            unlockConfigured = configured,
        )
        assertTrue(ScreenOffChecker.summaryLine(state(interactive = true, wake = true, configured = true)).contains("Screen on"))
        assertTrue(ScreenOffChecker.summaryLine(state(wake = true, configured = true)).contains("ready"))
        assertTrue(ScreenOffChecker.summaryLine(state(secure = false)).contains("No lock screen"))
        assertTrue(ScreenOffChecker.summaryLine(state(configured = true)).contains("Wake-for-task is off"))
        assertTrue(ScreenOffChecker.summaryLine(state()).contains("Set an unlock credential"))
    }

    @Test
    fun recoveryRowLabelsAreStable() {
        assertEquals("Pause and ask", recoveryRowLabel(RecoveryMode.PAUSE_ASK))
        assertEquals("Skip blocked step", recoveryRowLabel(RecoveryMode.SKIP_BLOCKED))
        assertEquals("Stop the run", recoveryRowLabel(RecoveryMode.ABORT_RUN))
    }

    // ---- app-access snapshot ---------------------------------------------------

    @Test
    fun fromStoredTrimsAndDropsBlanks() {
        val state = AppAccessStore.fromStored(setOf(" com.a ", "", "com.b"), setOf("com.b", " "))
        assertEquals(setOf("com.a", "com.b"), state.blocked)
        assertEquals(setOf("com.b"), state.shareAllowed)
        // Core denial rules ride along unchanged.
        assertEquals("app_blocked", state.denial("com.a")?.code)
        assertNull(state.denial("com.other"))
        assertTrue(state.canShare("com.b"))
        assertEquals(false, state.canShare("com.a"))
    }
}
