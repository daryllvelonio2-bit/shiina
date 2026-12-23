package com.example.shiina.cap.phone.setup

import com.example.shiina.core.device.shell.BuiltinShellFailure
import com.example.shiina.core.device.shell.BuiltinShellStatus
import com.example.shiina.core.device.shell.ShizukuPlatformState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectWatchdogTest {

    @Test
    fun runningAndConnectingHideBanner() {
        assertFalse(ReconnectWatchdog.banner(BuiltinShellStatus.Running, null).show)
        assertFalse(ReconnectWatchdog.banner(BuiltinShellStatus.Connecting, null).show)
        assertFalse(ReconnectWatchdog.banner(BuiltinShellStatus.NotPaired, null).show)
    }

    @Test
    fun shizukuDroppedShowsRetryableBanner() {
        val b = ReconnectWatchdog.banner(
            BuiltinShellStatus.Failed(BuiltinShellFailure.ShizukuNotRunning),
            ShizukuPlatformState(installed = true, running = false, permissionGranted = false),
        )
        assertTrue(b.show)
        assertTrue(b.canRetry)
        assertTrue(b.text.contains("binder"))
    }

    @Test
    fun wifiReturnAutoRetriesOnlyForTransientFailures() {
        assertTrue(ReconnectWatchdog.shouldAutoRetryOnWifi(BuiltinShellStatus.WirelessDebuggingOff))
        assertTrue(ReconnectWatchdog.shouldAutoRetryOnWifi(BuiltinShellStatus.Failed(BuiltinShellFailure.NoWifi)))
        assertFalse(ReconnectWatchdog.shouldAutoRetryOnWifi(BuiltinShellStatus.Failed(BuiltinShellFailure.AuthorizationRevoked)))
    }
}
