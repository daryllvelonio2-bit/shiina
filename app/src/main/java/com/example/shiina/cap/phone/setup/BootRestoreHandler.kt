package com.example.shiina.cap.phone.setup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.shiina.cap.phone.PhoneServices
import kotlinx.coroutines.launch

/**
 * Boot broadcast. Acts only when the user enabled "Restore after restart" and Shiina still holds permission to modify system settings;
 * otherwise it does nothing (the decision is in [BuiltinShellRecovery.restoreAfterBoot]).
 * An app update ([Intent.ACTION_MY_PACKAGE_REPLACED]) kills the process and drops the built-in helper, so it shares the boot restore path.
 */
open class BootRestoreHandler : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!isRestart(intent.action)) return
        val pending = goAsync()
        val phone = PhoneServices.of(context)
        phone.pairing.scope.launch {
            try {
                // Laptop-free path first: when the user enabled self-start, bring Shizuku
                // up ourselves (loopback adbd + rish) so the watchdog can start the helper
                // via Shizuku — no wireless-debugging pairing or PC needed. The engine's
                // need() then launches the helper; restoreAfterBoot covers the paired case.
                runCatching { phone.selfHostedShizuku.autoStartIfEnabled() }
                runCatching { phone.recovery.restoreAfterBoot() }
                runCatching { phone.shellManager.need() }
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        /** The process was just restarted by the system and everything it had open is gone: a boot, or the app was just updated. Both share one restore path. */
        fun isRestart(action: String?): Boolean =
            action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED
    }
}
