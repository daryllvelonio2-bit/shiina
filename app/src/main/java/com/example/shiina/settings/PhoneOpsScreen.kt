package com.example.shiina.settings

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.device.UnlockSwitch
import com.example.shiina.setup.PhoneControlSection
import com.example.shiina.setup.rememberPhoneChecks
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * P103 — `PhoneOpsScreen`: phone-operation config on one page (pace, skip
 * splash ads, auto-unlock credential, screen-off group, recovery), with the
 * `AppPace` (global pace + per-app overrides) page one tap away. Permission
 * switches (app/folder access, battery, accessibility, …) live only on the
 * Permissions page. Every row reads real device/persisted state:
 *
 * - connection/access rows come from the setup flow's live checks
 *   ([PhoneControlSection]);
 * - pace/skip-ads/wake/recovery/unlock read and write [SettingsPrefs] /
 *   [PhoneOpsPrefs] (the unlock credential is stored sealed, never shown);
 * - app access writes [PhoneOpsPrefs] blocked/share-allowed sets, which
 *   [AppAccessStore.policy] feeds to core's `ScreenPort.appAccess`;
 * - per-app pace writes [PhoneOpsPrefs] overrides, applied by
 *   [AppPaceStore.plan] when a run starts;
 * - screen-off readiness reads live Keyguard/PowerManager state
 *   ([ScreenOffChecker.read]) plus battery/accessibility from the checks.
 *
 * [onOpenSetup] / [onOpenAppPace] are the host's navigation hooks (setup
 * wizard / pace page); this file owns no navigation of its own.
 */
@Composable
fun PhoneOpsScreen(
    state: SettingsState,
    onBack: () -> Unit,
    onOpenSetup: () -> Unit,
    onOpenAppPace: () -> Unit,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var pace by remember(context) { mutableStateOf(SettingsPrefs.getOperatingPace(context)) }
    var skipAds by remember(context) { mutableStateOf(SettingsPrefs.getSkipSplashAds(context)) }
    var wake by remember(context) { mutableStateOf(UnlockSwitch.enabled(context)) }
    var recovery by remember(context) { mutableStateOf(PhoneOpsPrefs.getRecoveryMode(context)) }
    var launchDest by remember(context) { mutableStateOf(PhoneOpsPrefs.getLaunchDestination(context)) }
    var unlocking by remember { mutableStateOf(false) }
    var unlockDraft by remember { mutableStateOf("") }
    var unlockKind by remember { mutableStateOf("pin") }
    val readiness = remember(context) { ScreenOffChecker.read(context) }
    val checks = rememberPhoneChecks()

    PlainPage(title = "Phone operations", onBack = onBack) {
        // Live connection/access state (setup flow's own section).
        PhoneControlSection(state = state, onOpenSetup = onOpenSetup)

        GroupLabel("Launch destination")
        GroupCard {
            RadioRow("Agent screen", "Apps open on Shiina's virtual screen; you don't see them on your phone. Asked once before the first open.", selected = launchDest == "agent", plain = true) {
                launchDest = "agent"
                PhoneOpsPrefs.setLaunchDestination(context, "agent")
            }
            RadioRow("Main screen", "Apps open on your phone's real screen, in front of you.", selected = launchDest == "main") {
                launchDest = "main"
                PhoneOpsPrefs.setLaunchDestination(context, "main")
            }
            ListRow(
                "Ask again next time",
                subtitle = "Clears the remembered choice; Shiina asks before the next app open.",
                value = if (launchDest == null) "Not set" else "Remembered",
                first = false,
            ) {
                launchDest = null
                PhoneOpsPrefs.setLaunchDestination(context, null)
            }
        }

        GroupLabel("Operating pace")
        GroupCard {
            PhoneOpsPrefs.PACE_LABELS.forEachIndexed { idx, label ->
                RadioRow(label, null, selected = pace == label, plain = idx == 0) {
                    pace = label
                    SettingsPrefs.setOperatingPace(context, label)
                    state.operatingPace = label
                }
            }
            ListRow(
                "Per-app pace",
                subtitle = "Overrides for individual apps; everything else follows the pace above.",
                value = "${PhoneOpsPrefs.getPaceOverrides(context).size} set",
                chevron = true,
            ) { onOpenAppPace() }
        }

        GroupCard {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Skip splash ads", style = ShiinaType.Body, color = c.ink)
                    Text(
                        "When you open an app yourself, Shiina taps Skip. Phone control must be on.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
                ShiinaSwitch(skipAds, {
                    skipAds = it
                    SettingsPrefs.setSkipSplashAds(context, it)
                })
            }
        }

        GroupLabel("Screen off and locked")
        GroupCard {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    // M29 — the one switch: "Screen wake and unlock" decides for Shiina itself,
                    // scheduled tasks, messaging channels, the computer path and web AIs alike.
                    Text("Screen wake and unlock", style = ShiinaType.Body, color = c.ink)
                    Text(
                        "When on, Shiina may wake this screen and unlock it with the credential stored " +
                            "on this phone — for its own tasks, scheduled tasks, messaging channels, " +
                            "the computer path and web AIs. Default on.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
                ShiinaSwitch(wake, {
                    wake = it
                    UnlockSwitch.setEnabled(context, it)
                })
            }
            ListRow(
                "Auto-unlock credential",
                subtitle = if (readiness.secure) {
                    "Used only to dismiss this phone's lock screen during a task. Stored sealed on this device."
                } else {
                    "This phone has no lock credential set, so there is nothing to store."
                },
                value = ScreenOffChecker.unlockLabel(readiness.secure, wake, readiness.unlockConfigured),
                valueTone = if (readiness.secure && wake && readiness.unlockConfigured) ValueTone.Ok else ValueTone.Plain,
                first = false,
            ) { if (readiness.secure) unlocking = true }
            ListRow(
                "While the screen is off",
                subtitle = "Battery-unrestricted keeps Shiina's helper alive with the screen off.",
                value = ScreenOffChecker.readinessLabel(checks.batteryUnrestricted, "Set battery"),
                valueTone = if (checks.batteryUnrestricted) ValueTone.Ok else ValueTone.Warn,
            ) {
                runCatching {
                    context.startActivity(DeviceAccess.batteryOptimizationSettingsIntent(context))
                }
            }
            ListRow(
                "On the lock screen",
                subtitle = "Accessibility lets Shiina work while the phone is locked.",
                value = ScreenOffChecker.readinessLabel(checks.accessibility, "Turn on"),
                valueTone = if (checks.accessibility) ValueTone.Ok else ValueTone.Warn,
            ) {
                runCatching { context.startActivity(DeviceAccess.accessibilitySettingsIntent()) }
            }
            ListRow(
                "Lock-screen security",
                subtitle = "Set or change the credential Shiina would use.",
                value = if (readiness.secure) "Set" else "Not set",
            ) {
                runCatching { context.startActivity(ScreenOffChecker.securitySettingsIntent()) }
            }
        }

        GroupLabel("Recovery")
        GroupCard {
            recoveryRowLabel(RecoveryMode.PAUSE_ASK).let { label ->
                RadioRow(label, "Pause the task and ask you when the screen cannot be handled.", selected = recovery == RecoveryMode.PAUSE_ASK, plain = true) {
                    recovery = RecoveryMode.PAUSE_ASK
                    PhoneOpsPrefs.setRecoveryMode(context, recovery)
                }
            }
            RadioRow(recoveryRowLabel(RecoveryMode.SKIP_BLOCKED), "Skip the blocked step and continue.", selected = recovery == RecoveryMode.SKIP_BLOCKED) {
                recovery = RecoveryMode.SKIP_BLOCKED
                PhoneOpsPrefs.setRecoveryMode(context, recovery)
            }
            RadioRow(recoveryRowLabel(RecoveryMode.ABORT_RUN), "Stop the run when the screen cannot be handled.", selected = recovery == RecoveryMode.ABORT_RUN) {
                recovery = RecoveryMode.ABORT_RUN
                PhoneOpsPrefs.setRecoveryMode(context, recovery)
            }
        }

        FooterNote("Pace, wake, unlock, recovery and app lists are saved on this device. The unlock credential is sealed with the device keystore and is never shown.")
    }

    if (unlocking) {
        AlertDialog(
            onDismissRequest = { unlocking = false; unlockDraft = "" },
            title = { Text("Auto-unlock credential", style = ShiinaType.Title, color = c.ink) },
            text = {
                Column {
                    Text(
                        "Stored sealed on this device; Shiina uses it only to dismiss the lock screen during a task you started. Leave blank and save to remove it.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                        listOf("pin" to "PIN", "password" to "Password").forEach { (kind, label) ->
                            Text(
                                label,
                                style = ShiinaType.Caption,
                                color = if (unlockKind == kind) c.accent else c.ink3,
                                modifier = Modifier
                                    .background(c.fill, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                            // Tap target is the text above; selection is set below via buttons.
                            TextButton(onClick = { unlockKind = kind }) {
                                Text(if (unlockKind == kind) "Selected" else "Use", color = c.accent)
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    BasicTextField(
                        value = unlockDraft,
                        onValueChange = { unlockDraft = it },
                        singleLine = true,
                        textStyle = ShiinaType.Body.copy(color = c.ink),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                            .background(c.fill, RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    PhoneOpsPrefs.setUnlockCredential(context, unlockKind, unlockDraft)
                    unlocking = false
                    unlockDraft = ""
                }) { Text("Save", color = c.accent) }
            },
            dismissButton = {
                Row {
                    if (readiness.unlockConfigured) {
                        TextButton(onClick = {
                            PhoneOpsPrefs.clearUnlockCredential(context)
                            unlocking = false
                            unlockDraft = ""
                        }) { Text("Remove", color = c.bad) }
                    }
                    TextButton(onClick = { unlocking = false; unlockDraft = "" }) {
                        Text("Cancel", color = c.ink2)
                    }
                }
            },
            containerColor = c.surface,
        )
    }
}

/** Pure row label for a recovery mode (also used by tests). */
fun recoveryRowLabel(mode: RecoveryMode): String = when (mode) {
    RecoveryMode.PAUSE_ASK -> "Pause and ask"
    RecoveryMode.SKIP_BLOCKED -> "Skip blocked step"
    RecoveryMode.ABORT_RUN -> "Stop the run"
}

/**
 * P104 — `AppAccessScreen`: block/allow list over the installed apps.
 * Blocked packages are refused by core's app-access policy on the next
 * screen operation ([AppAccessStore.policy]); the per-package share-allow
 * switch exempts a blocked app from the share-target check only.
 */
@Composable
fun AppAccessScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val apps = remember(context) { InstalledApps.list(context) }
    var blocked by remember(context) {
        mutableStateOf(PhoneOpsPrefs.getBlockedPackages(context))
    }
    var shareAllowed by remember(context) {
        mutableStateOf(PhoneOpsPrefs.getShareAllowedPackages(context))
    }
    var query by remember { mutableStateOf("") }
    val shown = apps.filter {
        query.isBlank() || it.label.contains(query, ignoreCase = true) || it.pkg.contains(query, ignoreCase = true)
    }

    PlainPage(title = "App access", onBack = onBack) {
        GroupLabel("Installed apps")
        GroupCard {
            if (apps.isEmpty()) {
                ListRow(
                    "No apps listed",
                    subtitle = "This phone reports no installed user apps.",
                    chevron = false, first = true,
                )
            } else {
                shown.take(200).forEachIndexed { idx, app ->
                    val isBlocked = app.pkg in blocked
                    ListRow(
                        title = app.label,
                        subtitle = app.pkg,
                        value = if (isBlocked) "Blocked" else "Allowed",
                        valueTone = if (isBlocked) ValueTone.Bad else ValueTone.Plain,
                        first = idx == 0,
                        chevron = false,
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (isBlocked) {
                                    Text(
                                        if (app.pkg in shareAllowed) "Share ok" else "No share",
                                        style = ShiinaType.Caption,
                                        color = LocalShiinaColors.current.ink3,
                                        modifier = Modifier.padding(end = 6.dp),
                                    )
                                }
                                ShiinaSwitch(!isBlocked, { allowed ->
                                    val nextBlocked = blocked.toMutableSet()
                                    if (allowed) nextBlocked -= app.pkg else nextBlocked += app.pkg
                                    blocked = nextBlocked
                                    PhoneOpsPrefs.setBlockedPackages(context, nextBlocked)
                                    if (allowed && app.pkg in shareAllowed) {
                                        val nextShare = shareAllowed - app.pkg
                                        shareAllowed = nextShare
                                        PhoneOpsPrefs.setShareAllowedPackages(context, nextShare)
                                    }
                                })
                            }
                        },
                    ) {
                        // Row tap toggles share-allow for blocked apps; the
                        // switch is the block toggle.
                        if (isBlocked) {
                            val nextShare = if (app.pkg in shareAllowed) {
                                shareAllowed - app.pkg
                            } else {
                                shareAllowed + app.pkg
                            }
                            shareAllowed = nextShare
                            PhoneOpsPrefs.setShareAllowedPackages(context, nextShare)
                        }
                    }
                }
            }
        }
        FooterNote("Blocked apps are refused on the next screen operation. Tapping a blocked app toggles whether it may receive shares.")
        Spacer(Modifier.height(8.dp))
        ShiinaButton("Done", onClick = onBack, large = false)
    }
}

/**
 * P104 — `AppPaceScreen`: global pace plus per-app overrides. The global
 * radio writes the same [SettingsPrefs] field as the pace page; each app
 * row cycles Standard → Careful → Slow → Follow global, persisted by
 * [PhoneOpsPrefs] and applied by [AppPaceStore.plan] at run start.
 */
@Composable
fun AppPaceScreen(state: SettingsState, onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val apps = remember(context) { InstalledApps.list(context) }
    var global by remember(context) { mutableStateOf(SettingsPrefs.getOperatingPace(context)) }
    var overrides by remember(context) {
        mutableStateOf(PhoneOpsPrefs.getPaceOverrides(context).associate { it.pkg to it.pace })
    }
    var query by remember { mutableStateOf("") }
    val shown = apps.filter {
        query.isBlank() || it.label.contains(query, ignoreCase = true) || it.pkg.contains(query, ignoreCase = true)
    }

    fun cycle(pkg: String) {
        val current = overrides[pkg]
        val next: String? = when (current) {
            null -> "Standard"
            "Standard" -> "Careful"
            "Careful" -> "Slow"
            else -> null // Slow -> follow global again
        }
        val updated = overrides.toMutableMap()
        if (next == null) updated -= pkg else updated[pkg] = next
        overrides = updated
        PhoneOpsPrefs.setAppPace(context, pkg, next)
    }

    PlainPage(title = "App pace", onBack = onBack) {
        GroupLabel("Global pace")
        GroupCard {
            PhoneOpsPrefs.PACE_LABELS.forEachIndexed { idx, label ->
                RadioRow(label, null, selected = global == label, plain = idx == 0) {
                    global = label
                    SettingsPrefs.setOperatingPace(context, label)
                    state.operatingPace = label
                }
            }
        }
        GroupLabel("Per app")
        GroupCard {
            if (apps.isEmpty()) {
                ListRow(
                    "No apps listed",
                    subtitle = "This phone reports no installed user apps.",
                    chevron = false, first = true,
                )
            } else {
                shown.take(200).forEachIndexed { idx, app ->
                    val own = overrides[app.pkg]
                    ListRow(
                        title = app.label,
                        subtitle = app.pkg,
                        value = own ?: "Follows global",
                        valueTone = if (own == null) ValueTone.Plain else ValueTone.Warn,
                        first = idx == 0,
                        chevron = false,
                    ) { cycle(app.pkg) }
                }
            }
        }
        Text(
            "Tap an app to cycle its pace: Standard → Careful → Slow → follows global. Changes apply to new runs.",
            style = ShiinaType.Caption, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        FooterNote("Saved on this device with the other phone-operation settings.")
    }
}
