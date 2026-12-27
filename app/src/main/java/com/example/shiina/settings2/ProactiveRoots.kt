package com.example.shiina.settings2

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.clickable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import com.example.shiina.a11y.ShiinaNotificationListener
import com.example.shiina.core.model.usage.ProactiveBudget
import com.example.shiina.core.proactive.TriageDecision
import com.example.shiina.core.proactive.TriageGate
import com.example.shiina.core.proactive.TriageMark
import com.example.shiina.core.proactive.TriageNote
import com.example.shiina.notifications.CatchUpWatermarksStore
import com.example.shiina.notifications.NotificationReadModel
import com.example.shiina.notifications.NotificationRules
import com.example.shiina.notifications.NotificationRulesStore
import com.example.shiina.notifications.ProactiveRuntime
import com.example.shiina.notifications.TriageStatus
import com.example.shiina.settings.DeviceAccess
import com.example.shiina.settings.PhoneAccess
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.settingsFocus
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
private val DAY_HEADING_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)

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

private fun startIntent(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent) }
}

/**
 * Checklist #85 (+ IMP-065) — the ONE Read notifications page, MOUNTED as
 * `Feature.NOTIFICATIONS` (`settings/FeaturePages.kt`).
 *
 * Before (#85): this page's diagnostics sat behind an in-page swap
 * (`showDiag` -> [ProactiveDiagRoot]), the "grant Notification access first"
 * copy sent users to Permissions (#67) mid-flow, and the fuller
 * `NotificationCenterRoot` (Access / Needs you / Digest / Catch-up / Rules /
 * Recorded) was orphaned — unreachable in navigation. After: one scroll with
 * Switches + Access (system deep-links, re-read on resume) + Read apps picker
 * + Producer + Diagnostics sections + Needs you + Digest counts + Catch-up +
 * Rules + Recorded list. No swap, no second mounted page; the
 * `SettingsPage.ProactiveDiag` destination/row already target this page's
 * route (`Route.Feature:Read notifications`), so search and deep links land
 * here directly (destination index unchanged).
 *
 * Canonical stores (single owner each, no new keys/formats):
 * - Read notifications on/off: [SettingsPrefs.getReadNotifications] —
 *   [ProactiveRuntime.setEnabled] persists the same flag itself (on =
 *   preselect apps + stamp enabled-at + start watching; off = P193 cleanup:
 *   inbox/triage/dedup/hints wiped). This page calls them in that order.
 * - Read apps whitelist: `ProactiveRuntime.allowed`
 *   (`filesDir/notifications/proactive-allow.json`, [com.example.shiina.notifications.NoticeAllowStore]);
 *   edits go through `ProactiveRuntime.setAppReading` (the runtime's own
 *   entry; unchecking drops that app's inbox marks immediately).
 * - Rules: `filesDir/notifications/rules.json` ([NotificationRulesStore]),
 *   a pure read-time filter over the listener snapshot.
 * - Catch-up watermarks: `filesDir/notifications/watermarks.json`
 *   ([CatchUpWatermarksStore]) — now actually written by the runtime
 *   (`mirrorWatermarks`), so the catch-up window is real when both are set.
 * - Recorded list: [ShiinaNotificationListener.snapshot] only (the listener's
 *   recorded store) — never fabricates items; clearing the system shade does
 *   not rewrite it.
 *
 * The verdict-0 stub rows (`DigestPool().days()` / `ContactPool().all()`
 * counts) that IMP-065 called out are gone — the Digest section now says so
 * in plain copy instead of showing two `0` rows that imply wired digests.
 */
@Composable
fun ProactiveRoot(onBack: () -> Unit, onOpenHints: (() -> Unit)? = null, focusKey: String? = null) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current

    var refreshTick by remember { mutableStateOf(0) }
    var rules by remember(context) { mutableStateOf(NotificationRulesStore.load(context)) }
    var mutedInput by remember { mutableStateOf(rules.mutedPackages.joinToString(", ")) }
    var keywordInput by remember { mutableStateOf(rules.mutedKeywords.joinToString(", ")) }
    var quietStart by remember { mutableStateOf(rules.quietStart.orEmpty()) }
    var quietEnd by remember { mutableStateOf(rules.quietEnd.orEmpty()) }
    var showReadApps by remember { mutableStateOf(false) }
    // Polish (P225 in-page focus): ProactiveDiag deep links land here with
    // the diagnostics focus key; the Diagnostics section is the target.
    var focusY by remember { mutableStateOf<Float?>(null) }
    // IMP-073: system Back closes the inline Read-apps picker instead of popping Proactive.
    androidx.activity.compose.BackHandler(enabled = showReadApps) { showReadApps = false }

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

    var readOn by remember(context) { mutableStateOf(SettingsPrefs.getReadNotifications(context)) }
    val accessGranted = remember(context, refreshTick) {
        DeviceAccess.granted(context, PhoneAccess.NotificationAccess)
    }
    val runtime = remember { ProactiveRuntime.current() }
    val enabled by runtime?.enabled?.collectAsState() ?: remember { mutableStateOf(false) }
    val connected by runtime?.isConnected?.collectAsState() ?: remember { mutableStateOf(false) }

    // Diagnostics state (the old ProactiveDiagRoot body, inlined as sections).
    val diagnosticsOn = remember(context, refreshTick) { SettingsPrefs.getDiagnosticsLog(context) }
    val inbox by runtime?.inbox?.state?.collectAsState() ?: remember {
        mutableStateOf(com.example.shiina.core.proactive.NoticeInbox.Snapshot(emptyList(), 0, 0, 0))
    }
    val triage by runtime?.triageState?.collectAsState() ?: remember {
        mutableStateOf(com.example.shiina.notifications.TriageState())
    }
    val hints by runtime?.hints?.collectAsState() ?: remember {
        mutableStateOf(com.example.shiina.core.proactive.NoticeHints.State())
    }
    val allowed by runtime?.allowed?.state?.collectAsState() ?: remember { mutableStateOf(emptySet<String>()) }

    val target = remember(runtime, enabled) { if (enabled) runtime?.triageTarget() else null }
    val gate = TriageGate.of(true, target?.let(com.example.shiina.core.proactive.TriageConsent::of), target)
    val (tokens, calls) = remember(runtime, enabled, triage, refreshTick) {
        if (enabled && runtime != null) runtime.triageUsage() else 0L to 0L
    }
    val budgetOut = enabled && ProactiveBudget.exhausted(tokens, calls, ProactiveBudget.DEFAULT_DAILY_LIMIT) != null

    // Recorded read path: the listener's snapshot store only.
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

    val zone = remember { ZoneId.systemDefault() }
    val daysWithItems = remember(visible) {
        visible.groupBy { Instant.ofEpochMilli(it.postTimeMs).atZone(zone).toLocalDate() }
            .entries.sortedByDescending { it.key }
    }
    val watermarks = remember(context, refreshTick) { CatchUpWatermarksStore.load(context) }
    val catchUp = remember(visible, watermarks) {
        NotificationReadModel.catchUpGroups(visible, watermarks.enabledAtMs, watermarks.lastLockedAtMs)
    }
    val unseenHints = hints.list.filter { !it.seen }

    // IMP-194: digest prefs + preview/deliver state. Scheduling:
    // toggling the switch or editing either time re-arms the next slot
    // via PlanScheduler.rearmDigest (own PendingIntent, exact when
    // available); the alarm receiver posts the card at the slot.
    // Manual "Deliver … now" claims the slot ([DigestPrefs.tryClaimSlot],
    // shared lock with the alarm + runtime paths) BEFORE posting, so a
    // manual preview can never double-post with a scheduled card; the
    // post itself runs off the UI thread (the old runBlocking froze taps
    // on slow disk). A failed write leaves the slot claimed — honest, and
    // the next slot still fires; the note says the post failed.
    val digestPrefs = remember(context) { com.example.shiina.notifications.DigestPrefs(context) }
    var digestOn by remember(context, refreshTick) { mutableStateOf(digestPrefs.enabled) }
    var digestMorning by remember(context, refreshTick) { mutableStateOf(digestPrefs.morning) }
    var digestEvening by remember(context, refreshTick) { mutableStateOf(digestPrefs.evening) }
    var digestMorningInput by remember(context) { mutableStateOf(digestPrefs.morning) }
    var digestEveningInput by remember(context) { mutableStateOf(digestPrefs.evening) }
    var digestNote by remember { mutableStateOf<String?>(null) }
    var digestBusy by remember { mutableStateOf(false) }
    val digestNext = remember(digestOn, digestMorning, digestEvening, refreshTick) {
        if (digestOn) {
            com.example.shiina.notifications.ProactiveDigest.nextSlotMs(
                System.currentTimeMillis(), digestMorning, digestEvening, zone,
            )
        } else null
    }
    // Windowed to what arrived since the last delivered card, so the
    // preview (and a manual deliver) never re-lists what the previous
    // slot already showed all day.
    val digestRecords = remember(inbox, hints, refreshTick) {
        val flagged = hints.list.filter { !it.seen }.map { it.key }.toSet()
        com.example.shiina.notifications.ProactiveDigest.since(
            com.example.shiina.notifications.ProactiveDigest.lowPriority(inbox.records, flagged),
            digestPrefs.lastDeliveredMs,
        )
    }
    val digestScope = rememberCoroutineScope()
    fun deliverDigest(slot: com.example.shiina.notifications.ProactiveDigest.Slot) {
        if (digestBusy) return
        if (runtime == null) {
            digestNote = "Proactive runtime is not running — turn on Read notifications first."
            return
        }
        val text = com.example.shiina.notifications.ProactiveDigest.compose(slot, digestRecords) { pkg -> runCatching { val pm = context.packageManager; pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg) }
        if (text == null) { digestNote = "Nothing to digest yet — no low-priority notifications since the last digest."; return }
        val now = System.currentTimeMillis()
        val day = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toEpochDay()
        // Claim first (exactly once, shared lock): a scheduled alarm or the
        // runtime catch-up racing this tap now finds the slot already
        // stamped and posts nothing; a second manual tap is refused too.
        if (!digestPrefs.tryClaimSlot(slot, day, now)) {
            digestNote = "${slot.label} was already delivered today — nothing new to post."
            refreshTick++
            return
        }
        digestBusy = true
        digestNote = "Posting ${slot.label.lowercase()}…"
        digestScope.launch {
            try {
                // Reuse the hint-talk writer: one grouped card in today's talk.
                // NoticeTalks.post is synchronous disk I/O; run it off Main.
                val id = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    com.example.shiina.notifications.NoticeTalks(context).post(text, slot.label, now)
                }
                digestNote = "Digest posted to chat (conversation $id). Low-priority items stay in the inbox until you open them."
            } catch (e: Exception) {
                digestNote = "Digest could not be posted: ${e.javaClass.simpleName}. The slot stays marked delivered so it cannot post twice; the next digest still fires."
            } finally {
                digestBusy = false
                refreshTick++
            }
        }
    }

    PlainPage(title = "Read notifications", onBack = onBack, focusKey = focusKey, focusTargetY = focusY) {
        // ---------------------------------------------------------- what this is
        GroupLabel("What this is")
        GroupCard {
            ListRow(
                "Proactive notices",
                subtitle = "When on, Shiina can surface things from your notifications without you asking. " +
                    "The producer row below is this process's live runtime state.",
                first = true, chevron = false,
            )
        }

        // ------------------------------------------------------------- switches
        GroupLabel("Switches")
        GroupCard {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Read notifications", style = ShiinaType.Body, color = c.ink)
                    Text(
                        "Summarise notifications. Grant Notification access (below) first.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
                ShiinaSwitch(readOn, onCheckedChange = { on ->
                    readOn = on
                    // Same write/transition the old TogglePage handler did:
                    // persist the choice; the runtime owns the transition
                    // (on = preselect + watch, off = P193 cleanup).
                    // IMP-156: when turning ON, ensureStarted builds the
                    // runtime first (it may never have been built in this
                    // process — the flag was off at launch) instead of
                    // no-op-ing on a null current().
                    SettingsPrefs.setReadNotifications(context, on)
                    if (on) {
                        ProactiveRuntime.ensureStarted(context).setEnabled(true)
                    } else {
                        runtime?.setEnabled(false)
                    }
                })
            }
        }

        // --------------------------------------------------------------- access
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

        // ------------------------------------------------------------ read apps
        GroupLabel("Read apps")
        GroupCard(
            note = if (runtime == null)
                "No proactive runtime runs in this process, so there is no read-apps list to edit yet. It starts with Read notifications on."
            else "Only these apps' notifications are read. Unchecking an app drops what was already taken from it.",
        ) {
            ListRow(
                title = "Choose apps to read",
                subtitle = if (allowed.isEmpty())
                    "None chosen. Tap to pick."
                else "${allowed.size} app(s) chosen. Tap to change.",
                value = if (allowed.isEmpty()) "None chosen" else allowed.size.toString(),
                first = true,
            ) { showReadApps = true }
            if (allowed.isEmpty()) {
                ListRow("None chosen", subtitle = "No app is whitelisted for proactive reading yet.", chevron = false)
            } else {
                allowed.sorted().forEach { pkg ->
                    ListRow(appLabelOf(pkg), subtitle = pkg, chevron = false)
                }
            }
        }
        if (showReadApps) {
            ReadAppsPicker(
                runtime = runtime,
                onClose = { showReadApps = false },
            )
        }

        // ------------------------------------------------------------- producer
        GroupLabel("Producer")
        GroupCard {
            ListRow(
                "Notice producer",
                subtitle = when {
                    runtime == null -> "No proactive runtime runs in this process right now, so no notices are produced. It starts with Read notifications on."
                    enabled && connected -> "Runtime is enabled and its notification listener is connected in this process."
                    enabled -> "Runtime is enabled, but its notification listener is not connected in this process."
                    else -> "A runtime exists in this process but is disabled (Read notifications off)."
                },
                value = when {
                    runtime == null -> "No runtime"
                    enabled && connected -> "On"
                    enabled -> "Not bound"
                    else -> "Off"
                },
                first = true, chevron = false,
            )
        }

        // ---------------------------------------------------------- diagnostics
        GroupLabel("Diagnostics", modifier = Modifier.settingsFocus("diagnostics", focusKey) { focusY = it })
        GroupCard {
            ListRow(
                "Listener",
                value = when {
                    runtime == null -> "No runtime"
                    connected -> "Connected"
                    !accessGranted -> "Not authorized"
                    else -> "Not bound"
                },
                first = true, chevron = false,
            )
            ListRow("Read notifications", value = if (readOn) "On" else "Off", chevron = false)
            ListRow(
                "Notification access (system)",
                value = if (accessGranted) "Granted" else "Not granted",
                chevron = false,
            )
            ListRow("Received today · kept", value = "${inbox.received} · ${inbox.kept}", chevron = false)
            ListRow("Inbox now", value = inbox.records.size.toString(), chevron = false)
            ListRow(
                "Budget used today",
                subtitle = "Tokens ${fmtNum(tokens)} of ${fmtNum(ProactiveBudget.DEFAULT_DAILY_LIMIT)} · calls ${calls.toInt()} of ${ProactiveBudget.callLimit(ProactiveBudget.DEFAULT_DAILY_LIMIT).toInt()}",
                value = if (budgetOut) "Used up" else "Available",
                chevron = false,
            )
            ListRow(
                "Flagged feedback",
                subtitle = "Seen ${hints.seenTotal} · handled unseen ${hints.dismissedUnseenTotal}",
                chevron = false,
            )
            ListRow("Diagnostics log", value = if (diagnosticsOn) "On" else "Off", chevron = false)
        }
        GroupLabel("Triage")
        GroupCard(
            note = when {
                runtime == null -> "No proactive runtime runs in this process, so there are no triage counts to show. It starts with Read notifications on."
                gate == TriageGate.NoModel -> "Triage is on but no model is configured, so nothing is sent. Pick a provider under Models."
                gate == TriageGate.NeedsConsent -> "Triage needs its consent check against the current model before it can send."
                else -> "pending ${triage.counts.pending + triage.counts.sending} · judged ${triage.counts.judged} · failed ${triage.counts.failed} · cooling ${triage.counts.cooling}"
            },
        ) {
            ListRow(
                "Status",
                value = triageStatusLine(triage.status),
                first = true, chevron = false,
            )
            if (triage.counts.failed > 0 || triage.status == TriageStatus.Unreachable) {
                ListRow(
                    "Retry failed triage",
                    subtitle = "Spends exactly one more attempt per failed batch.",
                    onClick = {
                        runtime?.retryTriage()
                    },
                )
            }
            ListRow(
                "Sensitive inferences",
                subtitle = "Health, finance, religion, politics, orientation and relationship inferences are never kept (P193).",
                value = "Never kept",
                chevron = false,
            )
            ListRow(
                "Off-state cleanup",
                subtitle = "Turning Read notifications off deletes the inbox, triage results, dedup table and hints (P193).",
                value = if (readOn) "Armed" else "Done",
                chevron = false,
            )
        }
        GroupLabel("Recent inbox")
        GroupCard {
            val latest = inbox.records.asReversed().take(20)
            if (latest.isEmpty()) {
                ListRow("Empty", subtitle = "Nothing in the in-memory inbox right now.", first = true, chevron = false)
            } else {
                latest.forEachIndexed { i, r ->
                    Column(
                        Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text(
                            "${appLabelOf(r.packageName)} · ${timeOf(r.postedAtMs)}",
                            style = ShiinaType.Caption, color = c.ink3,
                        )
                        if (r.title.isNotBlank()) {
                            Text(r.title, style = ShiinaType.Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        val earlier = inbox.history[r.key].orEmpty().dropLast(1)
                        earlier.takeLast(5).forEach { line ->
                            Text(line.text, style = ShiinaType.Caption, color = c.ink3, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (r.said.isNotBlank()) {
                            Text(r.said, style = ShiinaType.Body, color = c.ink2, maxLines = 6, overflow = TextOverflow.Ellipsis)
                        }
                        if (enabled) triageLabel(triage.marks, r)?.let { tag ->
                            Text(tag, style = ShiinaType.Caption, color = c.ink3, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (i < latest.lastIndex) {
                        androidx.compose.foundation.layout.Box(
                            Modifier.padding(horizontal = 16.dp).size(1.dp),
                        )
                    }
                }
            }
        }

        // ----------------------------------------------------------- needs you
        GroupLabel("Needs you")
        GroupCard(
            note = when {
                runtime == null -> "No proactive runtime in this process yet (it starts when Read notifications is on). Flagged items appear here once light-model triage runs."
                !readOn -> "Proactive reading is off, so nothing is being flagged. Turn on Read notifications to start triage."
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
                        title = appLabelOf(h.packageName),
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

        // -------------------------------------------------------------- digest
        // IMP-194: morning/evening digest controls. Delivery writes one grouped
        // card via NoticeTalks (same writer as hint talk); scheduling marks are
        // persisted so a slot fires once per day when the page/runtime checks.
        GroupLabel("Digest briefing")
        GroupCard(note = "Low-priority recorded notifications grouped into a morning/evening card instead of waking you per message. Flagged (worth a look) items stay out of the digest.") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Proactive digest", style = ShiinaType.Body, color = c.ink)
                    Text(
                        if (digestOn) {
                            "Morning ${digestMorning} · Evening ${digestEvening}" + (digestNext?.let { " · Next ${com.example.shiina.notifications.ProactiveDigest.formatNext(it, zone)}" } ?: "")
                        } else {
                            "Off. Morning ${digestMorning} · Evening ${digestEvening}"
                        },
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
                ShiinaSwitch(digestOn, onCheckedChange = { on ->
                    digestOn = on; digestPrefs.enabled = on; refreshTick++
                    runCatching { com.example.shiina.tasks.PlanScheduler.rearmDigest(context) }
                })
            }
            ListRow("Morning digest time", subtitle = "Tap to cycle presets, or type HH:mm below", value = digestMorning, chevron = false) {
                val presets = listOf("07:00", "08:00", "09:00")
                val next = presets[(presets.indexOf(digestMorning) + 1).mod(presets.size)]
                digestMorning = next; digestMorningInput = next; digestPrefs.morning = next; refreshTick++
                runCatching { com.example.shiina.tasks.PlanScheduler.rearmDigest(context) }
            }
            ListRow("Evening digest time", subtitle = "Tap to cycle presets, or type HH:mm below", value = digestEvening, chevron = false) {
                val presets = listOf("18:00", "20:00", "21:00", "22:00")
                val next = presets[(presets.indexOf(digestEvening) + 1).mod(presets.size)]
                digestEvening = next; digestEveningInput = next; digestPrefs.evening = next; refreshTick++
                runCatching { com.example.shiina.tasks.PlanScheduler.rearmDigest(context) }
            }
            RulesTextField("Morning digest time (HH:mm)", digestMorningInput) { digestMorningInput = it }
            RulesTextField("Evening digest time (HH:mm)", digestEveningInput) { digestEveningInput = it }
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(
                    if (digestBusy) "Posting digest…" else "Deliver morning digest now",
                    style = ShiinaType.Label,
                    color = if (digestBusy) c.ink3 else c.accent,
                    modifier = Modifier.clickable(enabled = !digestBusy) { deliverDigest(com.example.shiina.notifications.ProactiveDigest.Slot.MORNING) }.padding(horizontal = 8.dp, vertical = 10.dp),
                )
                Text(
                    if (digestBusy) "Posting digest…" else "Deliver evening digest now",
                    style = ShiinaType.Label,
                    color = if (digestBusy) c.ink3 else c.accent,
                    modifier = Modifier.clickable(enabled = !digestBusy) { deliverDigest(com.example.shiina.notifications.ProactiveDigest.Slot.EVENING) }.padding(horizontal = 8.dp, vertical = 10.dp),
                )
            }
            ShiinaButton(
                text = "Save digest times",
                onClick = {
                    // Honest validation: an unparsable time keeps the last
                    // valid value and says so instead of silently storing junk.
                    val m = com.example.shiina.notifications.ProactiveDigest.parseTime(digestMorningInput)
                    val e = com.example.shiina.notifications.ProactiveDigest.parseTime(digestEveningInput)
                    if (m == null || e == null) {
                        digestNote = "Digest times must look like HH:mm (e.g. 08:00). Kept the last valid times."
                        digestMorningInput = digestMorning
                        digestEveningInput = digestEvening
                    } else if (m == e) {
                        digestNote = "Morning and evening digest times must differ. Kept the last valid times."
                        digestMorningInput = digestMorning
                        digestEveningInput = digestEvening
                    } else {
                        digestMorning = digestMorningInput.trim()
                        digestEvening = digestEveningInput.trim()
                        digestPrefs.morning = digestMorning
                        digestPrefs.evening = digestEvening
                        digestNote = "Digest times saved: morning $digestMorning, evening $digestEvening."
                        runCatching { com.example.shiina.tasks.PlanScheduler.rearmDigest(context) }
                    }
                    refreshTick++
                },
                large = false,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            )
            val preview = remember(digestRecords) {
                com.example.shiina.notifications.ProactiveDigest.compose(
                    com.example.shiina.notifications.ProactiveDigest.Slot.MORNING, digestRecords.take(3),
                ) { pkg -> pkg }
            }
            if (preview != null) {
                Text(preview, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            } else {
                Text(
                    "No digest preview — nothing recorded yet. The scheduled briefing still posts an honest empty card at ${digestMorning} / ${digestEvening}.",
                    style = ShiinaType.Caption, color = c.ink2,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (digestNote != null) {
                Text(digestNote!!, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            }
        }
        GroupLabel("Digest")
        GroupCard(note = "Counts are over notifications the listener actually recorded. Model-made daily/weekly/monthly digests have no producer in this build yet, so no digest text is shown.") {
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
                        text = day.format(DAY_HEADING_FMT),
                        style = ShiinaType.Label,
                        color = c.ink3,
                        modifier = Modifier.padding(start = 16.dp, top = 10.dp, bottom = 2.dp),
                    )
                    items.groupBy { it.packageName }.entries
                        .sortedByDescending { e -> e.value.size }
                        .forEachIndexed { j, (pkg, appItems) ->
                            ListRow(
                                title = appLabelOf(pkg),
                                subtitle = "${appItems.size} recorded · last ${TIME_FMT.format(Instant.ofEpochMilli(appItems.maxOf { it.postTimeMs }).atZone(zone))}",
                                first = i == 0 && j == 0,
                                chevron = false,
                            )
                        }
                }
            }
        }

        // ------------------------------------------------- while you were away
        GroupLabel("While you were away")
        GroupCard(
            note = if (watermarks.known)
                "Grouped with core CatchUp over recorded notifications posted after both watermarks. Counts are real recorded items."
            else "Grouping uses core CatchUp over recorded items only. It needs two watermarks: when Read notifications was turned on (stamped when you turn it on) and when the phone was last locked (stamped by the runtime when the screen locks). This stays empty until both exist — counts are never guessed.",
        ) {
            if (!watermarks.known || catchUp.isEmpty()) {
                ListRow(
                    title = "Nothing to catch up on",
                    subtitle = if (watermarks.known)
                        "No recorded notifications were posted after the catch-up watermarks."
                    else "Catch-up watermarks are not set yet.",
                    icon = ShiinaIcons.Clock,
                    first = true,
                    chevron = false,
                )
            } else {
                catchUp.forEachIndexed { i, (pkg, items) ->
                    ListRow(
                        title = appLabelOf(pkg),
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
        GroupCard(note = "Saved on this device. Enforced while notifications arrive (the watcher drops muted apps/keywords and quiet-hours arrivals) and as the read-time filter over the recorded list below.") {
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
                    color = c.ink,
                    modifier = Modifier.weight(1f),
                )
                val filterOn = rules.mutedPackages.isNotEmpty() || rules.mutedKeywords.isNotEmpty() || rules.quietHoursOn
                ShiinaSwitch(filterOn, onCheckedChange = { enabledRules ->
                    val next = if (enabledRules) rules else NotificationRules(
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
                    color = c.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        }

        // ----------------------------------------------------------- recorded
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
                        text = "${appLabelOf(pkg)} · ${items.size}",
                        style = ShiinaType.Label,
                        color = c.ink3,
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
        FooterNote("Read through ShiinaNotificationListener.snapshot() only. Nothing here is invented, and clearing the system shade does not rewrite this list.")
        FooterNote("The switch above is the same persisted choice the old toggle wrote; turning it off runs the off-state cleanup.")
    }
}

/**
 * Checklist #85: the read-apps picker — the affordance the "None chosen" row
 * lacked. Candidate packages are the ones with recorded notifications plus
 * the currently whitelisted ones (never an invented app list); toggling
 * routes through [ProactiveRuntime.setAppReading], the runtime's own entry
 * (unchecking drops that app's inbox marks immediately). Inline section of
 * the one page, not a second route.
 */
@Composable
private fun ReadAppsPicker(runtime: ProactiveRuntime?, onClose: () -> Unit) {
    val context = LocalContext.current
    val allowed by runtime?.allowed?.state?.collectAsState() ?: remember { mutableStateOf(emptySet<String>()) }
    val snapshot = remember(context) {
        if (ShiinaNotificationListener.isEnabled()) ShiinaNotificationListener.snapshot() else emptyList()
    }
    val candidates = remember(snapshot, allowed) {
        (allowed + snapshot.map { it.packageName }).sorted()
    }
    var saveFailed by remember { mutableStateOf(false) }

    GroupLabel("Apps to read")
    GroupCard(
        note = "Only apps checked here are read. Unchecking drops what was already taken from that app. " +
            "Apps that have posted notifications appear here; the automatic pick (default SMS app, then message-class apps) runs until you edit this list.",
    ) {
        if (candidates.isEmpty()) {
            ListRow(
                "No apps yet",
                subtitle = "Apps with recorded notifications will appear here to choose from.",
                first = true, chevron = false,
            )
        } else {
            candidates.forEachIndexed { i, pkg ->
                val reading = pkg in allowed
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(appLabelOf(pkg), style = ShiinaType.Body, color = LocalShiinaColors.current.ink)
                        Text(pkg, style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3)
                    }
                    ShiinaSwitch(reading, onCheckedChange = { on ->
                        saveFailed = runtime?.setAppReading(pkg, on) == false
                    })
                }
                if (i == 0 && saveFailed) {
                    Text(
                        "That change could not be saved (storage full). Choose again.",
                        style = ShiinaType.Caption, color = LocalShiinaColors.current.bad,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        ShiinaButton(
            text = "Done",
            onClick = onClose,
            large = false,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun RulesTextField(label: String, value: String, onChange: (String) -> Unit) {
    val c = LocalShiinaColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(label, style = ShiinaType.Caption, color = c.ink3)
        BasicTextField(
            cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = ShiinaType.Body.copy(color = c.ink),
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
    }
}

private fun fmtNum(v: Long): String = String.format(Locale.US, "%,d", v)

private fun timeOf(ms: Long): String =
    java.time.format.DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
        .format(java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()))

private fun triageStatusLine(status: TriageStatus): String = when (status) {
    TriageStatus.Off -> "Off"
    TriageStatus.Paused -> "Paused"
    TriageStatus.NoModel -> "No model"
    TriageStatus.NeedsConsent -> "Needs consent"
    TriageStatus.Unreachable -> "Model unreachable — retrying later"
    TriageStatus.Locked -> "Device locked"
    TriageStatus.Busy -> "Busy"
    TriageStatus.TokensUsedUp -> "Token budget used up"
    TriageStatus.CallsUsedUp -> "Call budget used up"
    TriageStatus.Waiting -> "Waiting"
    TriageStatus.Sending -> "Sending"
    TriageStatus.Idle -> "Idle"
}

/** One record's triage label: decision (+ newer-content note) · reason or built-in note. Plain text. */
private fun triageLabel(marks: Map<String, TriageMark>, r: com.example.shiina.core.proactive.NoticeRecord): String? {
    val any = marks[r.key] ?: return null
    if (any.postedAtMs != r.postedAtMs) {
        return when (any) {
            is TriageMark.Done -> verdictLabel(any.verdict, "newer content — will re-judge")
            is TriageMark.Failed -> "failed · newer content — will re-judge"
        }
    }
    if (any is TriageMark.Failed) return "failed"
    return verdictLabel((any as TriageMark.Done).verdict, null)
}

private fun verdictLabel(v: com.example.shiina.core.proactive.TriageVerdict, hint: String?): String {
    val decision = when (v.decision) {
        TriageDecision.Ignore -> "ignore"
        TriageDecision.Remember -> "remember"
        TriageDecision.Surface -> "surface"
    }
    val why = when (v.note) {
        TriageNote.NoVerdict -> "no verdict given"
        TriageNote.SurfaceCapped -> "daily surface cap for this app reached"
        null -> v.reason
    }
    return listOfNotNull(decision, hint, why.takeIf { it.isNotBlank() }).joinToString(" · ")
}

@Composable
private fun appLabelOf(pkg: String): String {
    val context = LocalContext.current
    return remember(pkg) {
        runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }
}
