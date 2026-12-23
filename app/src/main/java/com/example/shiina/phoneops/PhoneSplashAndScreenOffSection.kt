package com.example.shiina.phoneops

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.shiina.device.UnlockSwitch
import com.example.shiina.settings.DeviceAccess
import com.example.shiina.settings.PhoneOpsPrefs
import com.example.shiina.settings.ScreenOffChecker
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.settings2.SettingsFocusKey
import com.example.shiina.setup.rememberPhoneChecks
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.components.settingsFocus
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * Checklist #70 — the splash-skip + screen-off group moved out of the old
 * Phone operations page (`settings/PhoneOpsScreen.kt`) into Phone control
 * (#69), where phone control being on is already explained.
 *
 * This is plain column content (no `PlainPage`): the host scopes it under
 * its own page, so there is no nested page/scroll. It keeps every
 * behaviour of the old rows verbatim — same persisted fields, same
 * Save/Remove/Cancel confirmations — and owns no navigation of its own
 * (the battery / accessibility / security rows open system settings
 * directly, exactly as they did on the old page).
 *
 * The unlock-credential editor is the moved [UnlockCredentialDialog]; it
 * shows modal over the host page, never as a buried sub-flow.
 */
@Composable
fun PhoneSplashAndScreenOffSection(
    focusKey: String? = null,
    onFocusPosition: (Float) -> Unit = {},
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var skipAds by remember(context) { mutableStateOf(SettingsPrefs.getSkipSplashAds(context)) }
    var wake by remember(context) { mutableStateOf(UnlockSwitch.enabled(context)) }
    var unlocking by remember { mutableStateOf(false) }
    var unlockDraft by remember { mutableStateOf("") }
    var unlockKind by remember { mutableStateOf("pin") }
    var credentialSaved by remember { mutableStateOf(false) }
    val readiness = remember(context) { ScreenOffChecker.read(context) }
    val checks = rememberPhoneChecks()

    // Skip splash ads — same persisted field as the old PhoneOps row and the
    // Feature.SKIP_ADS toggle page (#93 alias, unchanged).
    GroupCard(
        modifier = Modifier.settingsFocus(SettingsFocusKey.SPLASH_SKIP, focusKey, onFocusPosition),
    ) {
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

    // Screen off and locked — wake switch, credential row, battery/lock-screen
    // readiness rows. Copy and persistence identical to the old page.
    // LOCK_SCREEN_TASKS anchors the wake row; LOCK_SCREEN_CREDENTIAL anchors
    // the credential row below (same hosts, both moved with this section).
    GroupLabel("Screen off and locked")
    GroupCard(
        modifier = Modifier.settingsFocus(SettingsFocusKey.LOCK_SCREEN_TASKS, focusKey, onFocusPosition),
    ) {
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
        Box(
            Modifier.settingsFocus(SettingsFocusKey.LOCK_SCREEN_CREDENTIAL, focusKey, onFocusPosition),
        ) {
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
        }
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

    if (unlocking) {
        UnlockCredentialDialog(
            secure = readiness.secure,
            unlockConfigured = readiness.unlockConfigured,
            kind = unlockKind,
            draft = unlockDraft,
            onKind = { unlockKind = it },
            onDraft = { unlockDraft = it },
            onDismiss = { unlocking = false; unlockDraft = "" },
            onSave = { kind, value ->
                PhoneOpsPrefs.setUnlockCredential(context, kind, value)
                unlocking = false
                unlockDraft = ""
                credentialSaved = true
            },
            onRemove = {
                PhoneOpsPrefs.clearUnlockCredential(context)
                unlocking = false
                unlockDraft = ""
                credentialSaved = true
            },
        )
    }

    // A saved/removed credential needs an honest confirmation line in place;
    // the row value itself recomposes from persisted state on re-entry.
    if (credentialSaved) {
        Text(
            "Saved on this device. The credential is sealed and never shown.",
            style = ShiinaType.Caption, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

/**
 * The auto-unlock credential editor, moved verbatim from the old PhoneOps
 * page: PIN/Password kind chips, one free-form field, and explicit
 * Save / Remove / Cancel — blank-and-Save removes, Remove appears only when
 * a credential is stored. Nothing is sealed or cleared on dismiss; the
 * callbacks are the only storage paths.
 */
@Composable
private fun UnlockCredentialDialog(
    secure: Boolean,
    unlockConfigured: Boolean,
    kind: String,
    draft: String,
    onKind: (String) -> Unit,
    onDraft: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
    onRemove: () -> Unit,
) {
    val c = LocalShiinaColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Auto-unlock credential", style = ShiinaType.Title, color = c.ink) },
        text = {
            Column {
                Text(
                    "Stored sealed on this device; Shiina uses it only to dismiss the lock screen during a task you started. Leave blank and save to remove it.",
                    style = ShiinaType.Caption, color = c.ink3,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("pin" to "PIN", "password" to "Password").forEach { (k, label) ->
                        Text(
                            label,
                            style = ShiinaType.Caption,
                            color = if (kind == k) c.accent else c.ink3,
                            modifier = Modifier
                                .background(c.fill, RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                        TextButton(onClick = { onKind(k) }) {
                            Text(if (kind == k) "Selected" else "Use", color = c.accent)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                // IMP-112: the lock credential is masked while typed.
                BasicTextField(
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                    value = draft,
                    onValueChange = onDraft,
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = if (kind == "pin") KeyboardType.NumberPassword else KeyboardType.Password,
                    ),
                    textStyle = ShiinaType.Body.copy(color = c.ink),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                        .background(c.fill, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                )
                if (!secure) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "This phone has no lock credential set, so there is nothing to store.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(kind, draft) }) { Text("Save", color = c.accent) }
        },
        dismissButton = {
            Row {
                if (unlockConfigured) {
                    TextButton(onClick = onRemove) { Text("Remove", color = c.bad) }
                }
                TextButton(onClick = onDismiss) { Text("Cancel", color = c.ink2) }
            }
        },
        containerColor = c.surface,
    )
}
