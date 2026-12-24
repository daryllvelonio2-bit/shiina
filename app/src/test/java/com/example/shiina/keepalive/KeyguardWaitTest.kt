package com.example.shiina.keepalive

import android.content.Intent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * M36 — [KeyguardWait.isUnlockWakeAction]: only the user-unlocked
 * broadcast wakes a gated run; screen/power events must not, because
 * they do not by themselves clear the keyguard (the waiter re-reads
 * the live lock state on every wake regardless).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class KeyguardWaitTest {

    @Test
    fun userPresentIsTheUnlockWake() {
        assertTrue(KeyguardWait.isUnlockWakeAction(Intent.ACTION_USER_PRESENT))
    }

    @Test
    fun screenAndPowerEventsDoNotWake() {
        assertFalse(KeyguardWait.isUnlockWakeAction(Intent.ACTION_SCREEN_ON))
        assertFalse(KeyguardWait.isUnlockWakeAction(Intent.ACTION_SCREEN_OFF))
        assertFalse(KeyguardWait.isUnlockWakeAction(Intent.ACTION_POWER_CONNECTED))
        assertFalse(KeyguardWait.isUnlockWakeAction(Intent.ACTION_POWER_DISCONNECTED))
        assertFalse(KeyguardWait.isUnlockWakeAction(null))
        assertFalse(KeyguardWait.isUnlockWakeAction(""))
    }
}
