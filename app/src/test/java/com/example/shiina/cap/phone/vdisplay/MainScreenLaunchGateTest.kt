package com.example.shiina.cap.phone.vdisplay

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainScreenLaunchGateTest {

    @Test
    fun decideMapsAllThreeChoicesAndDefaultsToCancel() {
        assertEquals(
            MainScreenLaunchGate.Decision.OPEN_MAIN,
            MainScreenLaunchGate.decide(MainScreenLaunchGate.OPEN_OPTION),
        )
        assertEquals(
            MainScreenLaunchGate.Decision.OPEN_MAIN,
            MainScreenLaunchGate.decide("  open on main screen  "),
        )
        assertEquals(
            MainScreenLaunchGate.Decision.SETUP,
            MainScreenLaunchGate.decide(MainScreenLaunchGate.SETUP_OPTION),
        )
        assertEquals(
            MainScreenLaunchGate.Decision.CANCEL,
            MainScreenLaunchGate.decide(MainScreenLaunchGate.CANCEL_OPTION),
        )
        assertEquals(MainScreenLaunchGate.Decision.CANCEL, MainScreenLaunchGate.decide(null))
        assertEquals(MainScreenLaunchGate.Decision.CANCEL, MainScreenLaunchGate.decide(""))
        assertEquals(MainScreenLaunchGate.Decision.CANCEL, MainScreenLaunchGate.decide("yes"))
    }

    @Test
    fun isApprovedAcceptsOnlyExplicitOpenOption() {
        assertTrue(MainScreenLaunchGate.isApproved(MainScreenLaunchGate.OPEN_OPTION))
        assertFalse(MainScreenLaunchGate.isApproved(MainScreenLaunchGate.SETUP_OPTION))
        assertFalse(MainScreenLaunchGate.isApproved(MainScreenLaunchGate.CANCEL_OPTION))
        assertFalse(MainScreenLaunchGate.isApproved(null))
    }

    @Test
    fun confirmRefusesWhenNoPromptIsWired() = runTest {
        assertFalse(MainScreenLaunchGate.confirm("Opening com.example.app", null))
    }

    @Test
    fun confirmRefusesWhenPromptDeclinesOrThrows() = runTest {
        assertFalse(MainScreenLaunchGate.confirm("Opening com.example.app") { false })
        assertFalse(MainScreenLaunchGate.confirm("Opening com.example.app") { error("cancelled") })
    }

    @Test
    fun confirmAsksEveryTimeWithoutRememberingApproval() = runTest {
        var calls = 0
        val answers = ArrayDeque(listOf(true, false))
        val ask: suspend (String) -> Boolean = {
            calls++
            answers.removeFirst()
        }

        assertTrue(MainScreenLaunchGate.confirm("Opening com.example.app", ask))
        assertFalse(MainScreenLaunchGate.confirm("Opening com.example.app", ask))
        assertEquals(2, calls)
    }

    @Test
    fun promptExplainsReasonAndListsSetupFirst() {
        val noHelper = MainScreenLaunchGate.promptFor("Opening com.example.app", VirtualDisplayHost.NO_HELPER)
        assertTrue(noHelper.contains("Shizuku", ignoreCase = true))
        assertTrue(noHelper.contains("Opening com.example.app"))

        val createFailed = MainScreenLaunchGate.promptFor("Opening com.example.app", VirtualDisplayHost.CREATE_FAILED)
        assertTrue(createFailed.contains("couldn't create", ignoreCase = true))
        assertTrue(createFailed.contains("Opening com.example.app"))

        assertEquals(
            listOf(
                MainScreenLaunchGate.SETUP_OPTION,
                MainScreenLaunchGate.OPEN_OPTION,
                MainScreenLaunchGate.CANCEL_OPTION,
            ),
            MainScreenLaunchGate.OPTIONS,
        )
    }
}
