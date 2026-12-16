package com.example.shiina.settings2

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.shiina.core.model.usage.ProactiveBudget
import com.example.shiina.core.proactive.TriageDecision
import com.example.shiina.core.proactive.TriageGate
import com.example.shiina.core.proactive.TriageMark
import com.example.shiina.core.proactive.TriageNote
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
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import java.util.Locale

/**
 * P227 Proactive destination — settings2 root, MOUNTED as
 * `Feature.NOTIFICATIONS` (`settings/FeaturePages.kt`), superseding the old
 * plain toggle: the switch below writes the same persisted choice and drives
 * the same runtime transition (off = P193 cleanup), and the diagnostics
 * entry opens [ProactiveDiagRoot].
 *
 * Reads the real switches that gate it today:
 * [SettingsPrefs.getReadNotifications] (the persisted "Read notifications"
 * choice the live toggle writes) and the live notification-access grant from
 * [DeviceAccess]. The producer row reads the LIVE [ProactiveRuntime.current]
 * instance (the same source [ProactiveDiagRoot] uses): when a runtime runs in
 * this process it reports its real enabled/connected state; when none runs,
 * the row says so — it never claims "not wired" while a runtime exists, and
 * never claims notices while none does. Learn digests still have no producer
 * (see [ProactiveDiagRoot]).
 */
@Composable
fun ProactiveRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var showDiag by remember { mutableStateOf(false) }
    if (showDiag) {
        ProactiveDiagRoot(onBack = { showDiag = false })
        return
    }
    var readOn by remember(context) { mutableStateOf(SettingsPrefs.getReadNotifications(context)) }
    val accessGranted = remember(context) { DeviceAccess.granted(context, PhoneAccess.NotificationAccess) }
    val runtime = remember { ProactiveRuntime.current() }
    val enabled by runtime?.enabled?.collectAsState() ?: remember { mutableStateOf(false) }
    val connected by runtime?.isConnected?.collectAsState() ?: remember { mutableStateOf(false) }

    PlainPage(title = "Proactive", onBack = onBack) {
        GroupLabel("What this is")
        GroupCard {
            ListRow(
                "Proactive notices",
                subtitle = "When on, Shiina can surface things from your notifications without you asking. " +
                    "The producer row below is this process's live runtime state.",
                first = true, chevron = false,
            )
        }
        GroupLabel("Switches")
        GroupCard {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Read notifications", style = ShiinaType.Body, color = c.ink)
                    Text(
                        "Summarise notifications. Grant Notification access in Permissions first.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
                ShiinaSwitch(readOn, onCheckedChange = { on ->
                    readOn = on
                    // Same write/transition the old TogglePage handler did:
                    // persist the choice, runtime owns off-state cleanup.
                    SettingsPrefs.setReadNotifications(context, on)
                    runtime?.setEnabled(on)
                })
            }
            ListRow(
                "Notification access (system)",
                value = if (accessGranted) "Granted" else "Not granted",
                chevron = false,
            )
        }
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
        GroupLabel("Diagnostics")
        GroupCard {
            ListRow(
                "Notification diagnostics",
                subtitle = "Producer counts, triage log and off-state cleanup state",
                chevron = true, first = true,
            ) { showDiag = true }
        }
        FooterNote("The switch above is the same persisted choice the old toggle wrote; turning it off runs the off-state cleanup. Notification access itself is granted in Permissions.")
    }
}

/**
 * P227/P193 ProactiveDiag destination — diagnostics over the LIVE producer
 * (Shiina `ProactiveDiagScreen`, minus LearnRunner counts which Shiina has no
 * producer for yet, said plainly below).
 *
 * Everything reads [ProactiveRuntime.current] — never builds one: with no
 * runtime in this process the page says exactly that. When it exists:
 * listener state (connected / unauthorized / unbound), today's inbox
 * counts, proactive budget usage, hint feedback, triage status/counts,
 * retry-failed action, sensitive-inference state (P193: never produced,
 * Shiina LearnRunner runs with `sensitive = { false }`), and the newest 20
 * inbox records with their triage labels (reason as plain text).
 */
@Composable
fun ProactiveDiagRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    val runtime = remember { ProactiveRuntime.current() }
    var refreshTick by remember { mutableStateOf(0) }

    val readOn = remember(context, refreshTick) { SettingsPrefs.getReadNotifications(context) }
    val diagnosticsOn = remember(context, refreshTick) { SettingsPrefs.getDiagnosticsLog(context) }
    val accessGranted = remember(context, refreshTick) {
        DeviceAccess.granted(context, PhoneAccess.NotificationAccess)
    }

    val connected by runtime?.isConnected?.collectAsState() ?: remember { mutableStateOf(false) }
    val enabled by runtime?.enabled?.collectAsState() ?: remember { mutableStateOf(false) }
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

    PlainPage(title = "Proactive diagnostics", onBack = onBack) {
        GroupLabel("State")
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
                        refreshTick++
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
            ListRow(
                "Learn digests",
                subtitle = "Daily/weekly/monthly learn digests have no producer in this build yet; counts above never claim them.",
                value = "Not wired",
                chevron = false,
            )
        }

        GroupLabel("Read apps")
        GroupCard {
            if (allowed.isEmpty()) {
                ListRow("None chosen", subtitle = "No app is whitelisted for proactive reading yet.", first = true, chevron = false)
            } else {
                allowed.sorted().forEachIndexed { i, pkg ->
                    ListRow(appLabelOf(pkg), subtitle = pkg, first = i == 0, chevron = false)
                }
            }
        }

        GroupLabel("Recent inbox")
        GroupCard {
            val latest = inbox.records.asReversed().take(20)
            if (latest.isEmpty()) {
                ListRow("Empty", subtitle = "Nothing in the in-memory inbox right now.", first = true, chevron = false)
            } else {
                latest.forEachIndexed { i, r ->
                    androidx.compose.foundation.layout.Column(
                        Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text(
                            "${appLabelOf(r.packageName)} · ${timeOf(r.postedAtMs)}",
                            style = ShiinaType.Caption, color = colors.ink3,
                        )
                        if (r.title.isNotBlank()) {
                            Text(r.title, style = ShiinaType.Body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        val earlier = inbox.history[r.key].orEmpty().dropLast(1)
                        earlier.takeLast(5).forEach { line ->
                            Text(line.text, style = ShiinaType.Caption, color = colors.ink3, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        if (r.said.isNotBlank()) {
                            Text(r.said, style = ShiinaType.Body, color = colors.ink2, maxLines = 6, overflow = TextOverflow.Ellipsis)
                        }
                        if (enabled) triageLabel(triage.marks, r)?.let { tag ->
                            Text(tag, style = ShiinaType.Caption, color = colors.ink3, maxLines = 2, overflow = TextOverflow.Ellipsis)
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
        FooterNote("Read live from this phone; nothing is simulated here. Counts never show notification text.")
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
