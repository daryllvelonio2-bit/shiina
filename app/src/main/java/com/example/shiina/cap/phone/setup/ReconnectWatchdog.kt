package com.example.shiina.cap.phone.setup

import com.example.shiina.core.device.shell.BuiltinShellFailure
import com.example.shiina.core.device.shell.BuiltinShellStatus
import com.example.shiina.core.device.shell.ShizukuPlatformState

/**
 * IMP-196 reconnect decision: pure mapping from the live engine/shizuku
 * state to banner copy + whether a one-tap retry is meaningful. The engine
 * (BuiltinShellEngine) already auto-retries on Wi-Fi/wireless broadcasts
 * and on Shizuku binder changes; this seam only surfaces the dropped
 * state honestly and offers Retry. [shouldAutoRetryOnWifi] mirrors the
 * engine's live `wifiAvailable()` gate: it ignores Shizuku-transport
 * stops (the engine returns immediately for pure Shizuku), and any
 * reason outside the transient set waits for the user or a switch
 * change — so the banner never promises an auto-reconnect the engine
 * will not perform.
 */
object ReconnectWatchdog {

    data class Banner(val show: Boolean, val text: String, val canRetry: Boolean)

    fun banner(status: BuiltinShellStatus, shizuku: ShizukuPlatformState?): Banner = when (status) {
        is BuiltinShellStatus.Running -> Banner(false, "", false)
        is BuiltinShellStatus.Connecting -> Banner(false, "Reconnecting phone control…", false)
        is BuiltinShellStatus.NotPaired -> Banner(false, "", false)
        is BuiltinShellStatus.WirelessDebuggingOff -> Banner(
            true,
            "Wireless debugging is off — phone control will reconnect when it turns back on. Turn it on, or retry below.",
            canRetry = true,
        )
        is BuiltinShellStatus.Failed -> when (status.reason) {
            BuiltinShellFailure.ShizukuNotRunning, BuiltinShellFailure.ShizukuPermissionNeeded,
            BuiltinShellFailure.ShizukuBindFailed, BuiltinShellFailure.ShizukuNotInstalled -> Banner(
                true,
                shizukuLine(status.reason, shizuku),
                canRetry = true,
            )
            BuiltinShellFailure.NoWifi -> Banner(
                true,
                "No Wi-Fi — wireless ADB cannot reconnect. Reconnect Wi-Fi and tap Retry.",
                canRetry = true,
            )
            BuiltinShellFailure.WifiNotAllowed -> Banner(
                true,
                "This Wi-Fi has not allowed wireless debugging yet. Turn wireless debugging on by hand once on this network, then tap Retry.",
                canRetry = true,
            )
            BuiltinShellFailure.UsbHelperStopped -> Banner(
                true,
                "The USB-started helper stopped. Run the USB start command again, or tap Retry to reconnect over wireless debugging.",
                canRetry = true,
            )
            BuiltinShellFailure.RootDenied, BuiltinShellFailure.RootNoAnswer -> Banner(
                true,
                "Root helper was not authorized. Tap Retry to ask again, or turn on wireless debugging instead.",
                canRetry = true,
            )
            BuiltinShellFailure.NotLocal -> Banner(
                true,
                "Wireless ADB target is not this device. Tap Retry, or re-pair in Phone control setup.",
                canRetry = true,
            )
            BuiltinShellFailure.AuthorizationRevoked, BuiltinShellFailure.WrongCode,
            BuiltinShellFailure.PairingWindowClosed, BuiltinShellFailure.KeyUnreadable -> Banner(
                true,
                "Phone control needs re-pairing (authorization revoked or key unreadable). Open Phone control setup to pair again.",
                canRetry = false,
            )
            else -> Banner(true, "Phone control disconnected. Tap Retry to reconnect without redoing setup.", canRetry = true)
        }
    }

    private fun shizukuLine(reason: BuiltinShellFailure, shizuku: ShizukuPlatformState?): String {
        val detail = shizuku?.let {
            when {
                !it.installed -> "Shizuku is not installed."
                !it.running -> "Shizuku stopped (its binder dropped)."
                !it.permissionGranted -> "Shizuku is running but Shiina is not authorized."
                else -> "Shizuku helper bind failed."
            }
        } ?: "Shizuku state unknown."
        return "$detail Tap Retry to re-attach. If Shizuku itself stopped, start it in the Shizuku app first."
    }

    /**
     * Whether the engine auto-retries on a Wi-Fi return for this status.
     * Mirrors BuiltinShellEngine.wifiAvailable():
     *  - pure-Shizuku stops never auto-retry on Wi-Fi (the engine returns
     *    immediately; Shizuku binder changes drive reconnect instead);
     *  - NoWifi always retries; WirelessDebuggingOff / WifiNotAllowed
     *    retry only when the engine can turn wireless debugging on for
     *    the user (autoOn present) -- that is the WirelessDebuggingOff
     *    case and the off-but-blocked WifiNotAllowed case;
     *  - everything else (revoked key, wrong code, root answers, ...)
     *    waits for the user or a switch change.
     */
    fun shouldAutoRetryOnWifi(status: BuiltinShellStatus): Boolean = when (status) {
        is BuiltinShellStatus.WirelessDebuggingOff -> true
        is BuiltinShellStatus.Failed -> status.reason in AUTO_RETRY_ON_WIFI
        else -> false
    }

    private val AUTO_RETRY_ON_WIFI = setOf(
        BuiltinShellFailure.NoWifi,
        BuiltinShellFailure.WifiNotAllowed,
    )
}
