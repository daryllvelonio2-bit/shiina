package com.example.shiina.phoneops

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.components.SearchField
import com.example.shiina.ui.components.PlainLazyPage
import com.example.shiina.ui.components.lazyGroupRowShape
import com.example.shiina.ui.components.settingsFocus
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaSpacing
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
 *
 * IMP-007: this page is [PlainLazyPage] — the per-app rows are keyed lazy
 * items (the old `shown.take(200)` cap is gone), and the deep-link focus
 * that used to scroll by measured root-Y (`settingsFocus` +
 * `focusTargetY`) now scrolls by item index ([PlainLazyPage]'s
 * `focusItemIndex`): the operating-pace section is item 1 by construction.
 * A live [SearchField] bound to `query` is rendered for the per-app rows
 * (IMP-077/095 — the state existed but had no field).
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
    // IMP-006: PackageManager IPC + label loading off Main composition.
    // null = still loading; mirrors AppAccessScreen (settings/PhoneOpsScreen.kt).
    val apps by produceState<List<com.example.shiina.settings.InstalledApp>?>(initialValue = null, context) {
        value = withContext(Dispatchers.IO) {
            InstalledApps.list(context.applicationContext)
        }
    }
    var overrides by remember(context) {
        mutableStateOf(PhoneOpsPrefs.getPaceOverrides(context).associate { it.pkg to it.pace })
    }
    var query by remember { mutableStateOf("") }
    // Index of the operating-pace item in the lazy body below: 0 = label,
    // 1 = pace card, 2 = "Per app" label, 3 = search, 4.. = app rows,
    // then the note / alias row / footer items. Only the pace key is
    // wired today; any other focusKey leaves the list where it is.
    val focusItemIndex = if (focusKey == SettingsFocusKey.OPERATING_PACE || focusKey == SettingsFocusKey.SHIZUKU) 1 else null
    val shown = apps.orEmpty().filter {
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

    PlainLazyPage(title = "Phone operations", onBack = onBack, focusItemIndex = focusItemIndex) {
        item(key = "label-pace", contentType = { "label" }) {
            GroupLabel("Operating pace")
        }
        item(key = "pace-card", contentType = { "pace-card" }) {
            GroupCard {
                PhoneOpsPrefs.PACE_LABELS.forEachIndexed { idx, label ->
                    RadioRow(label, null, selected = pace == label, plain = true, first = idx == 0) {
                        pace = label
                        SettingsPrefs.setOperatingPace(context, label)
                        state.operatingPace = label
                    }
                }
            }
        }
        item(key = "label-per-app", contentType = { "label" }) {
            GroupLabel("Per app")
        }
        item(key = "search", contentType = { "search" }) {
            SearchField(query, { query = it }, "Search apps", Modifier.padding(bottom = 12.dp))
        }
        if (apps == null) {
            item(key = "loading", contentType = { "status" }) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clip(lazyGroupRowShape(0, 1)).background(c.surface),
                ) {
                    ListRow(
                        "Reading installed apps…",
                        subtitle = "Listing apps on this phone.",
                        chevron = false, first = true,
                    )
                }
            }
        } else if (apps.isNullOrEmpty()) {
            item(key = "empty", contentType = { "status" }) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clip(lazyGroupRowShape(0, 1)).background(c.surface),
                ) {
                    ListRow(
                        "No apps listed",
                        subtitle = "This phone reports no installed user apps.",
                        chevron = false, first = true,
                    )
                }
            }
        } else {
            itemsIndexed(
                items = shown,
                key = { _, app -> "app:${app.pkg}" },
                contentType = { _, _ -> "app-row" },
            ) { idx, app ->
                val own = overrides[app.pkg]
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clip(lazyGroupRowShape(idx, shown.size))
                        .background(c.surface)
                        .padding(bottom = if (idx == shown.lastIndex) ShiinaSpacing.md else 0.dp),
                ) {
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
        item(key = "note") {
            Text(
                "Tap an app to cycle its pace: Standard → Careful → Slow → follows global. Changes apply to new runs.",
                style = ShiinaType.Caption, color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        if (onOpenAppPace != null) {
            item(key = "alias", contentType = { "alias-row" }) {
                ListRow(
                    "Per-app pace",
                    subtitle = "Overrides for individual apps; everything else follows the pace above.",
                    value = "${PhoneOpsPrefs.getPaceOverrides(context).size} set",
                    chevron = true,
                ) { onOpenAppPace() }
            }
        }
        item(key = "footer") {
            FooterNote("Pace is saved on this device. Splash-skip and screen-off settings live on Phone control.")
        }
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
            RadioRow(label, "Pause the task and ask you when the screen cannot be handled.", selected = recovery == RecoveryMode.PAUSE_ASK, plain = true, first = true) {
                recovery = RecoveryMode.PAUSE_ASK
                PhoneOpsPrefs.setRecoveryMode(context, recovery)
            }
        }
        RadioRow(recoveryRowLabel(RecoveryMode.SKIP_BLOCKED), "Skip the blocked step and continue.", selected = recovery == RecoveryMode.SKIP_BLOCKED, plain = true, first = false) {
            recovery = RecoveryMode.SKIP_BLOCKED
            PhoneOpsPrefs.setRecoveryMode(context, recovery)
        }
        RadioRow(recoveryRowLabel(RecoveryMode.ABORT_RUN), "Stop the run when the screen cannot be handled.", selected = recovery == RecoveryMode.ABORT_RUN, plain = true, first = false) {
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
