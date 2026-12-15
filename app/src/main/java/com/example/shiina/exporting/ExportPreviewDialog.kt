package com.example.shiina.exporting

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import java.io.File

/**
 * P223 — export preview dialog.
 *
 * Scrollable text preview. Save is offered only through the host's [onSave]
 * callback (null = preview-only, said honestly in the dialog; this dialog
 * never writes to user-visible storage itself — it writes the temp file
 * under `cacheDir/exports` and hands that real [File] to the callback, or
 * to [ExportShare] for the FileProvider share intent when a context is
 * given). Binary formats (Docx) display their paragraph text in
 * [previewText] and save/share from [previewBytes].
 */
@Composable
fun ExportPreviewDialog(
    previewText: String,
    format: ExportFileFormat,
    onDismiss: () -> Unit,
    onSave: ((File) -> Unit)? = null,
    shareContext: Context? = null,
    previewBytes: ByteArray? = null,
    fileName: String = "conversation",
) {
    val localContext = LocalContext.current
    val hostContext = shareContext ?: localContext
    val c = LocalShiinaColors.current

    fun writeTempFile(): File? = runCatching {
        val file = File(File(hostContext.cacheDir, "exports"), "${fileName}.${format.extension}")
        file.parentFile?.mkdirs()
        if (previewBytes != null) file.writeBytes(previewBytes)
        else file.writeText(previewText, Charsets.UTF_8)
        file
    }.getOrNull()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text("Preview — ${format.label}", style = ShiinaType.Title, color = c.ink) },
        text = {
            Column {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(previewText, style = ShiinaType.Body, color = c.ink)
                }
                if (onSave == null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Preview only — no save handler from the host yet.",
                        style = ShiinaType.Hint, color = c.warn,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", style = ShiinaType.Body, color = c.ink2)
            }
        },
        dismissButton = {
            Column {
                TextButton(
                    onClick = {
                        writeTempFile()?.let { file ->
                            ExportShare.shareFileIntent(hostContext, file)?.let { intent ->
                                runCatching { hostContext.startActivity(intent) }
                            }
                        }
                    },
                ) {
                    Text("Share", style = ShiinaType.Body, color = c.ink)
                }
                if (onSave != null) {
                    TextButton(
                        onClick = {
                            val file = writeTempFile() ?: return@TextButton
                            onSave(file)
                            onDismiss()
                        },
                    ) {
                        Text("Save", style = ShiinaType.BodyStrong, color = c.ink)
                    }
                }
            }
        },
    )
}
