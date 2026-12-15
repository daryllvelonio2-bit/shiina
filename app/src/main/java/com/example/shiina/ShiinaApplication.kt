package com.example.shiina

import android.app.Application
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.cap.phone.setup.BootRestoreHandler
import com.example.shiina.cap.phone.setup.RestoreWishSync
import com.example.shiina.capsule.CapsuleShortcutsPrefs
import com.example.shiina.core.device.shell.RecoveryConsent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Process entry point. Owns the single [PhoneServices] (helper hub, pairing
 * watchdog, recovery) and starts the watchdog + recovery observers once, so
 * pairing/connect survives leaving the setup screen (P94-P100).
 */
class ShiinaApplication : Application(), PhoneServices.Owner {

    override val phone: PhoneServices by lazy { PhoneServices(this) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Whether a phone task is running (restore-wish input); no task engine
     *  is wired to flip this yet, so it stays false until chat tasks bind. */
    private val taskBusy = MutableStateFlow(false)

    override fun onCreate() {
        super.onCreate()
        runCatching { phone.shellManager.start() }
        runCatching { phone.recovery.start() }
        runCatching {
            RestoreWishSync(
                phone.hub,
                capsuleAlways = MutableStateFlow(CapsuleShortcutsPrefs.isCapsuleEnabled(this)),
                taskRunning = taskBusy,
                consent = phone.recoverySettings.consent,
                accessibility = phone.recovery.accessibility,
            ).start(scope)
        }
        // Boot restore also runs from the receiver; nothing else to kick here.
        BootRestoreHandler::class.java
    }
}
