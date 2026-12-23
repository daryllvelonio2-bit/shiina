package com.example.shiina.phoneops

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.settings.InstalledApps
import com.example.shiina.settings.PhoneOpsPrefs
import com.example.shiina.settings.RecoveryMode
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.settings.SettingsState
import com.example.shiina.settings2.SettingsFocusKey
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.components.settingsFocus
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * Checklist #70/#72 — `PhoneOpsRoot`: the pace-only Phone operations page.
 *
 * Before: `settings/PhoneOpsScreen.kt` (`PhoneOpsScreen`) carried five jobs
 * on one scroll — connection/setup status, global pace radios, a Per-app
 * pace link, the Skip-splash switch, the whole Screen-off-and-locked group
 * (wake switch + credential editor + readiness rows), and Recovery radios.
 * The per-app list itself lived on a second page (`AppPaceScreen`, #72).
 *
 * After: this page is pace only — global radios plus the per-app section
 * inline (no `Route.AppPace` hop). Splash-skip and screen-off moved to
 * [PhoneSplashAndScreenOffSection] for Phone control (#69); connection
 * status stays on Phone control / the setup wizard. Recovery is NOT here:
 * it is the screen-off fallback ("when the screen cannot be handled"), so
 * its radios ride with the moved section's host page under Phone control.
 *
 * Every value still reads/writes the same persisted fields as before
 * ([SettingsPrefs] global pace, [PhoneOpsPrefs] per-app overrides) — this
 * is a presentation merge, not a data change. [onOpenAppPace] is kept as an
 * optional host hook for deep-link focus only; passing null leaves the
 * per-app section inline (the default).
 *
 * Deliberately untouched here: the old `settings/PhoneOpsScreen.kt` and
 * `AppPaceScreen` (settings-owner cleanup once the host swaps mounting),
 * and the Feature.PACE / Feature.SKIP_ADS alias pages (#79/#93), which keep
 * resolving to the same persisted values through their own hosts.
 */
@Composable
fun PhoneOpsRoot(
    state: SettingsState,
    onBack: () -> Unit,
    onOpenAppPace: (() -> Unit)? = null,
    focusKey: String? = null,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var pace by remember(context) { mutableStateOf(SettingsPrefs.getOperatingPace(context)) }
    val apps = remember(context) { InstalledApps.list(context) }
    var overrides by remember(context) {
        mutableStateOf(PhoneOpsPrefs.getPaceOverrides(context).associate { it.pkg to it.pace })
    }
    var query by remember { mutableStateOf("") }
    var focusY by remember { mutableStateOf<Float?>(null) }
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

    PlainPage(title = "Phone operations", onBack = onBack, focusKey = focusKey, focusTargetY = focusY) {
        GroupLabel("Operating pace")
        GroupCard(
            modifier = Modifier.settingsFocus(SettingsFocusKey.OPERATING_PACE, focusKey) { focusY = it },
        ) {
            PhoneOpsPrefs.PACE_LABELS.forEachIndexed { idx, label ->
                RadioRow(label, null, selected = pace == label, plain = true) {
                    pace = label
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
        if (onOpenAppPace != null) {
            ListRow(
                "Per-app pace",
                subtitle = "Overrides for individual apps; everything else follows the pace above.",
                value = "${PhoneOpsPrefs.getPaceOverrides(context).size} set",
                chevron = true,
            ) { onOpenAppPace() }
        }
        FooterNote("Pace is saved on this device. Splash-skip and screen-off settings live on Phone control.")
    }
}

/**
 * The Recovery radios, extracted from the old PhoneOps page and kept with
 * the moved screen-off group: recovery decides what happens "when the
 * screen cannot be handled", so it belongs beside wake/unlock, not beside
 * pace. Plain column content for the Phone control host to mount after
 * [PhoneSplashAndScreenOffSection]; persists to the same
 * [PhoneOpsPrefs] recovery field, unchanged.
 */
@Composable
fun PhoneRecoverySection(
    focusKey: String? = null,
    onFocusPosition: (Float) -> Unit = {},
) {
    val context = LocalContext.current
    var recovery by remember(context) { mutableStateOf(PhoneOpsPrefs.getRecoveryMode(context)) }

    GroupLabel("If the lock screen cannot be handled")
    GroupCard(
        modifier = Modifier.settingsFocus(SettingsFocusKey.LOCK_SCREEN_TASKS, focusKey, onFocusPosition),
    ) {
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
}

/** Pure row label for a recovery mode (same strings as the old page). */
fun recoveryRowLabel(mode: RecoveryMode): String = when (mode) {
    RecoveryMode.PAUSE_ASK -> "Pause and ask"
    RecoveryMode.SKIP_BLOCKED -> "Skip blocked step"
    RecoveryMode.ABORT_RUN -> "Stop the run"
}
