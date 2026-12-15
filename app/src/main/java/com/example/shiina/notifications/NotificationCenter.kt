package com.example.shiina.notifications

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import com.example.shiina.a11y.ShiinaNotificationListener
import com.example.shiina.core.proactive.DigestPool
import com.example.shiina.core.proactive.ContactPool
import com.example.shiina.settings.DeviceAccess
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
private val DAY_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH)

/** Does Settings.Secure list our package under enabled_notification_listeners? Live check. */
private fun listenerAccessGranted(context: Context): Boolean =
    DeviceAccess.notificationAccessEnabled(context)

private fun postNotificationsGranted(context: Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    } else {
        true
    }

private fun appLabel(context: Context, pkg: String): String = runCatching {
    val pm = context.packageManager
    val info = pm.getApplicationInfo(pkg, 0)
    pm.getApplicationLabel(info).toString()
}.getOrDefault(pkg)

private fun startIntent(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent) }
}

/**
 * P189–P193 notification reading page.
 *
 * Read path (the only one): [ShiinaNotificationListener.snapshot] — the
 * existing a11y listener's public store. When no readable store exists
 * (listener not running), the page says exactly that and offers the system
 * notification-listener settings page; it never fabricates items.
 *
 * Sections:
 * - Access grants (live system state, real settings intents).
 * - "Needs you" (P191): live flagged hints from [ProactiveRuntime] when the
 *   host built it (ShiinaApplication does, when read-notifications is on);
 *   tap opens the one-message hint talk via the `onOpenHints` host callback
 *   (registered in ShiinaApp). With no runtime, the honest empty state names
 *   exactly what is missing instead of inventing items.
 * - Digest: real per-app counts over the recorded items actually read,
 *   grouped through the core [DigestPool] day shape (empty pool honestly
 *   reports no model-made digests).
 * - While you were away: [NotificationReadModel.catchUpGroups] (core
 *   `CatchUp` watermarks) over the recorded items. Watermarks are host state
 *   persisted in `filesDir/notifications/watermarks.json` (enabled-at /
 *   last-locked-at); no app-side producer writes them yet, so the section
 *   stays honestly empty until the host wires them, and whenever they are
 *   present the groups/counts shown are real recorded items after both.
 * - Rules editor: persisted in `filesDir/notifications/rules.json`, applied
 *   as a pure read-time filter in this UI (see NotificationRulesStore).
 * - Recorded items: the filtered snapshot, grouped by app, newest first.
 */
@Composable
fun NotificationCenterRoot(
    onBack: () -> Unit,
    /** P191: opens today's hint talk (host: ShiinaApp owns navigation + ChatState). */
    onOpenHints: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current

    var refreshTick by remember { mutableStateOf(0) }
    var rules by remember(context) { mutableStateOf(NotificationRulesStore.load(context)) }
    var mutedInput by remember { mutableStateOf(rules.mutedPackages.joinToString(", ")) }
    var keywordInput by remember { mutableStateOf(rules.mutedKeywords.joinToString(", ")) }
    var quietStart by remember { mutableStateOf(rules.quietStart.orEmpty()) }
    var quietEnd by remember { mutableStateOf(rules.quietEnd.orEmpty()) }

    // Re-read live grant state on resume (user may have flipped system settings).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val askPost = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshTick++
    }

    // Read path: the existing listener's public snapshot only.
    val listenerRunning = remember(context, refreshTick) { ShiinaNotificationListener.isEnabled() }
    val snapshot = remember(context, refreshTick) {
        if (ShiinaNotificationListener.isEnabled()) ShiinaNotificationListener.snapshot() else emptyList()
    }
    val listenerGranted = remember(context, refreshTick) { listenerAccessGranted(context) }
    val postGranted = remember(context, refreshTick) { postNotificationsGranted(context) }
    val batteryExempt = remember(context, refreshTick) { DeviceAccess.ignoringBatteryOptimizations(context) }

    val visible = remember(snapshot, rules) {
        NotificationReadModel.applyRules(NotificationReadModel.dedupByKey(snapshot), rules)
    }
    val grouped = remember(visible) { NotificationReadModel.groupByApp(visible) }
    val hiddenCount = snapshot.size - visible.size

    PlainPage(title = "Notifications", onBack = onBack) {
        // ------------------------------------------------------------ access
        GroupLabel("Access")
        GroupCard {
            ListRow(
                title = "Notification access",
                subtitle = if (listenerGranted) "Shiina is listed in notification access."
                else "Shiina cannot read notifications until this is on.",
                icon = ShiinaIcons.Ripple,
                first = true,
                value = if (listenerGranted) "On" else "Off",
                valueTone = if (listenerGranted) ValueTone.Ok else ValueTone.Bad,
                chevron = false,
            )
            ListRow(
                title = "Open notification-access settings",
                subtitle = "System page for notification listeners.",
                onClick = { startIntent(context, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
            )
            ListRow(
                title = "Post notifications",
                subtitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                    "Permission for Shiina to post its own notifications."
                else "Granted by the system below Android 13.",
                value = if (postGranted) "Granted" else "Not granted",
                valueTone = if (postGranted) ValueTone.Ok else ValueTone.Warn,
                chevron = false,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !postGranted) {
                ListRow(
                    title = "Ask for notification permission",
                    subtitle = "Shows the system permission dialog.",
                    onClick = { askPost.launch(Manifest.permission.POST_NOTIFICATIONS) },
                )
            }
            ListRow(
                title = "App notification settings",
                subtitle = "System page for Shiina's notifications.",
                onClick = { startIntent(context, DeviceAccess.notificationsSettingsIntent(context)) },
            )
            ListRow(
                title = "Battery optimisation",
                subtitle = "Unrestricted battery keeps the listener running.",
                value = if (batteryExempt) "Unrestricted" else "Optimised",
                valueTone = if (batteryExempt) ValueTone.Ok else ValueTone.Warn,
                chevron = false,
            )
            ListRow(
                title = "Open battery settings",
                subtitle = "System page for this app's battery use.",
                onClick = { startIntent(context, DeviceAccess.batteryOptimizationSettingsIntent(context)) },
            )
        }

        // ---------------------------------------------------------- needs you
        // P191: live producer state when the host runtime exists. Reading the
        // singleton never builds one (tests/preview stay honest-empty).
        GroupLabel("Needs you")
        val runtime = remember { ProactiveRuntime.current() }
        val hintsState by runtime?.hints?.collectAsState() ?: remember { mutableStateOf(null) }
        val unseenHints = hintsState?.list?.filter { !it.seen }.orEmpty()
        val proactiveOn = remember(context, refreshTick) {
            com.example.shiina.settings.SettingsPrefs.getReadNotifications(context)
        }
        GroupCard(
            note = when {
                runtime == null -> "No proactive runtime in this process yet (it starts when Read notifications is on). Flagged items appear here once light-model triage runs."
                !proactiveOn -> "Proactive reading is off, so nothing is being flagged. Turn on Read notifications to start triage."
                unseenHints.isEmpty() -> "Light-model triage is running; nothing is flagged as worth surfacing right now."
                else -> "${unseenHints.size} flagged item(s). Tap one to open today's notices talk (one message)."
            },
        ) {
            if (unseenHints.isEmpty()) {
                ListRow(
                    title = if (listenerRunning) "Nothing flagged" else "Listener not running",
                    subtitle = if (listenerRunning)
                        "No notification has been judged worth surfacing yet."
                    else "Turn on notification access above; recorded notifications appear in the list below.",
                    icon = ShiinaIcons.Check,
                    first = true,
                    chevron = false,
                )
            } else {
                unseenHints.forEachIndexed { i, h ->
                    ListRow(
                        title = appLabel(context, h.packageName),
                        subtitle = listOfNotNull(
                            h.title.takeIf { it.isNotBlank() },
                            h.text.takeIf { it.isNotBlank() },
                            h.reason.takeIf { it.isNotBlank() }?.let { "Why: $it" },
                        ).joinToString(" · "),
                        icon = ShiinaIcons.Ripple,
                        first = i == 0,
                        onClick = { onOpenHints?.invoke() },
                    )
                }
            }
        }

        // ------------------------------------------------------------- digest
        // Core DigestPool is a pure container for model-made digest notes; with
        // no model producer wired app-side it is honestly empty. The counts
        // below are real recorded items grouped by app/day — labelled as
        // counts, never presented as a model digest.
        GroupLabel("Digest")
        val zone = remember { ZoneId.systemDefault() }
        val daysWithItems = remember(visible) {
            visible.groupBy { Instant.ofEpochMilli(it.postTimeMs).atZone(zone).toLocalDate() }
                .entries.sortedByDescending { it.key }
        }
        GroupCard(note = "Counts are over notifications the listener actually recorded. Model-made daily/weekly/monthly digests (core DigestPool) need the proactive producer; none is wired in the app yet, so no digest text is shown.") {
            if (daysWithItems.isEmpty()) {
                ListRow(
                    title = "No recorded notifications",
                    subtitle = "Nothing to count yet.",
                    icon = ShiinaIcons.Doc,
                    first = true,
                    chevron = false,
                )
            } else {
                daysWithItems.forEachIndexed { i, (day, items) ->
                    Text(
                        text = day.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)),
                        style = ShiinaType.Label,
                        color = colors.ink3,
                        modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 2.dp),
                    )
                    items.groupBy { it.packageName }.entries
                        .sortedByDescending { e -> e.value.size }
                        .forEachIndexed { j, (pkg, appItems) ->
                            ListRow(
                                title = appLabel(context, pkg),
                                subtitle = "${appItems.size} recorded · last ${TIME_FMT.format(Instant.ofEpochMilli(appItems.maxOf { it.postTimeMs }).atZone(zone))}",
                                first = i == 0 && j == 0,
                                chevron = false,
                            )
                        }
                }
            }
            // Empty core pool, read through its public API, stays honest.
            val poolDays = remember { DigestPool().days().size }
            ListRow(
                title = "Model digests stored",
                subtitle = "Core DigestPool entries available to show.",
                value = poolDays.toString(),
                chevron = false,
            )
            val contactCount = remember { ContactPool().all().size }
            ListRow(
                title = "Contacts gathered",
                subtitle = "Core ContactPool entries (model-classified, none produced app-side yet).",
                value = contactCount.toString(),
                chevron = false,
            )
        }

        // --------------------------------------------------- while you were away
        // Real grouping through core CatchUp (via NotificationReadModel.catchUpGroups)
        // over the recorded items actually read, whenever both host watermarks
        // are persisted. Counts below are real recorded items only.
        GroupLabel("While you were away")
        val watermarks = remember(context, refreshTick) { CatchUpWatermarksStore.load(context) }
        val catchUp = remember(visible, watermarks) {
            NotificationReadModel.catchUpGroups(visible, watermarks.enabledAtMs, watermarks.lastLockedAtMs)
        }
        GroupCard(
            note = if (watermarks.known)
                "Grouped with core CatchUp over recorded notifications posted after both watermarks. Counts are real recorded items."
            else "Grouping uses core CatchUp over recorded items only. It needs two host watermarks (proactive enabled-at, last-locked-at in filesDir/notifications/watermarks.json) that no app-side producer writes yet, so this stays empty until the host wires them — counts are never guessed.",
        ) {
            if (!watermarks.known || catchUp.isEmpty()) {
                ListRow(
                    title = "Nothing to catch up on",
                    subtitle = if (watermarks.known)
                        "No recorded notifications were posted after the catch-up watermarks."
                    else "Catch-up watermarks are not wired yet.",
                    icon = ShiinaIcons.Clock,
                    first = true,
                    chevron = false,
                )
            } else {
                catchUp.forEachIndexed { i, (pkg, items) ->
                    ListRow(
                        title = appLabel(context, pkg),
                        subtitle = "${items.size} recorded since the watermarks · last ${TIME_FMT.format(Instant.ofEpochMilli(items.maxOf { it.postTimeMs }).atZone(zone))}",
                        icon = ShiinaIcons.Clock,
                        first = i == 0,
                        chevron = false,
                    )
                }
                ListRow(
                    title = "Total to catch up on",
                    subtitle = "Recorded notifications after both watermarks.",
                    value = catchUp.sumOf { it.second.size }.toString(),
                    chevron = false,
                )
            }
        }

        // --------------------------------------------------------------- rules
        GroupLabel("Rules")
        GroupCard(note = "Saved to filesDir/notifications/rules.json. Applied at read time in this page only — enforcement while notifications arrive needs the host to wire the listener path through these rules.") {
            RulesTextField("Muted apps (package names, comma separated)", mutedInput) { mutedInput = it }
            RulesTextField("Muted keywords (comma separated)", keywordInput) { keywordInput = it }
            RulesTextField("Quiet hours start (HH:mm, blank = off)", quietStart) { quietStart = it }
            RulesTextField("Quiet hours end (HH:mm, blank = off)", quietEnd) { quietEnd = it }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Filter recorded notifications with these rules",
                    style = ShiinaType.Body,
                    color = colors.ink,
                    modifier = Modifier.weight(1f),
                )
                val filterOn = rules.mutedPackages.isNotEmpty() || rules.mutedKeywords.isNotEmpty() || rules.quietHoursOn
                ShiinaSwitch(filterOn, onCheckedChange = { enabled ->
                    val next = if (enabled) rules else NotificationRules(
                        mutedPackages = emptyList(),
                        mutedKeywords = emptyList(),
                        quietStart = null,
                        quietEnd = null,
                    )
                    rules = next
                    NotificationRulesStore.save(context, next)
                    refreshTick++
                })
            }
            Spacer(Modifier.height(4.dp))
            ShiinaButton(
                text = "Save rules",
                onClick = {
                    val start = quietStart.trim().takeIf { it.isNotBlank() }
                val end = quietEnd.trim().takeIf { it.isNotBlank() }
                val bothValid = (start == null && end == null) ||
                    (start != null && end != null &&
                        NotificationRules.parseMinute(start) != null &&
                        NotificationRules.parseMinute(end) != null)
                rules = if (bothValid) {
                    NotificationRules(
                        mutedPackages = mutedInput.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                        mutedKeywords = keywordInput.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                        quietStart = start,
                        quietEnd = end,
                    )
                } else {
                    rules.copy(
                        mutedPackages = mutedInput.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                        mutedKeywords = keywordInput.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                    )
                }
                    NotificationRulesStore.save(context, rules)
                    refreshTick++
                },
                large = false,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            )
            if (hiddenCount > 0) {
                Text(
                    "$hiddenCount recorded notification(s) hidden by these rules.",
                    style = ShiinaType.Caption,
                    color = colors.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        }

        // ------------------------------------------------------------- recorded
        GroupLabel("Recorded notifications")
        if (!listenerRunning) {
            GroupCard(note = "The notification listener exposes no readable store while it is not running. Recorded notifications appear here once notification access is on and the listener is connected.") {
                ListRow(
                    title = "No readable notification store right now",
                    subtitle = "The listener is not running, so there is nothing recorded to read.",
                    icon = ShiinaIcons.Ripple,
                    first = true,
                    chevron = false,
                )
                ListRow(
                    title = "Open notification-access settings",
                    subtitle = "Turn on Shiina under Notification access.",
                    onClick = { startIntent(context, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
                )
            }
        } else if (grouped.isEmpty()) {
            GroupCard {
                ListRow(
                    title = "No notifications recorded yet",
                    subtitle = "Notifications posted while the listener runs will appear here.",
                    icon = ShiinaIcons.Doc,
                    first = true,
                    chevron = false,
                )
            }
        } else {
            grouped.forEach { (pkg, items) ->
                Column(Modifier.padding(bottom = 8.dp)) {
                    Text(
                        text = "${appLabel(context, pkg)} · ${items.size}",
                        style = ShiinaType.Label,
                        color = colors.ink3,
                        modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp),
                    )
                    GroupCard {
                        items.forEachIndexed { index, r ->
                            val t = NotificationReadModel.displayText(r)
                            ListRow(
                                title = NotificationReadModel.displayTitle(r),
                                subtitle = listOfNotNull(
                                    t.takeIf { it.isNotBlank() },
                                    DAY_FMT.format(Instant.ofEpochMilli(r.postTimeMs).atZone(zone)),
                                ).joinToString(" · "),
                                first = index == 0,
                                chevron = false,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Read through ShiinaNotificationListener.snapshot() only. Nothing here is invented, and clearing the system shade does not rewrite this list.",
            style = ShiinaType.Caption,
            color = colors.ink3,
            modifier = Modifier.padding(horizontal = 16.dp),
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RulesTextField(label: String, value: String, onChange: (String) -> Unit) {
    val c = LocalShiinaColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(label, style = ShiinaType.Caption, color = c.ink3)
        androidx.compose.foundation.text.BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = ShiinaType.Body.copy(color = c.ink),
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
    }
}
