package com.example.shiina.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainLazyPage
import com.example.shiina.ui.components.SearchField
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.components.lazyGroupRowShape
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaSpacing
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Retired mount (#69/#70/#72): the old `PhoneOpsScreen` (pace + splash +
 * screen-off + credential + recovery) and `AppPaceScreen` (global + per-app
 * pace) are gone. Phone operations is now the pace-only
 * `phoneops/PhoneOpsRoot` (global radios + inline per-app section, with
 * `Route.AppPace` kept as its alias), and splash/screen-off/recovery live
 * on Phone control via `phoneops/PhoneSplashAndScreenOffSection` +
 * `PhoneRecoverySection`. Both keep the same persisted fields.
 *
 * What remains here is `AppAccessScreen` only (unchanged), plus the pure
 * [recoveryRowLabel] shared with the moved recovery section.
 */

/**
 * P104 — `AppAccessScreen`: block/allow list over the installed apps.
 * Blocked packages are refused by core's app-access policy on the next
 * screen operation ([AppAccessStore.policy]); the per-package share-allow
 * switch exempts a blocked app from the share-target check only.
 *
 * IMP-007/077/095: the body is [PlainLazyPage] — one keyed lazy item per
 * app (the old `shown.take(200)` cap is gone, so apps past #200 are
 * reachable), with a live [SearchField] bound to `query` (the search state
 * existed before but rendered no field). Rows tile with
 * [lazyGroupRowShape] so the stack still reads as one card.
 */
@Composable
fun AppAccessScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    // IMP-008 pilot (bounded IO off composition): PackageManager IPC +
    // label loading runs on Dispatchers.IO via produceState instead of
    // synchronously in remember on the main thread. null = still loading;
    // InstalledApps.list already returns emptyList on failure, so a loaded
    // empty list keeps the existing "No apps listed" row. No new keys or
    // formats: the same list, the same PhoneOpsPrefs reads/writes below.
    val apps by produceState<List<InstalledApp>?>(initialValue = null, context) {
        value = withContext(Dispatchers.IO) {
            InstalledApps.list(context.applicationContext)
        }
    }
    var blocked by remember(context) {
        mutableStateOf(PhoneOpsPrefs.getBlockedPackages(context))
    }
    var shareAllowed by remember(context) {
        mutableStateOf(PhoneOpsPrefs.getShareAllowedPackages(context))
    }
    var query by remember { mutableStateOf("") }
    val shown = apps.orEmpty().filter {
        query.isBlank() || it.label.contains(query, ignoreCase = true) || it.pkg.contains(query, ignoreCase = true)
    }

    PlainLazyPage(title = "App access", onBack = onBack) {
        item(key = "label", contentType = { "label" }) {
            GroupLabel("Installed apps")
        }
        item(key = "search", contentType = { "search" }) {
            SearchField(query, { query = it }, "Search apps", Modifier.padding(bottom = 12.dp))
        }
        when {
            apps == null -> item(key = "loading", contentType = { "status" }) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clip(lazyGroupRowShape(0, 1)).background(LocalShiinaColors.current.surface),
                ) {
                    ListRow(
                        "Reading installed apps…",
                        subtitle = "Listing apps on this phone.",
                        chevron = false, first = true,
                    )
                }
            }
            apps.isNullOrEmpty() -> item(key = "empty", contentType = { "status" }) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clip(lazyGroupRowShape(0, 1)).background(LocalShiinaColors.current.surface),
                ) {
                    ListRow(
                        "No apps listed",
                        subtitle = "This phone reports no installed user apps.",
                        chevron = false, first = true,
                    )
                }
            }
            else -> itemsIndexed(
                items = shown,
                key = { _, app -> "app:${app.pkg}" },
                contentType = { _, _ -> "app-row" },
            ) { idx, app ->
                val isBlocked = app.pkg in blocked
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clip(lazyGroupRowShape(idx, shown.size))
                        .background(LocalShiinaColors.current.surface)
                        .padding(bottom = if (idx == shown.lastIndex) ShiinaSpacing.md else 0.dp),
                ) {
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
        item(key = "footer") {
            FooterNote("Blocked apps are refused on the next screen operation. Tapping a blocked app toggles whether it may receive shares.")
        }
        item(key = "done") {
            Column {
                Spacer(Modifier.height(8.dp))
                ShiinaButton("Done", onClick = onBack, large = false)
            }
        }
    }
}

/** Pure row label for a recovery mode (same strings as the old page). */
fun recoveryRowLabel(mode: RecoveryMode): String = when (mode) {
    RecoveryMode.PAUSE_ASK -> "Pause and ask"
    RecoveryMode.SKIP_BLOCKED -> "Skip blocked step"
    RecoveryMode.ABORT_RUN -> "Stop the run"
}
