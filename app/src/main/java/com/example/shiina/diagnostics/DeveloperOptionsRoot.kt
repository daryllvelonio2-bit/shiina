package com.example.shiina.diagnostics

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.runrecords.OtlpSender
import com.example.shiina.debug.ChatDebugViewerRoot // CHAT-DEBUG
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * P234 developer options — NEW diagnostics root (mount contract: the host
 * calls `DeveloperOptionsRoot(onBack = ...)` from its settings nav).
 *
 * Every switch is persisted immediately to `filesDir/diag/dev-options.json`
 * via [DevOptionsStore] and loaded back on entry, so the toggles are real.
 * The traces text fields are the exception (IMP-063): they keep local
 * drafts and persist only via Save. LIVE READERS (verified):
 * ChatLoopRunner reads this store once per run —
 * verboseLoopLog mirrors every RunEvent into DiagLog, recordRunHistory
 * gates the P238 run-record write. IMP-063: the former Device switches
 * (mockLocationEnabled, captureScreenshotsForRuns) were removed — no code
 * read them anywhere. Their flags remain in DevOptions/DevOptionsStore
 * (ignored on load/save round-trips) for stored-file compatibility.
 *
 * P238 traces fields (endpoint + one custom header name/value) are read by
 * `runrecords/OtlpSender.send(context, runId)` from the run-records
 * screen; validation shown here is OtlpSender's own (https-or-local
 * endpoint, reserved-header rejection). Blank endpoint = the sender
 * reports not-configured and sends nothing. IMP-063: the three traces
 * fields are local drafts sealed only by the explicit Save button below
 * (the PersonaPage/NetworkProxyPage Save pattern), not on every keystroke.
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

    // CHAT-DEBUG: in-app live transcript viewer (debug/ folder); remove with cleanup.
    var showChatDebug by remember { mutableStateOf(false) }
    if (showChatDebug) {
        ChatDebugViewerRoot(onBack = { showChatDebug = false })
        return
    }

    PlainPage(title = "Developer options", onBack = onBack) {
        GroupLabel("Logging & runs")
        GroupCard(note = "Live: ChatLoopRunner reads diag/dev-options.json once per run. Verbose log mirrors every run event into DiagLog; record-history gates the run-record write.") {
            ListRow(
                title = "Verbose loop log",
                subtitle = "Mirrors every chat-loop event into DiagLog (live).",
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
                subtitle = "ChatLoopRunner writes each finished run to RunRecordStore when on (live).",
                chevron = false,
                trailing = {
                    ShiinaSwitch(
                        checked = options.recordRunHistory,
                        onCheckedChange = { on -> update(options.copy(recordRunHistory = on)) },
                    )
                },
            )
            // CHAT-DEBUG: debug/ChatDebugRecorder switch; remove with the debug/ cleanup.
            ListRow(
                title = "Record chat debug transcript",
                subtitle = "Writes diag/chat-debug/<chat>.jsonl: your messages, desk + working-agent replies incl. thinking, tools and results (off by default).",
                chevron = false,
                trailing = {
                    ShiinaSwitch(
                        checked = options.recordChatDebug,
                        onCheckedChange = { on -> update(options.copy(recordChatDebug = on)) },
                    )
                },
            )
            // CHAT-DEBUG: opens debug/ChatDebugViewerRoot in-app; remove with cleanup.
            ListRow(
                title = "View live chat debug",
                subtitle = "Open the transcript in-app — your messages, desk + worker thinking/tools/results, updating live while the chat loop runs.",
                onClick = { showChatDebug = true },
            )
        }

        GroupLabel("Composer")
        GroupCard(note = "Enter sends the draft instead of inserting a newline. Ctrl+Enter always sends.") {
            var enterToSend by remember(context) {
                mutableStateOf(com.example.shiina.settings.SettingsPrefs.getEnterToSend(context))
            }
            ListRow(
                title = "Enter sends",
                subtitle = "Press Enter in the message box to send (off by default).",
                first = true, chevron = false,
                trailing = {
                    ShiinaSwitch(
                        checked = enterToSend,
                        onCheckedChange = { on ->
                            enterToSend = on
                            com.example.shiina.settings.SettingsPrefs.setEnterToSend(context, on)
                        },
                    )
                },
            )
        }

        GroupLabel("Traces export (OTLP)")
        // IMP-063: local drafts — editing a field changes only this state;
        // nothing is sealed (DevOptionsStore.save -> SecretEnvelope) until
        // Save below, so typing no longer seals the header value and
        // rewrites dev-options.json on every keystroke.
        var endpointDraft by remember(context) { mutableStateOf(options.tracesEndpoint) }
        var headerNameDraft by remember(context) { mutableStateOf(options.tracesHeaderName) }
        var headerValueDraft by remember(context) { mutableStateOf(options.tracesHeaderValue) }
        val tracesDirty = endpointDraft != options.tracesEndpoint ||
            headerNameDraft != options.tracesHeaderName ||
            headerValueDraft != options.tracesHeaderValue
        val endpointValid = endpointDraft.isBlank() || OtlpSender.endpoint(endpointDraft) != null
        val headerValid = OtlpSender.validHeader(headerNameDraft, headerValueDraft)
        GroupCard(note = "Used by run-record OTLP export (runrecords/OtlpSender): spans only, no prompt/response bodies. Blank endpoint sends nothing. Changes apply only after Save.") {
            DevOptionField(
                label = "Traces endpoint",
                value = endpointDraft,
                hint = "Example: https://collector.example/v1/traces or http://localhost:4318/v1/traces. Blank = not configured.",
                onChange = { endpointDraft = it },
            )
            if (endpointDraft.isNotBlank() && !endpointValid) {
                Text(
                    "Invalid endpoint — use https, or http to a localhost/private/.local host, with no credentials or fragment. The sender will reject it and send nothing.",
                    style = ShiinaType.Caption, color = c.bad,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            DevOptionField(
                label = "Custom header name (optional)",
                value = headerNameDraft,
                hint = "Example: Authorization. Sent only when a value is set; reserved names (Host, Content-Type, …) are rejected.",
                onChange = { headerNameDraft = it },
            )
            DevOptionField(
                label = "Custom header value (optional)",
                value = headerValueDraft,
                hint = "Sealed in diag/dev-options.json on this device (P236, DevOptionsStore) when you tap Save; sent only on the explicit run-record export.",
                masked = true,
                onChange = { headerValueDraft = it },
            )
            if (!headerValid) {
                Text(
                    "Invalid header — the name must be a valid token and not reserved, and the value must be printable ASCII with no line breaks. The sender will reject it and send nothing.",
                    style = ShiinaType.Caption, color = c.bad,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            ShiinaButton(
                text = if (tracesDirty) "Save traces settings" else "Traces settings saved",
                onClick = {
                    val next = options.copy(
                        tracesEndpoint = endpointDraft,
                        tracesHeaderName = headerNameDraft,
                        tracesHeaderValue = headerValueDraft,
                    )
                    options = next
                    DevOptionsStore.save(context, next)
                },
                enabled = tracesDirty && endpointValid && headerValid,
                large = false,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(8.dp))
        }

        Column(Modifier.padding(horizontal = 4.dp)) {
            Text(
                "Stored in diag/dev-options.json (filesDir). Defaults: verbose loop log off, run-history recording on, chat debug transcript off, traces endpoint/header blank (not configured).",
                style = ShiinaType.Caption, color = c.ink3,
            )
        }
        FooterNote("Verbose log and record-history take effect on the next run. Traces endpoint/header apply only after Save and are read when you send a run's traces from Run records.")
    }
}

/** Labeled text field in the settings-page style (cf. FeaturePages.PrefTextField); the caller's onChange updates its draft state (IMP-063: traces fields persist only via Save). */
@Composable
private fun DevOptionField(
    label: String,
    value: String,
    hint: String,
    masked: Boolean = false,
    onChange: (String) -> Unit,
) {
    val c = LocalShiinaColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(label, style = ShiinaType.Caption, color = c.ink3)
        BasicTextField(
            value = value, onValueChange = onChange, singleLine = true,
            visualTransformation = if (masked) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (masked) KeyboardType.Password else KeyboardType.Text,
                autoCorrectEnabled = false,
            ),
            textStyle = ShiinaType.Body.copy(color = c.ink),
            cursorBrush = SolidColor(c.accent),
            modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                .background(c.fill, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 10.dp),
        )
        Text(hint, style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(top = 4.dp))
    }
}
