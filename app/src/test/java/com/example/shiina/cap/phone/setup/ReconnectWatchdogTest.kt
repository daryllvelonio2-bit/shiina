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
        assertTrue(ReconnectWatchdog.shouldAutoRetryOnWifi(BuiltinShellStatus.Failed(BuiltinShellFailure.WifiNotAllowed)))
        assertFalse(ReconnectWatchdog.shouldAutoRetryOnWifi(BuiltinShellStatus.Failed(BuiltinShellFailure.AuthorizationRevoked)))
        // Pure-Shizuku stops never auto-retry on a Wi-Fi return: the engine
        // ignores Wi-Fi for the Shizuku transport (binder changes drive it).
        assertFalse(ReconnectWatchdog.shouldAutoRetryOnWifi(BuiltinShellStatus.Failed(BuiltinShellFailure.ShizukuBindFailed)))
        assertFalse(ReconnectWatchdog.shouldAutoRetryOnWifi(BuiltinShellStatus.Failed(BuiltinShellFailure.ShizukuNotRunning)))
        assertFalse(ReconnectWatchdog.shouldAutoRetryOnWifi(BuiltinShellStatus.Failed(BuiltinShellFailure.ConnectFailed)))
        assertFalse(ReconnectWatchdog.shouldAutoRetryOnWifi(BuiltinShellStatus.Failed(BuiltinShellFailure.HelperStartFailed)))
        assertFalse(ReconnectWatchdog.shouldAutoRetryOnWifi(BuiltinShellStatus.Running))
        assertFalse(ReconnectWatchdog.shouldAutoRetryOnWifi(BuiltinShellStatus.NotPaired))
    }

    @Test
    fun wifiNotAllowedAndUsbStoppedShowActionableRetryableBanner() {
        val wifi = ReconnectWatchdog.banner(
            BuiltinShellStatus.Failed(BuiltinShellFailure.WifiNotAllowed), null,
        )
        assertTrue(wifi.show)
        assertTrue(wifi.canRetry)
        assertTrue(wifi.text.contains("wireless debugging"))

        val usb = ReconnectWatchdog.banner(
            BuiltinShellStatus.Failed(BuiltinShellFailure.UsbHelperStopped), null,
        )
        assertTrue(usb.show)
        assertTrue(usb.canRetry)
        assertTrue(usb.text.contains("USB"))
    }
}
