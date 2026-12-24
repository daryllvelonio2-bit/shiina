package com.example.shiina.cap.phone

import android.content.Context
import com.example.shiina.cap.phone.setup.BuiltinShellManager
import com.example.shiina.cap.phone.setup.SelfHostedShizuku
import com.example.shiina.cap.phone.setup.BuiltinShellRecovery
import com.example.shiina.cap.phone.setup.PairingCoordinator
import com.example.shiina.cap.phone.setup.PhoneSetupPrompt
import com.example.shiina.cap.phone.shell.BuiltinShellConnection
import com.example.shiina.cap.phone.shell.HelperHub
import com.example.shiina.cap.phone.shell.SharedShell
import com.example.shiina.chat.GrantedFolderFiles
import com.example.shiina.core.device.shell.BuiltinShellControl
import com.example.shiina.settings.RecoverySettings

/**
 * Phone capability services for this process (adapted from Shiina's
 * PhoneServices): the helper handoff hub, pairing + watchdog manager,
 * auto-recovery, the shared shell connection, the pairing flow, and the
 * "go to settings" prompt. The helper process (HelperMain/ShellService)
 * runs as shell and never goes through here.
 */
class PhoneServices(context: Context) {
    private val app = context.applicationContext

    // IMP-146: push the live SAF grants' display locations (canonical
    // shared-storage paths) as the helper's device-file policy roots, so
    // list/search/open through the helper only reach folders the user
    // actually granted. read on the sync thread (syncDeviceFiles reads
    // off-lock); grants() is internally synchronized in GrantedFolderFiles.
    private val grantedFolders = GrantedFolderFiles(app)
    val hub = HelperHub(app, grantedDeviceRoots = {
        runCatching { grantedFolders.grants() }.getOrDefault(emptyList())
            .filter { it.available }
            .mapNotNull { it.displayLocation }
    })

    val shellManager = BuiltinShellManager(app, hub) { recoverySettings.consent.value }

    val selfHostedShizuku = SelfHostedShizuku(
        app,
        { shellManager.shizuku.state.value.running },
        { shellManager.refreshShizukuAsync() },
    ).also { host ->
        // Late-bind into the shell manager's platform so the watchdog can start
        // Shizuku itself (laptop-free) whenever the helper is needed.
        shellManager.selfHostedShizukuProvider = { host }
    }

    val shellControl: BuiltinShellControl get() = shellManager.engine

    val recoverySettings: RecoverySettings by lazy { RecoverySettings(RecoverySettings.prefs(app)) }

    val recovery: BuiltinShellRecovery by lazy { BuiltinShellRecovery(app, shellManager.commandRunner, recoverySettings, shellControl) }

    val sharedShell = SharedShell { BuiltinShellConnection(hub) { shellManager.need() } }

    val pairing: PairingCoordinator by lazy { PairingCoordinator(app, shellControl) }

    val setupPrompt = PhoneSetupPrompt(app)

    interface Owner {
        val phone: PhoneServices
    }

    companion object {
        fun of(context: Context): PhoneServices = (context.applicationContext as? Owner)?.phone
            ?: error("the Application (${context.applicationContext.javaClass.name}) must implement PhoneServices.Owner to give the phone's shared services")
    }
}
