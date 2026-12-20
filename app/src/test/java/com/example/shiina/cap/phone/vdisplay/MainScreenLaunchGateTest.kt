package com.example.shiina.cap.phone.vdisplay

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MainScreenLaunchGateTest {

    @Test
    fun isApprovedAcceptsOnlyExplicitOpenOption() {
        assertTrue(MainScreenLaunchGate.isApproved(MainScreenLaunchGate.OPEN_OPTION))
        assertTrue(MainScreenLaunchGate.isApproved("  open on main screen  "))
        assertFalse(MainScreenLaunchGate.isApproved(MainScreenLaunchGate.CANCEL_OPTION))
        assertFalse(MainScreenLaunchGate.isApproved(null))
        assertFalse(MainScreenLaunchGate.isApproved(""))
        assertFalse(MainScreenLaunchGate.isApproved("yes"))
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
    fun promptMentionsWhatAndMainScreen() {
        val prompt = MainScreenLaunchGate.promptFor("Opening com.example.app")
        assertTrue(prompt.contains("Opening com.example.app"))
        assertTrue(prompt.contains("main screen", ignoreCase = true))
        assertEquals(
            listOf(MainScreenLaunchGate.OPEN_OPTION, MainScreenLaunchGate.CANCEL_OPTION),
            MainScreenLaunchGate.OPTIONS,
        )
    }
}
