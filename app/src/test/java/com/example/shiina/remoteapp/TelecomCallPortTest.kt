package com.example.shiina.remoteapp

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * JVM tests for [TelecomCallPort]'s pure dial gate (P203; the gate itself
 * now delegates to the one pure evaluation in
 * [com.example.shiina.calls.dialNumberBlocker], #43 follow-up): phone
 * numbers pass, USSD/MMI codes, embedded text, stray `#` and emergency
 * numbers are refused before any Telecom call is placed. The live
 * Telecom calls themselves are Android-bound and harness-only.
 */
class TelecomCallPortTest {

    private fun blocker(number: String) = TelecomCallPort.dialBlocker(number)

    @Test
    fun plainNumbersPass() {
        assertNull(blocker("+1 555-0100"))
        assertNull(blocker("5550100"))
        assertNull(blocker("  +639171234567  "))
        assertNull(blocker("5550100#")) // single trailing pause marker
    }

    @Test
    fun blanksAndTextFail() {
        assertNotNull(blocker(""))
        assertNotNull(blocker("   "))
        assertNotNull(blocker("call-mom"))
        assertNotNull(blocker("12")) // too short
    }

    @Test
    fun ussdAndStrayHashFail() {
        assertNotNull(blocker("*#06#"))
        assertNotNull(blocker("555*123"))
        assertNotNull(blocker("555#12"))
    }

    @Test
    fun emergencyNumbersFail() {
        assertNotNull(blocker("911"))
        assertNotNull(blocker("112"))
        assertNotNull(blocker("999"))
    }
}
