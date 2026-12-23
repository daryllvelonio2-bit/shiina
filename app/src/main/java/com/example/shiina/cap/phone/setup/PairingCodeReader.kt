package com.example.shiina.cap.phone.setup

import com.example.shiina.diagnostics.DiagLog

import android.content.Context
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.example.shiina.a11y.ScreenAccessibility
import com.example.shiina.a11y.breadthFirst
import com.example.shiina.a11y.SystemPickers
import com.example.shiina.core.device.shell.BuiltinShellControl
import com.example.shiina.core.device.shell.PairingDiscovery
import com.example.shiina.core.device.shell.PairingScreen
import com.example.shiina.core.device.shell.PhoneSetupFlow
import com.example.shiina.core.device.shell.PairingScreenReading
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart

/**
 * During pairing, borrow Shiina's accessibility service to read the pairing code from the system pairing window, and pair directly once read, so the user need not fill it in from a notification.
 * Runs only while [PairingCoordinator] is active, and only watches system Settings windows; the code read is never logged.
 * When accessibility is off it does nothing, and pairing still proceeds via the notification.
 */
internal object PairingCodeReader {
    /** Window content often arrives in several updates; wait for it to settle before reading. */
    private const val SETTLE_MS = 300L
    private const val MAX_NODES = 400
    private const val TAG = "ShiinaPairing"

    suspend fun run(context: Context, control: BuiltinShellControl, coordinator: PairingCoordinator) {
        val settings = SystemPickers.settingsPackage(context.packageManager) ?: run {
            DiagLog.warn(TAG, "no system settings app found; not reading the code")
            return
        }
        val tried = mutableSetOf<String>()
        var last: String? = null
        ScreenAccessibility.instance.collectLatest { service ->
            if (service == null) {
                Log.i(TAG, "accessibility not running; the code goes through the notification")
                return@collectLatest
            }
            Log.i(TAG, "reading the pairing window of $settings")
            merge(
                service.eventsFor(Display.DEFAULT_DISPLAY).filter { it.packageName?.toString() == settings }.map { },
                // When no port was read from the window, read once more after the port is found, without waiting for a new accessibility event.
                control.pairingDiscovery.filterIsInstance<PairingDiscovery.Found>().map { },
            )
                .onStart { emit(Unit) }
                .conflate()
                .collect {
                    delay(SETTLE_MS)
                    val portFound = control.pairingDiscovery.value is PairingDiscovery.Found
                    val status = PhoneSetupFlow.effectiveStatus(control.status.value, coordinator.repairing.value)
                    val readings = readings(service, settings)
                    // Log a note only when what was seen differs from last time; never log the code itself, only whether one was seen
                    val seen = "${readings.size} window(s), code ${readings.any { it.code != null }}, port ${readings.firstNotNullOfOrNull { it.port }}, port found $portFound, status $status"
                    if (seen != last) {
                        Log.i(TAG, "saw $seen")
                        last = seen
                    }
                    val attempt = readings.firstNotNullOfOrNull {
                        PairingScreen.attempt(it, portFound, status, tried)
                    } ?: return@collect
                    Log.i(TAG, "read a code from the screen; pairing")
                    tried += attempt.code
                    coordinator.pair(attempt.code, attempt.port)
                }
        }
    }

    /** Read each system Settings window once: the pairing code and port must come from the same window (the page under the pairing window also has an 'IP:port'). */
    private fun readings(service: ScreenAccessibility, settings: String): List<PairingScreenReading> =
        service.windowsOn(Display.DEFAULT_DISPLAY).mapNotNull { w ->
            val root = runCatching { w.root }.getOrNull() ?: return@mapNotNull null
            if (root.packageName?.toString() != settings) return@mapNotNull null
            PairingScreen.read(texts(root))
        }

    private fun texts(root: AccessibilityNodeInfo): List<String> =
        root.breadthFirst(MAX_NODES).mapNotNull { n -> n.text?.toString()?.takeIf { it.isNotBlank() } }.toList()
}
