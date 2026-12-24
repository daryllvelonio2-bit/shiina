package com.example.shiina.settings2
import com.example.shiina.ui.theme.ShiinaIcons

import android.os.StatFs
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.shiina.BuildConfig
import com.example.shiina.settings.AppFacts
import com.example.shiina.settings.SettingsMotion
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainLazyPage
import com.example.shiina.ui.components.SearchField
import com.example.shiina.ui.components.lazyGroupRowShape
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaSpacing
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
 * - Search: blank query lists all 29 [SETTINGS_DESTINATION_INDEX] pages
 *   (unmounted rows show their exact [SettingsDestination.blocker] and are
 *   never clickable). A typed query switches to the extended ranked index
 *   ([SettingsSearchIndex] via [SettingsSearch.search]): in-page items,
 *   model sub-routes, and outside-settings destinations, capability-gated
 *   ([SettingsRequirement] — Root needs a live `su`, Sandbox needs the
 *   sandbox port on this build, the rest are always wired in Shiina),
 *   with matched text highlighted. Tapping a result calls
 *   [onOpenDestination] with the page name (or entry id for non-page
 *   entries, whose first argument is the entry id) plus its host target;
 *   in-page focus keys travel in that first argument for host consumption
 *   (the sub-pages do not highlight yet — host-owned, see P225 report).
 *   When the host passes no callback every row is inert and an honest
 *   "search only — navigation not wired" note is shown instead of
 *   pretending to navigate.
 * - [onOpenDestination] receives the page name plus its [SettingsDestination.hostTarget]
 *   (`Route.*` / `Route.Feature:<key>`) so the host can route it with its
 *   existing `when` blocks.
 * - Deep links (P225): [initialQuery] seeds the search box so a host that
 *   resolved `shiina://settings/<page>` via [parseSettingsDeepLink] can land
 *   here filtered. WIRED: `ShiinaApp` mounts this root as
 *   `Route.SettingsShell` with a real [onOpenDestination] routing
 *   [SettingsDestination.hostTarget], consumes `shiina://settings/<page>`
 *   intents (every current destination is mounted, so they route directly;
 *   the shell-filtered landing remains for any future unmounted entry), and
 *   the manifest declares the `shiina://settings` VIEW/BROWSABLE filter.
 */
@Composable
fun SettingsShellRoot(
    onBack: () -> Unit,
    onOpenDestination: ((pageName: String, hostTarget: String) -> Unit)? = null,
    initialQuery: String = "",
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var query by remember { mutableStateOf(initialQuery) }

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

    // Capability gates for the extended search (Shiina SettingsRequirement
    // parity): Root only with a live su (RootControl, refreshed like
    // RootScreen), Sandbox only when the port is on this build's classpath
    // (RuntimePage's presence read). Every other Shiina page is wired
    // unconditionally, so those requirements are always present.
    val rootControl = remember(context) {
        runCatching { com.example.shiina.cap.phone.PhoneServices.of(context).shellManager.root }.getOrNull()
    }
    val rootState by rootControl?.state?.collectAsState()
        ?: remember { mutableStateOf(com.example.shiina.cap.phone.setup.RootControl.State()) }
    LaunchedEffect(rootControl) { rootControl?.refresh() }
    val sandboxPresent = remember {
        runCatching { Class.forName("com.example.shiina.files.SandboxPortImpl") }.isSuccess
    }
    val have = remember(rootState.suPresent, sandboxPresent) {
        buildSet {
            add(SettingsRequirement.Recovery)
            add(SettingsRequirement.McpServers)
            add(SettingsRequirement.Developer)
            add(SettingsRequirement.Personas)
            add(SettingsRequirement.Memory)
            add(SettingsRequirement.ModelSubPages)
            if (rootState.suPresent) add(SettingsRequirement.Root)
            if (sandboxPresent) add(SettingsRequirement.Sandbox)
        }
    }
    val hits = remember(query, have) {
        if (query.isBlank()) emptyList()
        else SettingsSearch.search(SettingsSearchIndex.resolve(SettingsSearchIndex.available(have)), query)
    }

    // IMP-007: body is PlainLazyPage (see below). The landing list is small
    // (29 destinations), but the same page hosts the extended search hits;
    // both lists are keyed lazy rows tiled with lazyGroupRowShape, so the
    // shell composes only the rows on screen.
    PlainLazyPage(title = "Settings", onBack = onBack) {
        item(key = "label-status", contentType = { "label" }) { GroupLabel("Status") }
        item(key = "card-status", contentType = { "status-card" }) {
            GroupCard {
                ListRow(
                    title = "Shiina ${AppFacts.versionLabel(version)}",
                    subtitle = "Build type: ${BuildConfig.BUILD_TYPE}",
                    first = true, chevron = false,
                )
                ListRow("Storage", subtitle = storageUsed, chevron = false)
            }
        }
        item(key = "search", contentType = { "search" }) {
            SearchField(query, { query = it }, "Search settings", Modifier.padding(top = 12.dp, bottom = 12.dp))
        }
        if (query.isBlank()) {
            // Landing list: the 29-page index, blocker-honest for any
            // unmounted row (none today — see SettingsDestinationIndex).
            itemsIndexed(
                items = results,
                key = { _, entry -> "dest:${entry.page.name}" },
                contentType = { _, _ -> "destination-row" },
            ) { idx, entry ->
                val clickable = wired && entry.mounted
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clip(lazyGroupRowShape(idx, results.size))
                        .background(c.surface)
                        .padding(bottom = if (idx == results.lastIndex) ShiinaSpacing.md else 0.dp),
                ) {
                    ListRow(
                        title = entry.label,
                        // IMP-044: human breadcrumb only. The path is the
                        // ancestor page labels; never the internal route
                        // token (`Route.PhoneOps`) or deep link (`shiina://…`).
                        subtitle = if (entry.mounted) {
                            entry.path.takeIf { it.isNotBlank() } ?: entry.label
                        } else {
                            "Not wired — ${entry.blocker}"
                        },
                        first = idx == 0,
                        chevron = clickable,
                        enabled = entry.mounted,
                        onClick = if (clickable) ({ onOpenDestination?.invoke(entry.page.name, entry.hostTarget) }) else null,
                    )
                }
            }
            item(key = "count") {
                Text(
                    "${results.size} of ${SETTINGS_DESTINATION_INDEX.size} destinations",
                    style = ShiinaType.Hint, color = c.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        } else if (hits.isEmpty()) {
            item(key = "no-hits") {
                Text("No matching settings", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.padding(16.dp))
            }
        } else {
            itemsIndexed(
                items = hits,
                key = { _, hit -> "hit:${hit.item.entry.id}" },
                contentType = { _, _ -> "search-hit-row" },
            ) { idx, hit ->
                val target = searchHostTarget(hit.item.entry.destination)
                // First argument: page name for page entries, the entry id
                // (= focus key) for in-page entries, entry id otherwise —
                // the host currently routes on the target alone and drops
                // this, which is where focus consumption plugs in.
                val dest = hit.item.entry.destination
                val pageName = (dest as? SettingsSearchDestination.Page)
                    ?.let { if (it.item != null) hit.item.entry.id else it.page.name }
                    ?: hit.item.entry.id
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .clip(lazyGroupRowShape(idx, hits.size))
                        .background(c.surface)
                        .padding(bottom = if (idx == hits.lastIndex) ShiinaSpacing.md else 0.dp),
                ) {
                    SettingsSearchResultRow(
                        hit = hit,
                        first = idx == 0,
                        onClick = if (wired && target.isNotBlank()) {
                            ({ onOpenDestination?.invoke(pageName, target) })
                        } else null,
                    )
                }
            }
            item(key = "hit-count") {
                Text(
                    "${hits.size} matching settings",
                    style = ShiinaType.Hint, color = c.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** One ranked search hit: highlighted title + ancestor path, Shiina's result-row shape. */
@Composable
private fun SettingsSearchResultRow(hit: SettingsSearchHit, first: Boolean, onClick: (() -> Unit)?) {
    val c = LocalShiinaColors.current
    Column {
        if (!first) {
            Box(
                Modifier.fillMaxWidth().padding(start = 16.dp)
                    .height(0.5.dp).background(c.hair),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
                .padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    highlighted(hit.item.title, hit.titleMatches, c.accent),
                    style = ShiinaType.Body, color = c.ink,
                )
                if (hit.item.path.isNotEmpty()) {
                    Text(
                        highlighted(hit.item.path, hit.pathMatches, c.accent),
                        style = ShiinaType.Caption, color = c.ink3,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            if (onClick != null) {
                Spacer(Modifier.width(4.dp))
                Icon(
                    ShiinaIcons.ChevronRight, contentDescription = null,
                    tint = c.ink3.copy(alpha = 0.6f), modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/** Marks [ranges] in [text] with accent semibold (Shiina's `highlighted`). */
private fun highlighted(text: String, ranges: List<IntRange>, color: Color): AnnotatedString =
    buildAnnotatedString {
        append(text)
        val style = SpanStyle(color = color, fontWeight = FontWeight.SemiBold)
        for (r in ranges) addStyle(style, r.first, r.last + 1)
    }
