package com.example.shiina.setup

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.BuildConfig
import com.example.shiina.device.DeviceProfiles
import com.example.shiina.settings.DeviceAccess
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.settings.SettingsState
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.ProgressDots
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.delay

// ---------------------------------------------------------------------------
// Live device checks (A21/P93, A22). Every value here is read from the device
// at call time; nothing is cached in Compose state across polls.
// ---------------------------------------------------------------------------

/** Developer options enabled? Settings.Global `development_settings_enabled`. */
fun developerOptionsOn(context: Context): Boolean = runCatching {
    Settings.Global.getInt(context.contentResolver, "development_settings_enabled", 0) == 1
}.getOrDefault(false)

/** USB debugging enabled? Settings.Global `adb_enabled` (same key DeviceExtras reads). */
fun usbDebuggingOn(context: Context): Boolean = runCatching {
    Settings.Global.getInt(context.contentResolver, "adb_enabled", 0) == 1
}.getOrDefault(false)

/**
 * Wireless debugging on? Settings.Global `adb_wifi_enabled` (1 = on), guarded
 * for OEMs that never write the key: null means this phone does not report the
 * setting at all, so the wizard treats it as unknown rather than off.
 */
fun wirelessDebuggingState(context: Context): Boolean? = runCatching {
    val v = Settings.Global.getString(context.contentResolver, "adb_wifi_enabled")
        ?: return null
    v.toIntOrNull()?.let { it == 1 }
}.getOrNull()

/** The Developer options page, with the About-phone page as the fallback. */
fun developerOptionsIntent(context: Context): Intent =
    runCatching { Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }
        .getOrDefault(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))

/**
 * Pure core of [phoneReadyNow]: phone control is ready when accessibility is
 * on AND wireless debugging is either on or absent ([wireless] == null).
 * `null` means `Settings.Global adb_wifi_enabled` is absent — this phone has
 * no Wireless debugging setting (Android <11 / EMUI / many OEMs) — so
 * accessibility + USB debugging is the available path (pairing/connect are
 * manual/USB helpers; see the USB start card). `false` (setting exists, off)
 * still blocks.
 */
fun phoneReady(accessibility: Boolean, wireless: Boolean?): Boolean =
    accessibility && (wireless == true || wireless == null)

/**
 * A22: phone control is ready only when the real device says so —
 * accessibility enabled AND (wireless debugging on OR absent on this phone).
 * This is the single definition onboarding, the Settings pill, and
 * PhoneControlSection must all agree on (via `SettingsState.phoneReady`).
 */
fun phoneReadyNow(context: Context): Boolean =
    phoneReady(DeviceAccess.accessibilityEnabled(context), wirelessDebuggingState(context))

/** One live snapshot of every check the wizard polls. */
data class PhoneChecks(
    val developerOptions: Boolean,
    val usbDebugging: Boolean,
    val accessibility: Boolean,
    val wirelessDebugging: Boolean?,
    val overlay: Boolean,
    val batteryUnrestricted: Boolean,
    val notificationAccess: Boolean,
)

fun readPhoneChecks(context: Context): PhoneChecks = PhoneChecks(
    developerOptions = developerOptionsOn(context),
    usbDebugging = usbDebuggingOn(context),
    accessibility = DeviceAccess.accessibilityEnabled(context),
    wirelessDebugging = wirelessDebuggingState(context),
    overlay = DeviceAccess.overlayGranted(context),
    batteryUnrestricted = DeviceAccess.ignoringBatteryOptimizations(context),
    notificationAccess = DeviceAccess.notificationAccessEnabled(context),
)

/**
 * Polls [readPhoneChecks] every [intervalMs] while the page is visible, plus
 * once on every resume. Returns the latest snapshot; the first frame is read
 * synchronously so the wizard never flashes a wrong "off" state.
 */
@Composable
fun rememberPhoneChecks(intervalMs: Long = 2_000L): PhoneChecks {
    val context = LocalContext.current
    var checks by remember(context) { mutableStateOf(readPhoneChecks(context)) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) checks = readPhoneChecks(context)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(context, intervalMs) {
        while (true) {
            delay(intervalMs)
            checks = readPhoneChecks(context)
        }
    }
    return checks
}

// ---------------------------------------------------------------------------
// A21/P93 wizard. Six steps, each backed by a live check. A step can never be
// ticked by local state: Developer options / USB debugging / Accessibility /
// Wireless debugging tick only when the polled device value says on. Pairing
// and Connect have no readable system switch, so they never auto-tick — see
// [PairingStep] and [ConnectStep].
// ---------------------------------------------------------------------------

enum class PhoneStepKind { DeveloperOptions, UsbDebugging, Accessibility, WirelessDebugging, PairingCode, Connect }

data class PhoneStepSpec(
    val kind: PhoneStepKind,
    val title: String,
    val explanation: String,
    val actionLabel: String,
)

val PHONE_STEPS: List<PhoneStepSpec> = listOf(
    PhoneStepSpec(
        PhoneStepKind.DeveloperOptions, "Turn on Developer options", "In Settings › About phone, tap “Build number” 7 times until Developer options appears.", "Open About phone",
    ),
    PhoneStepSpec(
        PhoneStepKind.UsbDebugging, "Turn on USB debugging", "In Developer options, turn on “USB debugging” and allow this phone when asked.", "Open Developer options",
    ),
    PhoneStepSpec(
        PhoneStepKind.Accessibility, "Turn on accessibility", "Shiina reads settings pages with its accessibility service. You can skip this for now.", "Open Accessibility settings",
    ),
    PhoneStepSpec(
        PhoneStepKind.WirelessDebugging, "Turn on Wireless debugging", "In Developer options, turn on “Wireless debugging”. Pairing over Wi-Fi lets Shiina connect without a cable.", "Open Developer options",
    ),
    PhoneStepSpec(
        PhoneStepKind.PairingCode, "Pair with a code", "Open “Pair device with pairing code” in Wireless debugging, then enter the 6-digit code here.", "Pair",
    ),
    PhoneStepSpec(
        PhoneStepKind.Connect, "Connect automatically", "After pairing, Shiina connects to this phone over Wi-Fi by itself.", "Connect",
    ),
)

/** The live tick for a switch-backed step; null for Pairing/Connect (no readable switch). Pure live-switch read — never faked from local state. */
fun stepTick(kind: PhoneStepKind, checks: PhoneChecks): Boolean? = when (kind) {
    PhoneStepKind.DeveloperOptions -> checks.developerOptions
    PhoneStepKind.UsbDebugging -> checks.usbDebugging
    PhoneStepKind.Accessibility -> checks.accessibility
    PhoneStepKind.WirelessDebugging -> checks.wirelessDebugging ?: false
    PhoneStepKind.PairingCode, PhoneStepKind.Connect -> null
}

/**
 * Whether this phone HAS a Wireless debugging setting at all.
 * `null` is the ONLY unsupported signal: `Settings.Global adb_wifi_enabled`
 * absent means this phone has no Wireless debugging setting (Android
 * <11 / EMUI / many OEMs). `false` means the setting exists but is off —
 * supported and actionable, and still blocks readiness.
 */
fun wirelessDebuggingSupported(checks: PhoneChecks): Boolean =
    checks.wirelessDebugging != null

/** Steps that only exist when Wireless debugging itself exists. */
fun isWirelessDependentStep(kind: PhoneStepKind): Boolean =
    kind == PhoneStepKind.WirelessDebugging ||
        kind == PhoneStepKind.PairingCode ||
        kind == PhoneStepKind.Connect

/**
 * Whether [kind] is required on this phone. When Wireless debugging is
 * unsupported, WirelessDebugging/PairingCode/Connect are NOT_REQUIRED
 * (informational / skipped-by-platform, never current/actionable); every
 * other step stays required. Pure.
 */
fun stepRequired(kind: PhoneStepKind, checks: PhoneChecks): Boolean =
    wirelessDebuggingSupported(checks) || !isWirelessDependentStep(kind)

/** True when [kind] is skipped-by-platform on this phone (see [stepRequired]). Pure. */
fun isStepNotRequired(kind: PhoneStepKind, checks: PhoneChecks): Boolean =
    !stepRequired(kind, checks)

/**
 * Platform explanation shown for a NOT_REQUIRED wireless step. Pure.
 * No step tick is ever faked from this — it only explains the skip.
 */
fun notRequiredExplanation(kind: PhoneStepKind): String = when (kind) {
    PhoneStepKind.WirelessDebugging ->
        "This phone has no Wireless debugging setting (Android 10 and older). " +
            "Shiina falls back to USB debugging + accessibility, or chat-only without either for now."
    PhoneStepKind.PairingCode ->
        "Pairing by code only exists in Wireless debugging, which this phone doesn't have. " +
            "Use the USB start commands from a computer instead."
    PhoneStepKind.Connect ->
        "Automatic connect only exists in Wireless debugging, which this phone doesn't have. " +
            "Shiina stays reachable over USB debugging."
    else -> ""
}

/** [PHONE_STEPS] filtered to the steps this phone actually requires. Pure. */
fun requiredPhoneSteps(checks: PhoneChecks): List<PhoneStepSpec> =
    PHONE_STEPS.filter { stepRequired(it.kind, checks) }

/**
 * Switch-backed required steps: the first four steps on a phone WITH
 * Wireless debugging, the first three on a phone without it (filter by
 * required-ness — never a hard-coded `take(4)`). Pure.
 */
fun requiredSwitchSteps(checks: PhoneChecks): List<PhoneStepSpec> =
    requiredPhoneSteps(checks).filter { stepTick(it.kind, checks) != null }

/** Every required switch-backed step reads on. Pure. */
fun allRequiredSwitchesOn(checks: PhoneChecks): Boolean =
    requiredSwitchSteps(checks).all { stepTick(it.kind, checks) == true }

/**
 * Wizard finished signal: ready ([phoneReady] — accessibility on, and
 * wireless on *or absent*) AND every supported switch step on. Pairing/
 * Connect have no live switch, so they never gate or fake this. Pure.
 */
fun wizardFinished(checks: PhoneChecks): Boolean =
    phoneReady(checks.accessibility, checks.wirelessDebugging) && allRequiredSwitchesOn(checks)

/**
 * First actionable step index: the first unticked, unskipped required switch
 * step (falling back to the first unticked, unskipped required step). Never
 * lands on a NOT_REQUIRED step when Wireless debugging is unsupported.
 * Pure; the wizard's `revisit` override is layered on top in the UI.
 */
fun naturalCurrentStepIndex(checks: PhoneChecks, skipped: Set<PhoneStepKind> = emptySet()): Int? =
    PHONE_STEPS.indices.firstOrNull { idx ->
        val spec = PHONE_STEPS[idx]
        stepRequired(spec.kind, checks) && spec.kind !in skipped &&
            stepTick(spec.kind, checks) != null && stepTick(spec.kind, checks) != true
    } ?: PHONE_STEPS.indices.firstOrNull { idx ->
        val spec = PHONE_STEPS[idx]
        stepRequired(spec.kind, checks) && spec.kind !in skipped &&
            stepTick(spec.kind, checks) != true
    }

/** P96: the last pairing/connect port the user entered, persisted in SharedPreferences. */
object PhoneSetupPorts {
    private const val PREFS = "shiina_phone_setup"
    private const val KEY_LAST_PORT = "last_port"
    private const val KEY_LAST_CONNECT_PORT = "last_connect_port"

    fun lastPairingPort(context: Context): Int? =
        prefs(context).getInt(KEY_LAST_PORT, 0).takeIf { it in 1..65535 }

    fun savePairingPort(context: Context, port: Int) {
        prefs(context).edit().putInt(KEY_LAST_PORT, port).apply()
    }

    fun lastConnectPort(context: Context): Int? =
        prefs(context).getInt(KEY_LAST_CONNECT_PORT, 0).takeIf { it in 1..65535 }

    fun saveConnectPort(context: Context, port: Int) {
        prefs(context).edit().putInt(KEY_LAST_CONNECT_PORT, port).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

private fun openSettings(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent) }
        .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) } }
}

@Composable
private fun StepBadge(state: StepMarkUi, index: Int) {
    val c = LocalShiinaColors.current
    when (state) {
        StepMarkUi.Done -> Box(Modifier.size(24.dp).clip(CircleShape).background(c.okSoft), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Check, contentDescription = null, tint = c.ok, modifier = Modifier.size(14.dp))
        }
        StepMarkUi.Skipped -> Box(Modifier.size(24.dp).clip(CircleShape).background(c.fill), contentAlignment = Alignment.Center) {
            Text("–", style = ShiinaType.Caption, color = c.ink3)
        }
        StepMarkUi.Current -> Box(Modifier.size(24.dp).clip(CircleShape).background(c.accent), contentAlignment = Alignment.Center) {
            Text("${index + 1}", style = ShiinaType.Caption.copy(fontWeight = FontWeight.Bold), color = c.onAccent)
        }
        StepMarkUi.Todo -> Box(Modifier.size(24.dp).clip(CircleShape).background(c.fill), contentAlignment = Alignment.Center) {
            Text("${index + 1}", style = ShiinaType.Caption, color = c.ink3)
        }
    }
}

enum class StepMarkUi { Done, Skipped, Current, Todo }

/**
 * The real phone-setup wizard (A21/P93). Recomputed from polled device checks
 * on every pass: steps self-tick, the current step is the first unticked
 * required switch step (or the pairing step once every required switch is
 * on), tapping a ticked
 * step jumps back to redo it, and [state]'s `phoneReady` is derived from
 * [phoneReadyNow] — never from local stepping (A22).
 *
 * @param onPair Pairing entry point owned by the host (core `AdbPairing` needs
 *   an Android TLS exporter + identity store the app does not wire yet, so the
 *   default honest state is shown; see [PairingStep]).
 * @param onConnect Connect entry point owned by the host; same honest state.
 */
@Composable
fun PhoneSetupWizard(
    state: SettingsState,
    onBack: () -> Unit,
    onNotNow: () -> Unit,
    onDone: () -> Unit,
    onPair: ((port: Int, code: String) -> Result<Unit>)? = null,
    onConnect: ((port: Int) -> Result<Unit>)? = null,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val checks = rememberPhoneChecks()
    val ready = phoneReadyNow(context)

    // A22: phoneReady mirrors the device, updated on every poll/resume pass.
    LaunchedEffect(ready) { state.phoneReady = ready }

    var revisit by remember { mutableStateOf<Int?>(null) }
    var skipped by remember { mutableStateOf<Set<PhoneStepKind>>(emptySet()) }
    var showTrouble by remember { mutableStateOf(false) }
    var lastError by remember { mutableStateOf<String?>(null) }

    fun isTicked(idx: Int): Boolean = stepTick(PHONE_STEPS[idx].kind, checks) == true
    fun isSkipped(idx: Int): Boolean = PHONE_STEPS[idx].kind in skipped
    fun isNotRequired(idx: Int): Boolean = isStepNotRequired(PHONE_STEPS[idx].kind, checks)

    // currentIdx never lands on WirelessDebugging/PairingCode/Connect when
    // Wireless debugging is unsupported (those steps are NOT_REQUIRED).
    val naturalCurrent = naturalCurrentStepIndex(checks, skipped)
    val currentIdx = (revisit?.takeIf { idx -> !isNotRequired(idx) } ?: naturalCurrent)
        ?: PHONE_STEPS.indices.lastOrNull { !isNotRequired(it) } ?: PHONE_STEPS.lastIndex
    // finished = ready && all SUPPORTED switch steps on (filtered by
    // required-ness, not take(4)). Pairing/Connect have no live switch, so
    // they never gate or fake this.
    val finished = wizardFinished(checks)

    if (showTrouble) {
        TroubleshootingSheet(state = state, checks = checks, lastError = lastError, onClose = { showTrouble = false })
    }

    Column(
        modifier = Modifier.padding(horizontal = 16.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Phone control", style = ShiinaType.Title, color = c.ink, modifier = Modifier.weight(1f))
            Text("Not now", style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.clickable { onNotNow() }.padding(8.dp))
            Text("Back", style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.clickable { onBack() }.padding(8.dp))
        }

        if (finished) {
            Surface(color = c.surface, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Column(Modifier.padding(20.dp)) {
                    Text("Phone control is ready", style = ShiinaType.Title, color = c.ink)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        if (!wirelessDebuggingSupported(checks)) {
                            "Shiina can now use apps for you via USB debugging + accessibility. " +
                                "This phone has no Wireless debugging, so pairing/connect are skipped — chat works either way."
                        } else {
                            "Shiina can now use apps for you."
                        },
                        style = ShiinaType.Body, color = c.ink2,
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            ProgressDots(current = 2, total = 4)
            Spacer(Modifier.height(12.dp))
            ShiinaButton("Start using Shiina", onDone)
            Spacer(Modifier.height(24.dp))
            return@Column
        }

        GroupLabel("Step ${currentIdx + 1} of ${PHONE_STEPS.size}")
        Surface(color = c.surface, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
            Column {
                PHONE_STEPS.forEachIndexed { idx, step ->
                    val notRequired = isNotRequired(idx)
                    val ticked = isTicked(idx) && !notRequired
                    val skippedStep = isSkipped(idx)
                    // P93 redo: a ticked step tapped to redo it becomes current
                    // again (revisit == idx) so its action block re-opens. The
                    // natural current step is the first unticked one, so this
                    // changes nothing until the user jumps back to a ticked step.
                    val isCurrent = idx == currentIdx && !skippedStep && !notRequired
                    val mark = when {
                        notRequired -> StepMarkUi.Skipped
                        isCurrent -> StepMarkUi.Current
                        ticked -> StepMarkUi.Done
                        skippedStep -> StepMarkUi.Skipped
                        else -> StepMarkUi.Todo
                    }
                    if (idx > 0) Box(Modifier.fillMaxWidth().padding(start = 56.dp).height(0.5.dp).background(c.hair))
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().then(
                                if (ticked) Modifier.clickable { revisit = idx } else Modifier,
                            ),
                        ) {
                            StepBadge(mark, idx)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                if (notRequired) "${step.title} — not on this phone" else step.title,
                                style = ShiinaType.Body.copy(fontWeight = if (isCurrent) FontWeight.Medium else FontWeight.Normal),
                                color = if (isCurrent || ticked) c.ink else c.ink3,
                                modifier = Modifier.weight(1f),
                            )
                            if (ticked) Text("On", style = ShiinaType.Caption, color = c.ink3)
                            if (notRequired) Text("Not required", style = ShiinaType.Caption, color = c.ink3)
                            if (skippedStep && !notRequired) Text("Skipped", style = ShiinaType.Caption, color = c.ink3)
                        }
                        if (notRequired) {
                            Spacer(Modifier.height(6.dp))
                            Text(notRequiredExplanation(step.kind), style = ShiinaType.Caption, color = c.ink2)
                        }
                        if (isCurrent) {
                            Spacer(Modifier.height(10.dp))
                            Text(step.explanation, style = ShiinaType.Caption, color = c.ink2)
                            when (step.kind) {
                                PhoneStepKind.PairingCode -> {
                                    Spacer(Modifier.height(12.dp))
                                    PairingStep(
                                        onPair = onPair,
                                        onResult = { ok, msg -> if (!ok) lastError = msg },
                                    )
                                }
                                PhoneStepKind.Connect -> {
                                    Spacer(Modifier.height(12.dp))
                                    ConnectStep(
                                        onConnect = onConnect,
                                        onResult = { ok, msg -> if (!ok) lastError = msg },
                                    )
                                }
                                else -> {
                                    Spacer(Modifier.height(12.dp))
                                    ShiinaButton(step.actionLabel, {
                                        when (step.kind) {
                                            PhoneStepKind.DeveloperOptions -> openSettings(context, Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
                                            PhoneStepKind.UsbDebugging, PhoneStepKind.WirelessDebugging -> openSettings(context, developerOptionsIntent(context))
                                            PhoneStepKind.Accessibility -> openSettings(context, DeviceAccess.accessibilitySettingsIntent())
                                            else -> Unit
                                        }
                                    })
                                }
                            }
                            // Cause-guessing (A21): the likely earlier broken step, with a way back.
                            val suspect = suspectStep(step.kind, checks)
                            if (suspect != null) {
                                Spacer(Modifier.height(8.dp))
                                val suspectIdx = PHONE_STEPS.indexOfFirst { it.kind == suspect }
                                Text(
                                    "This usually means an earlier step is off. Back to ${PHONE_STEPS[suspectIdx].title.lowercase()}",
                                    style = ShiinaType.Caption, color = c.warn,
                                    modifier = Modifier.fillMaxWidth().clickable { revisit = suspectIdx }.padding(8.dp),
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "It's on, next", style = ShiinaType.Caption, color = c.ink2,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    // Escape hatch only: the tick itself still comes from the
                                    // polled device value, so this just moves the highlight
                                    // to the next required step without claiming the switch is on.
                                    val next = PHONE_STEPS.indices.firstOrNull {
                                        it > idx && !isTicked(it) && !isNotRequired(it)
                                    }
                                    revisit = next ?: idx
                                }.padding(8.dp),
                            )
                            if (step.kind == PhoneStepKind.Accessibility || step.kind == PhoneStepKind.PairingCode) {
                                Text(
                                    "Skip this step", style = ShiinaType.Caption, color = c.ink2,
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        skipped = skipped + step.kind
                                        revisit = null
                                    }.padding(8.dp),
                                )
                            }
                            Text(
                                "Having trouble?", style = ShiinaType.Caption, color = c.accent,
                                modifier = Modifier.fillMaxWidth().clickable { showTrouble = true }.padding(8.dp),
                            )
                            if (lastError != null) {
                                Spacer(Modifier.height(4.dp))
                                Text(lastError!!, style = ShiinaType.Caption, color = c.bad, modifier = Modifier.padding(8.dp))
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        ProgressDots(current = 2, total = 4)
        Spacer(Modifier.height(12.dp))
        Text(
            "Not now", style = ShiinaType.Body, color = c.ink2,
            modifier = Modifier.align(Alignment.CenterHorizontally).clickable { onNotNow() }.padding(10.dp),
        )
        Spacer(Modifier.height(24.dp))
    }
}

/**
 * Most likely earlier step behind a failing step (cause-guessing, A21).
 * When Wireless debugging is unsupported there is no WirelessDebugging to
 * blame, so Pairing/Connect (and Wireless itself) return null rather than
 * blaming a setting this phone does not have.
 */
private fun suspectStep(kind: PhoneStepKind, checks: PhoneChecks): PhoneStepKind? {
    if (!wirelessDebuggingSupported(checks) && isWirelessDependentStep(kind)) return null
    return when (kind) {
        PhoneStepKind.UsbDebugging -> if (!checks.developerOptions) PhoneStepKind.DeveloperOptions else null
        PhoneStepKind.WirelessDebugging -> if (!checks.developerOptions) PhoneStepKind.DeveloperOptions else null
        PhoneStepKind.PairingCode -> when {
            !checks.developerOptions -> PhoneStepKind.DeveloperOptions
            checks.wirelessDebugging != true -> PhoneStepKind.WirelessDebugging
            else -> null
        }
        PhoneStepKind.Connect -> when {
            !checks.developerOptions -> PhoneStepKind.DeveloperOptions
            checks.wirelessDebugging != true -> PhoneStepKind.WirelessDebugging
            else -> null
        }
        else -> null
    }
}

/** Paste-tolerant 6-digit pairing code: keep digits only, cap at 6. Pure. */
fun normalizePairingCode(raw: String): String = raw.filter { it.isDigit() }.take(6)

/**
 * Pairing step (P93/P95/P96). Core `:core` HAS the pairing protocol
 * (`AdbPairing.pair` + `AdbTls` + `AdbIdentitySource`), but the app has no
 * Android glue for it yet (no `SSLSockets.exportKeyingMaterial` exporter, no
 * key store) — and no helper process. So when the host provides no [onPair],
 * this step shows the pairing-code entry (6 digits, paste tolerant) plus the
 * honest manual path, and never fakes a tick.
 */
@Composable
private fun PairingStep(
    onPair: ((port: Int, code: String) -> Result<Unit>)?,
    onResult: (Boolean, String?) -> Unit,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var code by remember { mutableStateOf("") }
    var portText by remember(context) { mutableStateOf(PhoneSetupPorts.lastPairingPort(context)?.toString().orEmpty()) }
    var message by remember { mutableStateOf<String?>(null) }

    Column {
        Text("Port (from “Pair device with pairing code”)", style = ShiinaType.Caption, color = c.ink2)
        Spacer(Modifier.height(6.dp))
        androidx.compose.foundation.text.BasicTextField(
            value = portText,
            onValueChange = { portText = it.filter { ch -> ch.isDigit() }.take(5) },
            singleLine = true,
            textStyle = ShiinaType.Body.copy(color = c.ink),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
            decorationBox = { inner ->
                Box {
                    if (portText.isEmpty()) Text("e.g. 37123", style = ShiinaType.Body, color = c.ink3)
                    inner()
                }
            },
        )
        Spacer(Modifier.height(10.dp))
        Text("Pairing code", style = ShiinaType.Caption, color = c.ink2)
        Spacer(Modifier.height(6.dp))
        androidx.compose.foundation.text.BasicTextField(
            value = code,
            onValueChange = { code = normalizePairingCode(it) },
            singleLine = true,
            textStyle = ShiinaType.Body.copy(color = c.ink),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
            decorationBox = { inner ->
                Box {
                    if (code.isEmpty()) Text("6 digits", style = ShiinaType.Body, color = c.ink3)
                    inner()
                }
            },
        )
        Spacer(Modifier.height(12.dp))
        ShiinaButton("Pair", {
            val port = portText.toIntOrNull()
            when {
                port == null || port !in 1..65535 -> message = "Enter the pairing port shown on the pairing screen."
                code.length != 6 -> message = "Enter all 6 digits of the pairing code."
                onPair == null -> {
                    // No host pairing wired (no Android exporter/identity store
                    // in :app yet): say so honestly instead of pretending.
                    message = "Pairing needs the built-in helper, which isn't wired into this build yet. " +
                        "Manual path: open Wireless debugging › Pair device with pairing code, then pair from a computer with `adb pair <this phone>:<port> <code>`."
                }
                else -> {
                    PhoneSetupPorts.savePairingPort(context, port)
                    onPair(port, code).fold(
                        onSuccess = { message = null; onResult(true, null) },
                        onFailure = { e ->
                            val m = e.message ?: "Pairing failed."
                            message = m
                            onResult(false, m)
                        },
                    )
                }
            }
        })
        if (message != null) {
            Spacer(Modifier.height(8.dp))
            Text(message!!, style = ShiinaType.Caption, color = c.bad)
        }
    }
}

/** Connect step (P96): manual connect-port entry, persisted as the last port. */
@Composable
private fun ConnectStep(
    onConnect: ((port: Int) -> Result<Unit>)?,
    onResult: (Boolean, String?) -> Unit,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var portText by remember(context) { mutableStateOf(PhoneSetupPorts.lastConnectPort(context)?.toString().orEmpty()) }
    var message by remember { mutableStateOf<String?>(null) }

    Column {
        Text("Connect port (from Wireless debugging)", style = ShiinaType.Caption, color = c.ink2)
        Spacer(Modifier.height(6.dp))
        androidx.compose.foundation.text.BasicTextField(
            value = portText,
            onValueChange = { portText = it.filter { ch -> ch.isDigit() }.take(5) },
            singleLine = true,
            textStyle = ShiinaType.Body.copy(color = c.ink),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
            decorationBox = { inner ->
                Box {
                    if (portText.isEmpty()) Text("e.g. 41555", style = ShiinaType.Body, color = c.ink3)
                    inner()
                }
            },
        )
        Spacer(Modifier.height(12.dp))
        ShiinaButton("Connect", {
            val port = portText.toIntOrNull()
            when {
                port == null || port !in 1..65535 -> message = "Enter the wireless-debugging port shown in Developer options."
                onConnect == null -> {
                    message = "Connecting needs the built-in helper, which isn't wired into this build yet. " +
                        "Manual path: run `adb connect <this phone>:$port` from a computer."
                }
                else -> {
                    PhoneSetupPorts.saveConnectPort(context, port)
                    onConnect(port).fold(
                        onSuccess = { message = null; onResult(true, null) },
                        onFailure = { e ->
                            val m = e.message ?: "Connect failed."
                            message = m
                            onResult(false, m)
                        },
                    )
                }
            }
        })
        if (message != null) {
            Spacer(Modifier.height(8.dp))
            Text(message!!, style = ShiinaType.Caption, color = c.bad)
        }
    }
}

// ---------------------------------------------------------------------------
// P97: USB start card. The adb commands are real, copyable text; executing
// them is not this page's job.
// ---------------------------------------------------------------------------

/** The commands a computer runs to start Shiina's helper over USB. Pure. */
fun usbStartCommands(): String = """
    adb devices
    adb tcpip 5555
    adb connect <this-phone-ip>:5555
""".trimIndent()

fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

@Composable
fun UsbStartCard() {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    GroupLabel("Start from a computer (USB)")
    GroupCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(usbStartCommands(), style = ShiinaType.Caption, color = c.ink)
            Spacer(Modifier.height(10.dp))
            ShiinaButton("Copy commands", { copyToClipboard(context, "adb commands", usbStartCommands()) }, large = false)
            Spacer(Modifier.height(6.dp))
            Text(
                "On a computer, run these with the phone connected by cable. Shiina does not run them itself.",
                style = ShiinaType.Hint, color = c.ink3,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// A23: troubleshooting sheet. Each symptom row names the concrete fix and
// opens the system page for it; Copy diagnostics gathers step states, the
// last error and device facts (no keys, no secrets).
// ---------------------------------------------------------------------------

data class TroubleSymptom(val title: String, val fix: String, val actionLabel: String, val intent: (Context) -> Intent)

fun troubleSymptoms(checks: PhoneChecks): List<TroubleSymptom> = listOf(
    TroubleSymptom(
        "Developer options hidden",
        "In Settings › About phone, tap “Build number” 7 times. It appears under Settings › System › Developer options.",
        "Open About phone",
    ) { Intent(Settings.ACTION_DEVICE_INFO_SETTINGS) },
    TroubleSymptom(
        "Pairing code expired",
        "Codes last about a minute. Reopen “Pair device with pairing code” in Wireless debugging for a fresh code and port.",
        "Open Developer options",
    ) { developerOptionsIntent(it) },
    TroubleSymptom(
        "Port not found",
        "Make sure Wireless debugging is on and the pairing dialog is still open, then re-enter the port from that screen. The port changes every time.",
        "Open Developer options",
    ) { developerOptionsIntent(it) },
    TroubleSymptom(
        "Helper stopped",
        "Shiina's helper runs on this phone. If it stopped, redo the Connect step; or start it from a computer with the USB commands below.",
        "Open Developer options",
    ) { developerOptionsIntent(it) },
    TroubleSymptom(
        "Restricted setting",
        "Some phones block accessibility for sideloaded apps. Allow “restricted settings” for Shiina in Settings › Apps › Shiina, then turn accessibility on again.",
        "Open app info",
    ) { ctx -> appInfoIntent(ctx) },
)

fun appInfoIntent(context: Context): Intent =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(android.net.Uri.parse("package:${context.packageName}"))

@Composable
fun TroubleshootingSheet(state: SettingsState, checks: PhoneChecks, lastError: String?, onClose: () -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose) {
        Surface(color = c.surface, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Having trouble?", style = ShiinaType.Title, color = c.ink, modifier = Modifier.weight(1f))
                    Icon(Icons.Filled.Close, contentDescription = "Close", tint = c.ink2, modifier = Modifier.size(22.dp).clickable { onClose() })
                }
                Spacer(Modifier.height(12.dp))
                troubleSymptoms(checks).forEach { s ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Text(s.title, style = ShiinaType.Body.copy(fontWeight = FontWeight.Medium), color = c.ink)
                        Spacer(Modifier.height(2.dp))
                        Text(s.fix, style = ShiinaType.Caption, color = c.ink2)
                        Spacer(Modifier.height(6.dp))
                        Box(
                            Modifier.clip(RoundedCornerShape(10.dp)).background(c.fill)
                                .clickable { openSettings(context, s.intent(context)) }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(s.actionLabel, style = ShiinaType.Caption.copy(fontWeight = FontWeight.Medium), color = c.ink)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                ShiinaButton("Copy diagnostics", {
                    copyToClipboard(context, "Shiina diagnostics", diagnosticsText(context, state, checks, lastError))
                }, large = false)
                Spacer(Modifier.height(8.dp))
                Text("Diagnostics include the app version, phone model, step states and the last error. No keys.", style = ShiinaType.Hint, color = c.ink3)
            }
        }
    }
}

/** Copyable diagnostics for A23. Pure text assembly over live checks; no secrets. */
fun diagnosticsText(context: Context, state: SettingsState, checks: PhoneChecks, lastError: String?): String {
    // M33: one identity read for manufacturer/model/release/SDK instead of four Build reads here.
    val identity = DeviceProfiles.identity
    val model = identity.modelName.ifBlank { "unknown" }
    return buildString {
        appendLine("Shiina ${BuildConfig.VERSION_NAME} (${BuildConfig.GIT_HASH})")
        appendLine("Phone: $model · Android ${identity.androidRelease} (API ${identity.sdk})")
        appendLine("phoneReady: ${state.phoneReady}")
        PHONE_STEPS.forEach { step ->
            val tick = stepTick(step.kind, checks)
            appendLine("${step.title}: ${tick?.let { if (it) "on" else "off" } ?: "no live check"}")
        }
        appendLine("Last pairing port: ${PhoneSetupPorts.lastPairingPort(context) ?: "none"}")
        appendLine("Last connect port: ${PhoneSetupPorts.lastConnectPort(context) ?: "none"}")
        appendLine("Last error: ${lastError ?: "none"}")
    }.trim()
}

// ---------------------------------------------------------------------------
// P103: PhoneControlSection — embeddable live phone-control rows for the
// Settings Phone control page (SettingsScreens.kt is another agent's file;
// embed this section there). All values come from DeviceAccess, live.
// P104: ScreenOffSetupRows + AppPace/AppAccess entry rows (navigation only).
// ---------------------------------------------------------------------------

@Composable
fun PhoneControlSection(
    state: SettingsState,
    onOpenSetup: () -> Unit,
    onOpenWireless: () -> Unit = onOpenSetup,
    onOpenAccessibility: (() -> Unit)? = null,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val checks = rememberPhoneChecks()
    var skipAds by remember(context) { mutableStateOf(SettingsPrefs.getSkipSplashAds(context)) }

    Surface(color = c.surface, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(if (state.phoneReady) c.ok else c.warnSolid))
                Spacer(Modifier.width(10.dp))
                Text(if (state.phoneReady) "Shiina can use this phone" else "Shiina can't use this phone yet", style = ShiinaType.BodyStrong, color = c.ink)
            }
            Spacer(Modifier.height(6.dp))
            Text(if (state.phoneReady) "Connected" else "Finish setup to let Shiina operate this phone.", style = ShiinaType.Caption, color = c.ink3)
            if (!state.phoneReady) {
                Spacer(Modifier.height(10.dp))
                Box(Modifier.clip(RoundedCornerShape(10.dp)).background(c.fill).clickable { onOpenSetup() }.padding(horizontal = 14.dp, vertical = 8.dp)) {
                    Text("Open setup", style = ShiinaType.Caption.copy(fontWeight = FontWeight.Medium), color = c.ink)
                }
            }
        }
    }
    GroupCard {
        ListRow(
            "Accessibility service",
            value = if (checks.accessibility) "On" else "Off",
            valueTone = if (checks.accessibility) ValueTone.Ok else ValueTone.Warn,
            first = true,
        ) {
            if (onOpenAccessibility != null) onOpenAccessibility()
            else openSettings(context, DeviceAccess.accessibilitySettingsIntent())
        }
        ListRow(
            "Wireless debugging",
            value = when (checks.wirelessDebugging) {
                true -> "On"; false -> "Off"; null -> "Not on this phone"
            },
            valueTone = when (checks.wirelessDebugging) {
                true -> ValueTone.Ok; false -> ValueTone.Warn; null -> ValueTone.Plain
            },
        ) { if (wirelessDebuggingSupported(checks)) onOpenWireless() }
        ListRow(
            "Display over other apps",
            value = if (checks.overlay) "On" else "Off",
            valueTone = if (checks.overlay) ValueTone.Ok else ValueTone.Warn,
        ) { openSettings(context, DeviceAccess.overlaySettingsIntent(context)) }
        ListRow(
            "Unrestricted battery",
            value = if (checks.batteryUnrestricted) "On" else "Off",
            valueTone = if (checks.batteryUnrestricted) ValueTone.Ok else ValueTone.Warn,
        ) { openSettings(context, DeviceAccess.batteryOptimizationSettingsIntent(context)) }
        ListRow(
            "Notification access",
            value = if (checks.notificationAccess) "On" else "Off",
            valueTone = if (checks.notificationAccess) ValueTone.Ok else ValueTone.Warn,
        ) { openSettings(context, DeviceAccess.notificationAccessSettingsIntent()) }
    }
    GroupCard {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Skip splash ads", style = ShiinaType.Body, color = c.ink)
                Text("When you open an app yourself, Shiina taps Skip", style = ShiinaType.Caption, color = c.ink3)
            }
            ShiinaSwitch(skipAds, { skipAds = it; SettingsPrefs.setSkipSplashAds(context, it) })
        }
    }
}

/**
 * P104 readiness rows: screen-off / locked readiness from the live checks and
 * the persisted SettingsState, plus AppPace/AppAccess ENTRY rows only —
 * those pages belong to Settings; the host navigates via the callbacks.
 */
@Composable
fun ScreenOffSetupRows(
    state: SettingsState,
    onOpenAppPace: () -> Unit,
    onOpenAppAccess: () -> Unit,
) {
    val context = LocalContext.current
    val checks = rememberPhoneChecks()
    val lockedHint = if (state.phoneReady) "Ready" else "Finish phone setup first"
    GroupLabel("Screen off and locked")
    GroupCard {
        ListRow(
            "While the screen is off",
            subtitle = "Battery-unrestricted keeps Shiina's helper alive with the screen off.",
            value = if (checks.batteryUnrestricted) "Ready" else "Set battery",
            valueTone = if (checks.batteryUnrestricted) ValueTone.Ok else ValueTone.Warn,
            first = true,
        ) { openSettings(context, DeviceAccess.batteryOptimizationSettingsIntent(context)) }
        ListRow(
            "On the lock screen",
            subtitle = "Accessibility lets Shiina work while the phone is locked.",
            value = if (checks.accessibility) "Ready" else "Turn on",
            valueTone = if (checks.accessibility) ValueTone.Ok else ValueTone.Warn,
        ) { openSettings(context, DeviceAccess.accessibilitySettingsIntent()) }
        ListRow(
            "Operating pace",
            subtitle = "How fast Shiina taps and types. Screen-off work uses Careful by default.",
            value = state.operatingPace,
        ) { onOpenAppPace() }
        ListRow(
            "App access",
            subtitle = lockedHint,
            value = null,
        ) { onOpenAppAccess() }
    }
}
