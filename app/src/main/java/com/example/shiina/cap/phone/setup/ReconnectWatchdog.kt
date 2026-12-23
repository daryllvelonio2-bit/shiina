package com.example.shiina.cap.phone.setup

import com.example.shiina.core.device.shell.BuiltinShellFailure
import com.example.shiina.core.device.shell.BuiltinShellStatus
import com.example.shiina.core.device.shell.ShizukuPlatformState

/**
 * IMP-196 reconnect decision: pure mapping from the live engine/shizuku
 * state to banner copy + whether a one-tap retry is meaningful. The engine
 * (BuiltinShellEngine) already auto-retries on Wi-Fi/wireless broadcasts;
 * this seam only surfaces the dropped state honestly and offers Retry.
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

    /** Whether the engine should auto-retry on a Wi-Fi return (binder back / network back). */
    fun shouldAutoRetryOnWifi(status: BuiltinShellStatus): Boolean = when (status) {
        is BuiltinShellStatus.Failed -> status.reason in setOf(
            BuiltinShellFailure.ConnectFailed, BuiltinShellFailure.NoWifi,
            BuiltinShellFailure.HelperStartFailed, BuiltinShellFailure.ShizukuBindFailed,
        )
        is BuiltinShellStatus.WirelessDebuggingOff -> true
        else -> false
    }
}
