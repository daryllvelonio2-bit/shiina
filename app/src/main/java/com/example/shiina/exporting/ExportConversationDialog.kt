package com.example.shiina.exporting

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.SelectChip
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import java.io.File

/**
 * P221 — conversation export dialog.
 *
 * Host supplies [messages] (via its ChatState adapter, not written here) and
 * optionally [onExport]: when null the dialog is preview-only and says so.
 * [secretValues] are host-known secrets (e.g. configured API keys) that
 * [ExportRedactor] always strips in addition to secret-shaped patterns.
 * PDF is shown as a disabled chip with its reason: no PDF library is on the
 * dependency catalog and hand-rolling a fake PDF is refused.
 */
@Composable
fun ExportConversationDialog(
    messages: List<ExportMessage>,
    onDismiss: () -> Unit,
    onExport: ((File, String) -> Unit)? = null,
    secretValues: Collection<String> = emptyList(),
    baseName: String = "conversation",
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var selected by remember(messages) { mutableStateOf(messages.indices.toSet()) }
    var format by remember { mutableStateOf(ExportFileFormat.Markdown) }
    var includeToolSteps by remember { mutableStateOf(false) }
    var includeAttachments by remember { mutableStateOf(true) }
    var includeScreenshots by remember { mutableStateOf(false) }
    var includeTimes by remember { mutableStateOf(false) }
    var includeModels by remember { mutableStateOf(false) }
    var hidePii by remember { mutableStateOf(false) }
    var showPreview by remember { mutableStateOf(false) }
    var previewText by remember { mutableStateOf("") }
    var previewBytes by remember { mutableStateOf<ByteArray?>(null) }

    fun options() = ExportOptions(
        includeToolSteps = includeToolSteps,
        includeAttachments = includeAttachments,
        includeScreenshots = includeScreenshots,
        includeTimes = includeTimes,
        includeModels = includeModels,
        hidePii = hidePii,
    )

    fun selectedMessages(): List<ExportMessage> {
        val picked = messages.filterIndexed { index, _ -> index in selected }
        return ExportRedactor.redactMessages(picked, options(), secretValues)
    }

    fun buildPreview() {
        val redacted = selectedMessages()
        previewText = ExportDocumentBuilder.previewText(format, redacted, options())
        previewBytes = if (format == ExportFileFormat.Docx) {
            ExportDocumentBuilder.bytes(format, redacted, options())
        } else {
            null
        }
        showPreview = true
    }

    fun exportNow() {
        val callback = onExport ?: return
        val dir = File(context.cacheDir, "exports")
        val file = ExportPackage.writeSingleFile(dir, baseName, format, selectedMessages(), options())
        callback(file, format.id)
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text("Export conversation", style = ShiinaType.Title, color = c.ink) },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${selected.size} of ${messages.size} selected",
                        style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { selected = messages.indices.toSet() }) {
                        Text("Select all", style = ShiinaType.Caption, color = c.ink)
                    }
                    TextButton(onClick = { selected = emptySet() }) {
                        Text("None", style = ShiinaType.Caption, color = c.ink)
                    }
                }
                messages.forEachIndexed { index, msg ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = index in selected,
                            onCheckedChange = { checked ->
                                selected = if (checked) selected + index else selected - index
                            },
                            colors = CheckboxDefaults.colors(checkedColor = c.ink),
                        )
                        Column(Modifier.weight(1f)) {
                            Text(
                                msg.role.replaceFirstChar { it.uppercaseChar() },
                                style = ShiinaType.Caption, color = c.ink2, maxLines = 1,
                            )
                            Text(
                                msg.text.replace("\n", " ").trim(),
                                style = ShiinaType.Hint, color = c.ink3,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("Format", style = ShiinaType.Label, color = c.ink2)
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth()) {
                    ExportFileFormat.entries.filter { it.available }.forEach { option ->
                        SelectChip(
                            text = option.label.substringBefore(" ("),
                            selected = format == option,
                            onClick = { format = option },
                        )
                        Spacer(Modifier.padding(horizontal = 2.dp))
                    }
                    // PDF: honest-disabled chip (no PDF library in this build).
                    Box(
                        Modifier.height(34.dp).alpha(0.45f)
                            .background(c.fill)
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("PDF", style = ShiinaType.Caption, color = c.ink3, maxLines = 1)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    ExportFileFormat.PDF_UNAVAILABLE_REASON,
                    style = ShiinaType.Hint, color = c.ink3,
                )
                Spacer(Modifier.height(12.dp))
                Text("Include", style = ShiinaType.Label, color = c.ink2)
                OptionSwitchRow("Tool steps", includeToolSteps) { includeToolSteps = it }
                OptionSwitchRow("Attachments", includeAttachments) { includeAttachments = it }
                OptionSwitchRow("Screenshots", includeScreenshots) { includeScreenshots = it }
                OptionSwitchRow("Times", includeTimes) { includeTimes = it }
                OptionSwitchRow("Models", includeModels) { includeModels = it }
                OptionSwitchRow("Hide emails & phone numbers", hidePii) { hidePii = it }
                Spacer(Modifier.height(6.dp))
                Text(
                    "API keys, tokens and other secrets are always removed before export.",
                    style = ShiinaType.Hint, color = c.ink3,
                )
                if (onExport == null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Preview only — this screen has no save/export handler from the host yet.",
                        style = ShiinaType.Hint, color = c.warn,
                    )
                }
            }
        },
        confirmButton = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDismiss) {
                    Text("Cancel", style = ShiinaType.Body, color = c.ink2)
                }
                TextButton(onClick = { buildPreview() }, enabled = selected.isNotEmpty()) {
                    Text("Preview", style = ShiinaType.Body, color = c.ink)
                }
                if (onExport != null) {
                    TextButton(onClick = { exportNow() }, enabled = selected.isNotEmpty()) {
                        Text("Export", style = ShiinaType.BodyStrong, color = c.ink)
                    }
                }
            }
        },
    )

    if (showPreview) {
        ExportPreviewDialog(
            previewText = previewText,
            format = format,
            onDismiss = { showPreview = false },
            onSave = if (onExport == null) {
                null
            } else {
                { file -> onExport(file, format.id) }
            },
            shareContext = context,
            previewBytes = previewBytes,
            fileName = baseName,
        )
    }
}

@Composable
private fun OptionSwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val c = LocalShiinaColors.current
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
        ShiinaSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
