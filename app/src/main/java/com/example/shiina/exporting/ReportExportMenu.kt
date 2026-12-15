package com.example.shiina.exporting

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * P224 — report export menu.
 *
 * Plain-text export hands [reportText] to [onExport] as a `.txt` payload;
 * Docx renders a real `.docx` via [ExportDocumentBuilder.reportDocxBytes]
 * and hands the host the temp file's path in the same callback shape
 * (hosts that only accept text should treat the `.docx` choice honestly:
 * the callback receives the temp file path, never fake text). Copy uses the
 * real [android.content.ClipboardManager]; Share uses an ACTION_SEND
 * text/plain intent. Null [onExport] = copy/share only, said honestly here.
 */
@Composable
fun ReportExportMenu(
    reportText: String,
    onDismiss: () -> Unit,
    onExport: ((String) -> Unit)? = null,
    fileBaseName: String = "report",
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var note by remember { mutableStateOf<String?>(null) }

    fun toast(msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text("Export report", style = ShiinaType.Title, color = c.ink) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                if (onExport == null) {
                    Text(
                        "Copy/share only — no export handler from the host yet.",
                        style = ShiinaType.Hint, color = c.warn,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                note?.let { msg ->
                    Text(msg, style = ShiinaType.Hint, color = c.ink2)
                    Spacer(Modifier.height(8.dp))
                }
                TextButton(
                    onClick = {
                        if (ExportShare.copyToClipboard(context, "Report", reportText)) {
                            note = "Copied to clipboard."
                            toast("Copied")
                        } else {
                            note = "Clipboard unavailable on this device."
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Copy text", style = ShiinaType.Body, color = c.ink)
                }
                TextButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                ExportShare.shareTextIntent(reportText, subject = "Report")
                            )
                        }.onFailure { note = "No app available to share with." }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Share text", style = ShiinaType.Body, color = c.ink)
                }
                if (onExport != null) {
                    TextButton(
                        onClick = {
                            runCatching {
                                val file = ExportShare.writeTempExport(
                                    context,
                                    "$fileBaseName.txt",
                                    reportText.toByteArray(Charsets.UTF_8),
                                )
                                onExport(file.absolutePath)
                                note = "Exported ${file.name} (${file.length()} bytes)."
                                onDismiss()
                            }.onFailure { e -> note = "Export failed: ${e.message}" }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Export as plain text (.txt)", style = ShiinaType.Body, color = c.ink)
                    }
                    TextButton(
                        onClick = {
                            runCatching {
                                val file = ExportShare.writeTempExport(
                                    context,
                                    "$fileBaseName.docx",
                                    ExportDocumentBuilder.reportDocxBytes(reportText),
                                )
                                onExport(file.absolutePath)
                                note = "Exported ${file.name} (${file.length()} bytes)."
                                onDismiss()
                            }.onFailure { e -> note = "Export failed: ${e.message}" }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Export as Word (.docx)", style = ShiinaType.BodyStrong, color = c.ink)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", style = ShiinaType.Body, color = c.ink2)
            }
        },
    )
}
