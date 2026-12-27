package com.example.shiina.selfcheck

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.DisposableEffect
import com.example.shiina.setup.rememberAccessRows
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.shiina.setup.readinessGroups
import com.example.shiina.setup.readinessPercent
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * P102/P233 — self-check screen. Runs [SelfCheckRunner] once when the screen
 * is composed (a "Run again" button re-runs it) and renders one row per real
 * check: status word from the actual result, detail string from the real
 * call. The overall line (`pass · partial · failed · skipped` counts from
 * [SelfCheckSummary]) leads the list; SKIPPED/UNKNOWN rows say why the
 * check could not run; there is no "all good" summary row.
 *
 * Actions:
 * - "Copy diagnostics" — real: writes [SelfCheckRunner.reportText] to the
 *   system clipboard via [ClipboardManager] and confirms with the row
 *   count it copied. No network, no clipboard-read.
 * - "Report on GitHub" — real by default: opens
 *   [SelfCheckRunner.githubIssueUrl] (the repo's new-issue page with the
 *   report prefilled as the body) via ACTION_VIEW. A host may still
 *   supply [onReport] to intercept (e.g. in-app handling); it receives
 *   the same plain-text report Copy puts on the clipboard.
 * - IMP-094: FAIL/PARTIAL rows with a fix intent show a "Fix" action (the
 *   whole row taps through too) opening the relevant system page, and the
 *   checks re-run on ON_RESUME so returning from that page flips the row.
 */
@Composable
fun SelfCheckRoot(
    onBack: () -> Unit,
    onReport: ((String) -> Unit)? = null,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var runId by remember { mutableStateOf(0) }
    // IMP-028: self-check probes (binder/file reads) run off Main.
    val rows by produceState(initialValue = emptyList(), context, runId) {
        value = withContext(Dispatchers.IO) { SelfCheckRunner.run(context) }
    }
    var copiedNote by remember { mutableStateOf<String?>(null) }
    // IMP-163: the readiness dashboard shares the setup page's live rows;
    // re-reading on resume keeps the score current after returning from a
    // system settings page.
    val accessRows = rememberAccessRows()
    val lifecycleOwner = LocalLifecycleOwner.current
    // Keyed on the owner only (IMP-094): keying on runId would dispose and
    // re-add the observer on every bump, and a RESUMED lifecycle replays
    // ON_RESUME to a new observer — an endless re-run loop. Owner-only fires
    // once on entry (like rememberAccessRows) and once per real resume.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) runId++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun diagnosticsText(): String = SelfCheckRunner.reportText(rows)

    fun copyDiagnostics() {
        val text = diagnosticsText()
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard == null) {
            copiedNote = "Clipboard is unavailable on this device, so diagnostics were not copied."
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("Shiina self-check", text))
        copiedNote = "Copied ${rows.size} self-check row(s) to the clipboard."
    }

    PlainPage(title = "Self-check", onBack = onBack) {
        val summary = SelfCheckSummary.of(rows)
        Text(
            "Overall: ${summary.verdict.name.lowercase()} (${summary.line()}). " +
                "Each row below is one real check run on this phone just now. " +
                "Pass means the check succeeded, partial means it ran but only partly, " +
                "failed means the real call reported the off/problem state, " +
                "skipped means the check itself could not run (the detail says why).",
            style = ShiinaType.Caption, color = c.ink3,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        // IMP-163 Readiness Dashboard: score % plus checks grouped by the
        // capability they enable, above the full self-check list.
        val percent = readinessPercent(accessRows)
        Text(
            "Ready: $percent%",
            style = ShiinaType.Title, color = c.ink, modifier = Modifier.padding(vertical = 4.dp),
        )
        readinessGroups(accessRows).forEach { group ->
            GroupLabel("${group.capability.label} · ${group.granted} of ${group.total} ready")
            GroupCard {
                group.rows.forEachIndexed { idx, row ->
                    // IMP-113: Partial (selected-photos-only media) shows "Partial", not "Off".
                    val (value, tone) = when (row.state) {
                        com.example.shiina.setup.AccessState.On -> "On" to ValueTone.Ok
                        com.example.shiina.setup.AccessState.Partial -> "Partial" to ValueTone.Ok
                        else -> "Off" to ValueTone.Warn
                    }
                    ListRow(
                        title = row.requirement.title,
                        subtitle = row.requirement.subtitle,
                        first = idx == 0,
                        showIcon = false,
                        chevron = false,
                        value = value,
                        valueTone = tone,
                    )
                }
            }
        }
        GroupLabel("Checks")
        GroupCard {
            rows.forEachIndexed { idx, row ->
                val (value, tone) = when (row.status) {
                    SelfCheckStatus.PASS -> "Pass" to ValueTone.Ok
                    SelfCheckStatus.FAIL -> "Fail" to ValueTone.Bad
                    SelfCheckStatus.PARTIAL -> "Partial" to ValueTone.Warn
                    SelfCheckStatus.UNKNOWN -> "Unknown" to ValueTone.Warn
                    SelfCheckStatus.SKIPPED -> "Skipped" to ValueTone.Plain
                }
                val fixIntent = row.fixIntent
                val actionable = SelfCheckRunner.showsFix(row.status, fixIntent != null)
                ListRow(
                    title = row.title,
                    subtitle = row.detail,
                    first = idx == 0,
                    showIcon = false,
                    chevron = false,
                    value = value,
                    valueTone = tone,
                    // IMP-094: FAIL/PARTIAL rows are actionable — tapping the
                    // row (or its Fix label) opens the fix page; ON_RESUME
                    // above re-runs the checks on return.
                    onClick = if (actionable) {
                        { runCatching { context.startActivity(fixIntent) } }
                    } else {
                        null
                    },
                    trailing = {
                        if (actionable) {
                            Text(
                                "Fix",
                                style = ShiinaType.Caption,
                                color = c.accent,
                                modifier = Modifier.clickable {
                                    runCatching { context.startActivity(fixIntent) }
                                }.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    },
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        // Checklist #73: one card for the three page actions (was three
        // stacked full-width buttons). Handlers/copy unchanged.
        GroupCard {
            ShiinaButton(text = "Run again", onClick = {
                runId += 1
                copiedNote = null
            }, large = false)
            Spacer(Modifier.height(8.dp))
            ShiinaButton(text = "Copy diagnostics", onClick = { copyDiagnostics() }, large = false)
            if (copiedNote != null) {
                Text(
                    copiedNote!!, style = ShiinaType.Caption, color = c.ink2,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            ShiinaButton(
                text = "Report on GitHub",
                onClick = {
                    if (onReport != null) {
                        onReport.invoke(diagnosticsText())
                    } else {
                        val url = SelfCheckRunner.githubIssueUrl(diagnosticsText())
                        runCatching {
                            context.startActivity(
                                android.content.Intent(
                                    android.content.Intent.ACTION_VIEW,
                                    android.net.Uri.parse(url),
                                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                    }
                },
                large = false,
            )
            Text(
                "Opens the Shiina repository's new-issue page with this report prefilled. Nothing is posted until you submit it there.",
                style = ShiinaType.Caption, color = c.ink3,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
        FooterNote("Checks read this app's own state only (PackageManager, ProviderStore count, DeviceAccess booleans, StatFs, Settings.Secure, installed TTS engines). No keys, messages, or network are involved.")
    }
}
