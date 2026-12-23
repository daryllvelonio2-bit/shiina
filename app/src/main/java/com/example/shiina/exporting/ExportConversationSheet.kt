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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.SelectChip
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import java.io.File

/**
 * Checklist #12 — one-sheet conversation export (replaces the old
 * ExportConversationDialog → ExportPreviewDialog chain).
 *
 * One [ModalBottomSheet] holds everything: format chips, the "Hide emails &
 * phone numbers" toggle, a live inline preview, and Share as the single
 * primary action. No message picker: the whole conversation is exported.
 *
 * Guardrails preserved from the old dialog:
 *  - Secrets are ALWAYS redacted ([ExportRedactor.redactMessages] with the
 *    host-supplied [secretValues] plus credential-shape patterns), whatever
 *    the PII toggle says; the toggle only adds email/phone masking. The
 *    same redacted list feeds both the preview and the shared file, so the
 *    preview is exactly what leaves the app.
 *  - PDF stays an honestly-disabled chip with its reason (no PDF library in
 *    this build; [ExportFileFormat.Pdf] remains unavailable).
 *  - Share goes through the existing FileProvider path:
 *    [ExportShare.writeTempExport] under `cacheDir/exports` +
 *    [ExportShare.shareFileIntent]; when no provider resolves, the sheet says
 *    so instead of sending a `file://` URI.
 *
 * [onExport] is an optional host hook called with the written temp file and
 * format id after Share is launched (null = share only, the same honest
 * shape the old dialog had).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportConversationSheet(
    messages: List<ExportMessage>,
    onDismiss: () -> Unit,
    onExport: ((File, String) -> Unit)? = null,
    secretValues: Collection<String> = emptyList(),
    baseName: String = "conversation",
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val sheetState = rememberModalBottomSheetState()
    var format by remember { mutableStateOf(ExportFileFormat.Markdown) }
    var hidePii by remember { mutableStateOf(false) }
    var shareNote by remember { mutableStateOf<String?>(null) }

    fun options() = ExportOptions(hidePii = hidePii)

    fun redactedMessages(): List<ExportMessage> =
        ExportRedactor.redactMessages(messages, options(), secretValues)

    fun shareNow() {
        val redacted = redactedMessages()
        val file = runCatching {
            ExportPackage.writeSingleFile(
                File(context.cacheDir, "exports"), baseName, format, redacted, options(),
            )
        }.getOrNull()
        if (file == null) {
            shareNote = "Export failed — nothing was written."
            return
        }
        val intent = ExportShare.shareFileIntent(context, file)
        if (intent == null) {
            shareNote = "Sharing isn't available on this device — no app could be given the file."
            return
        }
        val launched = runCatching { context.startActivity(intent) }.isSuccess
        if (!launched) {
            shareNote = "No app available to share with."
            return
        }
        onExport?.invoke(file, format.id)
        onDismiss()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)
                .heightIn(max = 640.dp).verticalScroll(rememberScrollState()),
        ) {
            Text("Export conversation", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(4.dp))
            Text(
                "The whole conversation, as one file.",
                style = ShiinaType.Caption, color = c.ink3,
            )
            Spacer(Modifier.height(16.dp))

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
            Spacer(Modifier.height(16.dp))

            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Hide emails & phone numbers",
                    style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f),
                )
                ShiinaSwitch(checked = hidePii, onCheckedChange = { hidePii = it })
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "API keys, tokens and other secrets are always removed before export.",
                style = ShiinaType.Hint, color = c.ink3,
            )
            Spacer(Modifier.height(16.dp))

            Text("Preview", style = ShiinaType.Label, color = c.ink2)
            Spacer(Modifier.height(6.dp))
            val preview = ExportDocumentBuilder.previewText(format, redactedMessages(), options())
            Column(
                Modifier.fillMaxWidth().heightIn(max = 260.dp)
                    .background(c.fill)
                    .padding(12.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(preview, style = ShiinaType.Body, color = c.ink)
            }

            shareNote?.let { note ->
                Spacer(Modifier.height(8.dp))
                Text(note, style = ShiinaType.Hint, color = c.warn)
            }
            if (onExport == null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Share uses the system share sheet — this screen has no save handler from the host yet.",
                    style = ShiinaType.Hint, color = c.warn,
                )
            }
            Spacer(Modifier.height(16.dp))

            Row(
                Modifier.fillMaxWidth().padding(bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss) {
                    Text("Cancel", style = ShiinaType.Body, color = c.ink2)
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = { shareNow() },
                    enabled = messages.isNotEmpty() && format.available,
                ) {
                    Text("Share", style = ShiinaType.BodyStrong, color = c.ink)
                }
            }
        }
    }
}
