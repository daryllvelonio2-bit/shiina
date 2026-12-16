package com.example.shiina.cap.phone.setup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.NonCancellable
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import com.example.shiina.a11y.ScreenAccessibility
import com.example.shiina.core.device.shell.A11yLossRecord
import com.example.shiina.core.device.shell.A11yObservation
import com.example.shiina.core.device.shell.A11yStartCheck
import com.example.shiina.core.device.shell.AccessibilityList
import com.example.shiina.core.device.shell.AccessibilityRepair
import com.example.shiina.core.device.shell.BootRestore
import com.example.shiina.core.device.shell.BuiltinShellControl
import com.example.shiina.core.device.shell.BuiltinShellStatus
import com.example.shiina.core.device.shell.PermissionCommands
import com.example.shiina.core.device.shell.PermissionResult
import com.example.shiina.core.device.shell.RecoveryCapability
import com.example.shiina.core.device.shell.RecoveryInputs
import com.example.shiina.core.device.shell.RecoveryPermissions
import com.example.shiina.core.device.shell.RecoveryPolicy
import com.example.shiina.core.device.shell.RestoreOutcome
import com.example.shiina.core.device.shell.ShellCommandRunner
import com.example.shiina.core.device.shell.ShellTransport
import com.example.shiina.settings.RecoverySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Automatic recovery of the built-in helper, and those capabilities. [runner] runs shell commands (via the helper or a paired connection; absent when neither is available);
 * capabilities and boot results are recorded in [settings]; [control] is the built-in helper itself. Built by [com.example.shiina.cap.phone.PhoneServices];
 * [start] watches the connection from app start.
 */
class BuiltinShellRecovery(
    context: Context,
    private val runner: ShellCommandRunner,
    private val settings: RecoverySettings,
    private val control: BuiltinShellControl,
) {
    private val app = context.applicationContext

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var started = false

    val permissions: RecoveryPermissions by lazy {
        // If the helper is running (however it was started) or pairing exists, commands have a route
        RecoveryPermissions({ runner.takeIf { control.status.value == BuiltinShellStatus.Running || control.paired } }, settings, app.packageName)
    }

    /**
     * Open the accessibility service automatically when it is not running; the result ([AccessibilityRepair.last]) gives the settings page something to say.
     * If the app itself may modify system settings (granted by "Restore after restart"), write directly without waiting for the helper; otherwise go through the helper.
     */
    val accessibilityRepair = AccessibilityRepair(
        restart = { gap -> if (canWriteSecure()) restartDirectly(gap) else permissions.restartAccessibility(gap) },
        consent = { settings.consent.value },
        direct = ::canWriteSecure,
    )

    private fun canWriteSecure() =
        app.checkSelfPermission(PermissionCommands.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** Same steps as [RecoveryPermissions.restartAccessibility], except the app writes system settings itself: add it if missing, or remove and re-add it if present but not bound. */
    private suspend fun restartDirectly(gapMs: Long): PermissionResult = withContext(Dispatchers.IO) {
        val cr = app.contentResolver
        val me = PermissionCommands.accessibilityService(app.packageName)
        fun read() = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        fun write(list: String) {
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, list.ifEmpty { null })
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, if (list.isEmpty()) 0 else 1)
        }
        try {
            val current = read()
            if (AccessibilityList.contains(current, me)) {
                write(AccessibilityList.without(current, me))
                withContext(NonCancellable) {
                    delay(gapMs)
                    // If re-adding fails, write back the original list (including the master switch) so Shiina does not vanish from the list; still report this attempt as failed
                    try {
                        write(AccessibilityList.with(read(), me))
                    } catch (e: Exception) {
                        runCatching { write(current.orEmpty()) }
                        throw e
                    }
                }
            } else {
                write(AccessibilityList.with(current, me))
            }
            PermissionResult.Done
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            PermissionResult.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Every time the helper becomes running (just paired, restarted after a drop, already paired at app start, connected by boot restore), fill in
     * the capabilities that default on, that the user did not turn off, and that have not taken effect yet. All those paths end in the same state, so this is the single place to check, not each caller.
     * Also watch the accessibility service: when it is not running and system settings can be written (the app is authorized or the helper is running), open it automatically.
     */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        scope.launch { permissions.applyWhenRunning(control.status) }
        val service = accessibility
        // Check at startup: after a force-stop the system removes the service from the list, or leaves it listed but unbound for a long time; record it for diagnostics
        val initial = service.value
        val seen = settings.accessibilitySeen
        scope.launch {
            val connected = withTimeoutOrNull(A11yStartCheck.CONNECT_WAIT_MS) { service.first { it.connected } } != null
            A11yStartCheck.loss(initial, connected, seen)?.let {
                settings.recordA11yLoss(A11yLossRecord(it, System.currentTimeMillis()))
            }
        }
        scope.launch { service.collect { if (it.connected) settings.accessibilitySeen = true } }
        scope.launch { accessibilityRepair.watch(service, control.status, userUnlocked) }
    }

    /**
     * Whether the user has unlocked since boot ([UserManager.isUserUnlocked]): before unlock the accessibility service cannot bind anyway, so auto-repair waits;
     * re-read on [Intent.ACTION_USER_UNLOCKED] so auto-repair can judge again. One per process.
     */
    private val userUnlocked: StateFlow<Boolean> by lazy {
        fun read() = runCatching { app.getSystemService(UserManager::class.java)?.isUserUnlocked }.getOrNull() != false
        callbackFlow {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) { trySend(read()) }
            }
            val filter = IntentFilter(Intent.ACTION_USER_UNLOCKED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else app.registerReceiver(receiver, filter)
            trySend(read()) // changes between registering and reading
            awaitClose { runCatching { app.unregisterReceiver(receiver) } }
        }.stateIn(scope, SharingStarted.Eagerly, read())
    }

    /** Whether Shiina is in the system list (follows system-settings changes) and whether the service instance is connected (follows connect/disconnect). One per process. */
    val accessibility: StateFlow<A11yObservation> by lazy { serviceObservations() }

    private fun serviceObservations(): StateFlow<A11yObservation> {
        val cr = app.contentResolver
        val me = PermissionCommands.accessibilityService(app.packageName)
        fun enabled() = AccessibilityList.contains(Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), me)
        val listChanges = callbackFlow {
            val observer = object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) { trySend(Unit) }
            }
            cr.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, observer)
            send(Unit)
            awaitClose { cr.unregisterContentObserver(observer) }
        }
        return combine(listChanges, ScreenAccessibility.instance) { _, service -> A11yObservation(enabled(), service != null) }
            .stateIn(scope, SharingStarted.Eagerly, A11yObservation(enabled(), ScreenAccessibility.instance.value != null))
    }

    /** After boot, re-enable wireless debugging and restart the helper per the effective 'Restore after restart' setting; return null when nothing needs doing. */
    suspend fun restoreAfterBoot(): RestoreOutcome? {
        // Never paired (the helper came from a computer over USB): Shiina cannot start the helper itself, so leave wireless debugging alone;
        // also leave it alone for root start, Shizuku mode, or when Shizuku is already ready
        if (!control.paired || control.rootStart || control.shizukuStart || control.transport == ShellTransport.Shizuku) return null
        val holds = app.checkSelfPermission(PermissionCommands.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED
        when (BootRestore.gate(Build.VERSION.SDK_INT, settings.consent.value, holds)) {
            BootRestore.Gate.Skip -> return null
            BootRestore.Gate.PermissionMissing -> return RestoreOutcome.PermissionMissing.also(settings::recordRestore)
            BootRestore.Gate.Act -> Unit
        }
        val cr = app.contentResolver
        // Capability check: a refused write (exception/false) or a read-back other than 1 both mean this phone does not support it
        val written = DeveloperSettings.turnOnWirelessDebugging(cr) && DeveloperSettings.wirelessDebugging(cr)
        if (!written) return RestoreOutcome.SettingUnavailable.also(settings::recordRestore)

        val outcome = withTimeoutOrNull(BOOT_BUDGET_MS) {
            RecoveryPolicy.recover(
                inputs = {
                    RecoveryInputs(
                        paired = control.paired,
                        // Off a trusted Wi-Fi the system flips the switch back: re-read every round and stop once flipped back
                        wirelessDebugging = DeveloperSettings.wirelessDebugging(cr),
                        status = control.status.value,
                    )
                },
                attempt = { control.retry() },
            )
        }
        val result = if (outcome?.recovered == true) RestoreOutcome.Restored else RestoreOutcome.NotRecovered
        return result.also(settings::recordRestore)
    }

    private companion object {
        /** About a minute remains after the boot broadcast's goAsync; leave margin. */
        const val BOOT_BUDGET_MS = 50_000L
    }
}
