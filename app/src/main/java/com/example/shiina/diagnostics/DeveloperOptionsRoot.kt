package com.example.shiina.diagnostics

import androidx.compose.foundation.layout.Column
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
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * P234 developer options — NEW diagnostics root (mount contract: the host
 * calls `DeveloperOptionsRoot(onBack = ...)` from its settings nav).
 *
 * Every switch is persisted immediately to `filesDir/diag/dev-options.json`
 * via [DevOptionsStore] and loaded back on entry, so the toggles are real.
 * HONEST SCOPE (also printed under each row): preference-only until host code
 * reads them. No host code reads these keys yet — ChatLoopRunner does not
 * consult [DevOptions.verboseLoopLog] / [DevOptions.recordRunHistory], and no
 * location code consults [DevOptions.mockLocationEnabled]. Wiring those read
 * sites is host work, listed in the wave report.
 */
@Composable
fun DeveloperOptionsRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var options by remember(context) { mutableStateOf(DevOptionsStore.load(context)) }

    fun update(next: DevOptions) {
        options = next
        DevOptionsStore.save(context, next)
    }

    PlainPage(title = "Developer options", onBack = onBack) {
        GroupLabel("Logging & runs")
        GroupCard(note = "Preference only — saved to diag/dev-options.json; the chat loop does not read either switch yet, so flipping them changes no behavior today.") {
            ListRow(
                title = "Verbose loop log",
                subtitle = "Would mirror every chat-loop event into DiagLog.",
                first = true, chevron = false,
                trailing = {
                    ShiinaSwitch(
                        checked = options.verboseLoopLog,
                        onCheckedChange = { on -> update(options.copy(verboseLoopLog = on)) },
                    )
                },
            )
            ListRow(
                title = "Record run history",
                subtitle = "Would let ChatLoopRunner write each finished run to RunRecordStore.",
                chevron = false,
                trailing = {
                    ShiinaSwitch(
                        checked = options.recordRunHistory,
                        onCheckedChange = { on -> update(options.copy(recordRunHistory = on)) },
                    )
                },
            )
        }

        GroupLabel("Device")
        GroupCard(note = "Preference only — no code reads this today; Android mock-location providers are untouched.") {
            ListRow(
                title = "Mock location",
                subtitle = "Saved preference only (off by default).",
                first = true, chevron = false,
                trailing = {
                    ShiinaSwitch(
                        checked = options.mockLocationEnabled,
                        onCheckedChange = { on -> update(options.copy(mockLocationEnabled = on)) },
                    )
                },
            )
            ListRow(
                title = "Capture screenshots for runs",
                subtitle = "Would attach a screenshot to each stored run record.",
                chevron = false,
                trailing = {
                    ShiinaSwitch(
                        checked = options.captureScreenshotsForRuns,
                        onCheckedChange = { on -> update(options.copy(captureScreenshotsForRuns = on)) },
                    )
                },
            )
        }

        Column(Modifier.padding(horizontal = 4.dp)) {
            Text(
                "Stored in diag/dev-options.json (filesDir). Defaults: verbose loop log off, run-history recording on, mock location off, screenshots off.",
                style = ShiinaType.Caption, color = c.ink3,
            )
        }
        FooterNote("These switches take effect only when host code starts reading diag/dev-options.json.")
    }
}
