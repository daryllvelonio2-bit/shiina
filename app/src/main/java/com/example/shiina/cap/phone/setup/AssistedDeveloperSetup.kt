package com.example.shiina.cap.phone.setup

import android.content.Context
import android.content.Intent
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.a11y.ScreenAccessibility
import com.example.shiina.core.device.shell.BuiltinShellFix
import com.example.shiina.core.device.shell.BuiltinShellStatus
import com.example.shiina.core.device.shell.PhoneSetupFlow
import com.example.shiina.MainActivity

/**
 * Result of assisted setup: [Done] finished or not needed; [Stopped] the user left Settings or accessibility disconnected,
 * so nothing was tapped; [Failed] got partway and could not find what to tap; [NeedsComputer] the system has no wireless
 * debugging: developer options and USB debugging are already on, and the rest needs a computer to run the start command once.
 */
internal enum class AssistOutcome { Done, Stopped, Failed, NeedsComputer }

/**
 * The user tapped Assisted once: open Developer options, USB debugging, and the pairing window for them; the user still taps any system confirmation themselves.
 * If it fails partway ([AssistOutcome.Failed]) or the system needs the computer route ([AssistOutcome.NeedsComputer]) and Shiina is still behind system Settings,
 * bring Shiina back to the foreground.
 * M28: on a system without wireless debugging the assisted run stops after USB debugging ([AssistOutcome.NeedsComputer]) instead of trying to open wireless debugging,
 * and the guide switches to "start once with a computer".
 */
internal suspend fun runAssistedDeveloperSetup(
    phone: PhoneServices,
    source: Context,
    service: ScreenAccessibility,
    profile: DeveloperOptionsProfile,
): AssistOutcome {
    val outcome = assist(phone, source, service, profile)
    if ((outcome == AssistOutcome.Failed || outcome == AssistOutcome.NeedsComputer) &&
        DeveloperOptionsNavigator.hasForegroundSettings(service)
    ) {
        runCatching { service.startActivity(Intent(service, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    return outcome
}

private suspend fun assist(
    phone: PhoneServices,
    source: Context,
    service: ScreenAccessibility,
    profile: DeveloperOptionsProfile,
): AssistOutcome {
    val app = service.applicationContext
    val resolver = app.contentResolver
    fun canContinue(from: Context) = ScreenAccessibility.instance.value === service &&
        (from !== service || DeveloperOptionsNavigator.hasForegroundSettings(service))

    var from = source
    if (!canContinue(from)) return AssistOutcome.Stopped
    val progress = PhoneSetupProgress(service)
    try {
        if (!runCatching { DeveloperSettings.developerOptions(resolver) }.getOrDefault(false)) {
            val entry = when (profile.start) {
                DeveloperOptionsStart.AboutPhone -> DeveloperSettings.aboutPhone().take(1)
                DeveloperOptionsStart.DeveloperOptions -> DeveloperSettings.developerOptionsPage().take(1)
            }
            if (!openSetupSettings(from, entry) || !DeveloperOptionsNavigator.enable(app, profile, progress::waitingForConfirmation)) return AssistOutcome.Failed
            from = service
        }

        fun needsPairing(): Boolean = when (val status = PhoneSetupFlow.effectiveStatus(phone.shellControl.status.value, phone.pairing.repairing.value)) {
            BuiltinShellStatus.NotPaired -> true
            is BuiltinShellStatus.Failed -> status.reason.duringPairing || status.fix == BuiltinShellFix.RePair
            else -> false
        }
        if (!needsPairing()) return AssistOutcome.Done
        if (!canContinue(from)) return AssistOutcome.Stopped
        if (!runCatching { DeveloperSettings.usbDebugging(resolver) }.getOrDefault(false)) {
            if (!openSetupSettings(from, DeveloperSettings.usbDebuggingPage()) ||
                !DeveloperOptionsNavigator.enableUsbDebugging(app, service, progress::waitingForConfirmation)
            ) return AssistOutcome.Failed
            from = service
        }
        if (!needsPairing()) return AssistOutcome.Done
        // M28: a system without wireless debugging cannot take the pairing route; the rest belongs to a computer
        if (DeveloperSettings.wirelessDebuggingMissing(resolver)) return AssistOutcome.NeedsComputer
        if (!canContinue(from)) return AssistOutcome.Stopped
        if (!openSetupSettings(from, DeveloperSettings.wirelessDebuggingPage())) return AssistOutcome.Failed
        phone.pairing.begin()
        return if (WirelessPairingNavigator.openPairing(app, profile.wirelessLayout, progress::waitingForConfirmation)) AssistOutcome.Done
            else AssistOutcome.Failed
    } finally {
        progress.close()
    }
}

private fun openSetupSettings(source: Context, intents: List<Intent>): Boolean = intents.any { intent ->
    val target = DeveloperOptionsNavigator.trustedSettingsIntent(source, intent) ?: return@any false
    if (source is ScreenAccessibility) target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { source.startActivity(target) }.isSuccess
}
