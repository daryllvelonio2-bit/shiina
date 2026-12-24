package com.example.shiina.settings.ui

import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.shiina.MainActivity
import com.example.shiina.a11y.ScreenAccessibility
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.cap.phone.setup.AssistOutcome
import com.example.shiina.cap.phone.setup.DeveloperOptionsProfile
import com.example.shiina.cap.phone.setup.DeveloperOptionsProfiles
import com.example.shiina.cap.phone.setup.DeveloperSettings
import com.example.shiina.cap.phone.setup.PairingNotifier
import com.example.shiina.cap.phone.setup.runAssistedDeveloperSetup
import com.example.shiina.core.device.shell.PairingChannelHealth
import com.example.shiina.core.device.shell.PairingDiscovery
import com.example.shiina.core.device.shell.PhoneSetupFlow
import com.example.shiina.core.device.shell.SetupInputs
import com.example.shiina.core.device.shell.SetupStep
import com.example.shiina.settings.DeviceAccess
import com.example.shiina.settings.ui.PhoneSetupCopy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import android.os.SystemClock

private val StepSetSaver = Saver<Set<SetupStep>, String>(
    save = { set -> set.joinToString(",") { it.name } },
    restore = { s -> s.split(',').mapNotNull { n -> SetupStep.entries.firstOrNull { it.name == n } }.toSet() },
)

/**
 * Live phone-control wizard state (P93–P100): polls the device switches,
 * feeds core [PhoneSetupFlow], and owns the pairing coordinator lifecycle
 * (auto-read via accessibility, notification code entry, assisted tapping),
 * the manual connect-port fallback, and the USB start card.
 */
@Composable
fun PhoneSetupScreen(
    repair: Boolean = false,
    onOpenPairingChannel: () -> Unit = {},
    onAllowNotifications: () -> Unit = {},
    onOpenSettingsPage: (Intent) -> Unit = {},
    onClose: () -> Unit,
    /** IMP-076: true when mounted as onboarding Step 3 (terminal button reads "Next"). */
    onboarding: Boolean = false,
) {
    val context = LocalContext.current
    val phone = remember { PhoneServices.of(context) }
    val pairing = phone.pairing
    val discovery by phone.shellControl.pairingDiscovery.collectAsState()
    val scanning by phone.shellManager.scanningPorts.collectAsState()
    val shell by phone.shellControl.status.collectAsState()
    var repairStarted by rememberSaveable { mutableStateOf(false) }
    if (repair && !repairStarted) { repairStarted = true; pairing.startRepair() }
    val repairing by pairing.repairing.collectAsState()

    var confirmed by rememberSaveable(stateSaver = StepSetSaver) { mutableStateOf(emptySet<SetupStep>()) }
    var revisit by rememberSaveable { mutableStateOf<SetupStep?>(null) }
    var askedNotifications by rememberSaveable { mutableStateOf(false) }
    var accessibilitySkipped by rememberSaveable { mutableStateOf(false) }
    var accessibilityConfirmationPending by rememberSaveable { mutableStateOf(ScreenAccessibility.instance.value == null) }
    var accessibilityFirst by rememberSaveable { mutableStateOf(false) }
    var assistFailed by rememberSaveable { mutableStateOf(false) }
    var usbAsked by rememberSaveable { mutableStateOf(false) }
    var stalledMs by remember { mutableLongStateOf(0L) }

    // IMP-002: device switches are re-read on ON_RESUME (returning from a
    // system settings page) instead of a tight 2s Main-thread poll that ran
    // while backgrounded. The tick still invalidates [inputs] below.
    var ticks by remember { mutableStateOf(0L) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { ticks++ }
    @Suppress("UNUSED_EXPRESSION") ticks

    val inputs = remember(discovery, repairing, confirmed, revisit, accessibilitySkipped, stalledMs, usbAsked, accessibilityFirst, accessibilityConfirmationPending, ticks) {
        buildSetupInputs(context, phone, discovery, repairing, accessibilitySkipped, confirmed, revisit, stalledMs, usbAsked, accessibilityFirst, accessibilityConfirmationPending)
    }
    val confirmationPending = inputs.accessibilityConfirmationPending
    val view = PhoneSetupFlow.view(inputs)
    val navigationScope = rememberCoroutineScope()
    var navigation by remember { mutableStateOf<Job?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val profileLookup = remember { CompletableDeferred<DeveloperOptionsProfile?>() }
    var developerProfile by remember { mutableStateOf<DeveloperOptionsProfile?>(null) }
    LaunchedEffect(Unit) {
        developerProfile = DeveloperOptionsProfiles.forDevice()
        profileLookup.complete(developerProfile)
        if (developerProfile != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) accessibilityFirst = true
    }
    val assistAvailable = accessibilityFirst && developerProfile != null && !assistFailed
    val assistPairing = assistAvailable && inputs.accessibility && !view.revisiting &&
        (view.current == SetupStep.PairingCode || view.current == SetupStep.WirelessDebugging)

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { navigation?.cancel() }

    fun openAccessibility() {
        if (!accessibilityFirst) {
            onOpenSettingsPage(DeviceAccess.accessibilitySettingsIntent())
            return
        }
        navigation?.cancel()
        accessibilityConfirmationPending = true
        pairing.end(keepRepairing = true)
        onOpenSettingsPage(DeviceAccess.accessibilitySettingsIntent())
    }

    fun startAssistedSetup(service: ScreenAccessibility) {
        navigation?.cancel()
        navigation = navigationScope.launch {
            val profile = profileLookup.await() ?: return@launch
            if (lifecycle.currentState != Lifecycle.State.RESUMED) return@launch
            // M28: a system without wireless debugging stops the assisted run after USB debugging;
            // the guide switches to "start once with a computer" (the same route as asking for USB).
            when (runAssistedDeveloperSetup(phone, context, service, profile)) {
                AssistOutcome.Failed -> assistFailed = true
                AssistOutcome.NeedsComputer -> usbAsked = true
                else -> Unit
            }
        }
    }

    fun confirmAccessibility() {
        if (!confirmationPending || lifecycle.currentState != Lifecycle.State.RESUMED) return
        val service = ScreenAccessibility.instance.value ?: return
        accessibilityConfirmationPending = false
        revisit = null
        if (!view.revisiting && assistAvailable) startAssistedSetup(service)
    }

    fun openPairing(assist: Boolean) {
        navigation?.cancel()
        val service = ScreenAccessibility.instance.value
        if (assist && service != null) {
            startAssistedSetup(service)
            return
        }
        pairing.begin()
        onOpenSettingsPage(DeveloperSettings.wirelessDebuggingPage().firstOrNull() ?: Intent(Settings.ACTION_SETTINGS))
    }

    val stallPoint = PhoneSetupFlow.stallPoint(view)
    LaunchedEffect(stallPoint) {
        stalledMs = 0L
        if (stallPoint == null) return@LaunchedEffect
        val start = SystemClock.elapsedRealtime()
        while (stalledMs < PhoneSetupFlow.STALL_MS) {
            delay(1_000L)
            stalledMs = SystemClock.elapsedRealtime() - start
        }
    }
    LaunchedEffect(view.usbFallback) { if (view.usbFallback) usbAsked = true }
    val revisitDetected = revisit?.let { PhoneSetupFlow.detected(it, inputs) }
    var revisitSawOff by rememberSaveable(revisit) { mutableStateOf(false) }
    LaunchedEffect(revisit, revisitDetected) {
        if (revisitDetected == false) revisitSawOff = true
        else if (revisitDetected == true && revisitSawOff && !confirmationPending) revisit = null
    }
    LaunchedEffect(view.current) {
        if (!confirmationPending && view.current == SetupStep.PairingCode) pairing.begin()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (!confirmationPending && view.current == SetupStep.PairingCode) pairing.begin()
    }
    LaunchedEffect(view.current) {
        if (view.current == SetupStep.PairingCode) accessibilitySkipped = true
    }
    val notificationsOff = view.needsNotifications
    LaunchedEffect(notificationsOff) {
        if (!confirmationPending && notificationsOff && !askedNotifications && lifecycle.currentState == Lifecycle.State.RESUMED && navigation?.isActive != true) {
            askedNotifications = true
            onAllowNotifications()
        }
    }
    LaunchedEffect(Unit) { phone.shellManager.usbScript.refresh() }
    val usbCommand = remember { phone.shellManager.usbScript.command() }

    // M28 — one thing per screen: the assisted route renders Start/Ready/Running/Computer;
    // manual (or failed) renders the classic checklist. Manual is reachable from Running ("Stop,
    // set it up myself"), after which the user drives the checklist.
    var manualPicked by rememberSaveable { mutableStateOf(false) }
    val assisting = navigation?.isActive == true
    val screen = SetupScreens.pick(
        view,
        wirelessMissing = inputs.wirelessMissing,
        auto = assistAvailable && !manualPicked,
        assisting = assisting,
        canConfirmAccessibility = view.canConfirmAccessibility,
    )
    val progress = AutoProgress(
        developerOptions = DeveloperSettings.developerOptions(context.contentResolver),
        usbDebugging = DeveloperSettings.usbDebugging(context.contentResolver),
        wirelessDebugging = DeveloperSettings.wirelessDebugging(context.contentResolver),
        computer = inputs.wirelessMissing,
    )

    PhoneSetupContent(
        onboarding = onboarding,
        view = view,
        discovery = discovery,
        scanning = scanning,
        usbCommand = usbCommand,
        assistPairing = assistPairing,
        assistFailed = assistFailed,
        screen = screen,
        progress = progress,
        onStartAssist = {
            navigation?.cancel()
            val service = ScreenAccessibility.instance.value
            if (service != null) startAssistedSetup(service)
        },
        onManualStop = {
            navigation?.cancel()
            manualPicked = true
        },
        onStepAction = { step ->
            when (step) {
                SetupStep.DeveloperOptions -> {
                    val service = ScreenAccessibility.instance.value
                    if (assistAvailable && inputs.accessibility && service != null && !view.revisiting) startAssistedSetup(service)
                    else onOpenSettingsPage(DeveloperSettings.aboutPhone().first())
                }
                SetupStep.UsbDebugging -> {
                    val service = ScreenAccessibility.instance.value
                    if (assistAvailable && inputs.accessibility && service != null && !view.revisiting) startAssistedSetup(service)
                    else onOpenSettingsPage(DeveloperSettings.usbDebuggingPage().first())
                }
                SetupStep.Accessibility -> openAccessibility()
                SetupStep.WirelessDebugging -> if (assistPairing) openPairing(true) else onOpenSettingsPage(DeveloperSettings.developerOptionsPage().first())
                SetupStep.PairingCode -> openPairing(assistPairing)
                SetupStep.Connect -> Unit
            }
        },
        onFailureFix = { fix ->
            when (fix) {
                com.example.shiina.core.device.shell.BuiltinShellFix.Retry -> phone.pairing.scope.launch { phone.shellControl.retry() }
                com.example.shiina.core.device.shell.BuiltinShellFix.RePair -> openPairing(assistPairing)
                com.example.shiina.core.device.shell.BuiltinShellFix.OpenWifi -> onOpenSettingsPage(Intent(Settings.ACTION_WIFI_SETTINGS))
                com.example.shiina.core.device.shell.BuiltinShellFix.OpenWirelessDebugging -> onOpenSettingsPage(DeveloperSettings.wirelessDebuggingPage().first())
                com.example.shiina.core.device.shell.BuiltinShellFix.RunUsbCommand ->
                    copyToClipboardText(context, PhoneSetupCopy.USB_TITLE, usbCommand)
            }
        },
        onAllowNotifications = onAllowNotifications,
        onOpenPairingChannel = onOpenPairingChannel,
        onConfirmStep = { step ->
            if (step == SetupStep.Accessibility) confirmAccessibility()
            else { confirmed = confirmed + step; revisit = null }
        },
        onSubmit = { code, port -> pairing.submit(code, port) },
        onAppInfo = { onOpenSettingsPage(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${context.packageName}"))) },
        onSkipAccessibility = { accessibilityConfirmationPending = false; accessibilitySkipped = true; revisit = null },
        onRevisit = { step -> revisit = step },
        onConnectPort = { port ->
            phone.pairing.scope.launch {
                phone.sharedShell.reconnect()
                phone.shellManager.connectWithPort(port)
            }
        },
        onAskUsb = { usbAsked = true },
        onCopyUsbCommand = { copyToClipboardText(context, PhoneSetupCopy.USB_TITLE, usbCommand) },
        onClose = {
            navigation?.cancel()
            if (view.phase == com.example.shiina.core.device.shell.SetupPhase.Guide ||
                view.phase == com.example.shiina.core.device.shell.SetupPhase.Failed) pairing.end() else pairing.cancelRepair()
            onClose()
        },
    )
}

private fun copyToClipboardText(context: Context, label: String, text: String) {
    val cm = context.getSystemService(android.content.ClipboardManager::class.java) ?: return
    cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text))
}

/** Live inputs for [PhoneSetupFlow]: device switches + helper status + wizard-local state. */
private fun buildSetupInputs(
    context: Context,
    phone: PhoneServices,
    discovery: PairingDiscovery,
    repairing: Boolean,
    accessibilitySkipped: Boolean,
    confirmed: Set<SetupStep>,
    revisit: SetupStep?,
    stalledMs: Long,
    usbAsked: Boolean,
    accessibilityFirst: Boolean,
    accessibilityConfirmationPending: Boolean,
): SetupInputs {
    val cr = context.contentResolver
    val nm = context.getSystemService(NotificationManager::class.java)
    return SetupInputs(
        developerOptions = DeveloperSettings.developerOptions(cr),
        wirelessDebugging = Settings.Global.getString(cr, DeveloperSettings.ADB_WIFI_ENABLED)?.let { it == "1" },
        status = phone.shellControl.status.value,
        discovery = discovery,
        notificationsAllowed = nm.areNotificationsEnabled(),
        pairingChannel = PairingNotifier.ensureChannel(context).health,
        repair = repairing,
        usbDebugging = DeveloperSettings.usbDebugging(cr),
        accessibility = ScreenAccessibility.instance.value != null,
        accessibilitySkipped = accessibilitySkipped,
        restrictedSettings = restrictedSettings(context),
        confirmed = confirmed,
        revisit = revisit,
        wirelessMissing = DeveloperSettings.wirelessDebuggingMissing(cr),
        stalledMs = stalledMs,
        usbAsked = usbAsked,
        restart = phone.shellControl.restart,
        developerSettingsMissing = DeveloperSettings.developerOptionsPageMissing(context.packageManager),
        accessibilityFirst = accessibilityFirst,
        accessibilityConfirmationPending = accessibilityFirst && accessibilityConfirmationPending,
    )
}

private fun restrictedSettings(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
    val mode = runCatching {
        context.getSystemService(AppOpsManager::class.java)
            .unsafeCheckOpNoThrow("android:access_restricted_settings", Process.myUid(), context.packageName)
    }.getOrNull() ?: return false
    return mode != AppOpsManager.MODE_ALLOWED
}
