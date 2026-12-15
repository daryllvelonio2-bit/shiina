package com.example.shiina.settings2

import android.os.StatFs
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.fillMaxSize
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
import com.example.shiina.BuildConfig
import com.example.shiina.settings.AppFacts
import com.example.shiina.settings.SettingsMotion
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.SearchField
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * P225 `NavSlide` page-transition helper.
 *
 * A slide-in [AnimatedContent] wrapper around a destination key, using the same
 * specs the host nav stack already uses in `ShiinaApp` (slide + fade, durations
 * scaled by [SettingsMotion.millis] so the Animations switch still turns motion
 * off): forward = the new page slides in from the right and the old one leaves
 * to the left quarter; backward mirrors it. Hosts that already animate their
 * stack (the existing `ShiinaApp` `AnimatedContent`) can mount these roots
 * without it — the helper is opt-in, never required.
 *
 * [targetState] is the page key; [backward] flips the direction for pops.
 */
@Composable
fun <T> NavSlide(
    targetState: T,
    backward: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = {
            val enterMs = SettingsMotion.millis(220)
            val fadeMs = SettingsMotion.millis(140)
            if (backward) {
                (slideInHorizontally(tween(enterMs)) { -it / 2 } + fadeIn(tween(fadeMs))) togetherWith
                    (slideOutHorizontally(tween(enterMs)) { it / 4 } + fadeOut(tween(fadeMs)))
            } else {
                (slideInHorizontally(tween(enterMs)) { it } + fadeIn(tween(fadeMs))) togetherWith
                    (slideOutHorizontally(tween(enterMs)) { -it / 4 } + fadeOut(tween(SettingsMotion.millis(200))))
            }
        },
        label = "NavSlide",
    ) { state -> content(state) }
}

/**
 * P225 Settings shell — status card + searchable destination index.
 *
 * - Status card: real app version (PackageManager via the public
 *   [AppFacts.appVersion]; [BuildConfig.VERSION_NAME] only as the pure fallback
 *   the existing About page also passes), build type (`BuildConfig.BUILD_TYPE`,
 *   e.g. "debug"), and storage used via `StatFs` on `filesDir` (the same
 *   partition [AppFacts.internalStorage] reads). Nothing is estimated:
 *   "used" is total minus free from the statfs blocks.
 * - Search field filters [SETTINGS_DESTINATION_INDEX], which is built from the
 *   REAL ids grepped in this repo (see that file's KDoc). Tapping a result calls
 *   [onOpenDestination] with the exact id string. When the host passes no
 *   callback the rows are inert and an honest "search only — navigation not
 *   wired" note is shown instead of pretending to navigate.
 * - [onOpenDestination] receives the raw id plus its [SettingsDestination.source]
 *   system ("SettingsRoute" / "Feature" / "SettingsPage") so the host can route
 *   it with its existing `when` blocks; the two-arg form is a convenience for
 *   hosts that only need the id.
 */
@Composable
fun SettingsShellRoot(
    onBack: () -> Unit,
    onOpenDestination: ((id: String, source: String) -> Unit)? = null,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }

    val version = remember(context) {
        AppFacts.appVersion(context, AppFacts.fallbackVersion(BuildConfig.VERSION_NAME, 1L))
    }
    val storageUsed = remember(context) {
        runCatching {
            val stat = StatFs(context.filesDir.absolutePath)
            val total = AppFacts.storageFromBlocks(stat.blockCountLong, stat.availableBlocksLong, stat.blockSizeLong)
            "Used ${AppFacts.formatBytes(total.usedBytes)} of ${AppFacts.formatBytes(total.totalBytes)}"
        }.getOrDefault("—")
    }

    val results = filterDestinationIndex(SETTINGS_DESTINATION_INDEX, query)
    val wired = onOpenDestination != null

    PlainPage(title = "Settings", onBack = onBack) {
        GroupLabel("Status")
        GroupCard {
            ListRow(
                title = "Shiina ${AppFacts.versionLabel(version)}",
                subtitle = "Build type: ${BuildConfig.BUILD_TYPE}",
                first = true, chevron = false,
            )
            ListRow("Storage", subtitle = storageUsed, chevron = false)
        }
        SearchField(query, { query = it }, "Search settings", Modifier.padding(top = 12.dp, bottom = 12.dp))
        if (!wired) {
            Text(
                "Search only — navigation not wired. The host has not connected these destinations yet.",
                style = ShiinaType.Caption, color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        if (results.isEmpty()) {
            Text("No matching settings", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.padding(16.dp))
        } else {
            GroupCard {
                results.forEachIndexed { idx, entry ->
                    ListRow(
                        title = entry.label,
                        subtitle = entry.id,
                        first = idx == 0,
                        chevron = wired,
                        onClick = if (wired) ({ onOpenDestination(entry.id, entry.source) }) else null,
                    )
                }
            }
        }
        Text(
            "${results.size} of ${SETTINGS_DESTINATION_INDEX.size} destinations",
            style = ShiinaType.Hint, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}
