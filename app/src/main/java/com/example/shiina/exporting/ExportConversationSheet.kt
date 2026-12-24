package com.example.shiina.exporting

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
// IMP-128: md/json now render through core.export (single pipeline; DOCX/HTML
// stay on the app builder — core has no DOCX/HTML backend).
import com.example.shiina.core.export.AnswerOutcome
import com.example.shiina.core.export.ExportBlock
import com.example.shiina.core.export.ExportDocument
import com.example.shiina.core.export.ExportIds
import com.example.shiina.core.export.ExportMeta
import com.example.shiina.core.export.ExportSink
import com.example.shiina.core.export.ExportAssetReader
import com.example.shiina.core.export.ExportPresentation
import com.example.shiina.BuildConfig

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
 *    the PII toggle says; the toggle only adds email/phone masking and now
 *    defaults ON (fail-safe: PII is hidden unless the user opts out). The
 *    same memoized redacted list feeds both the preview and the shared
 *    file, so the preview is exactly what leaves the app.
 *  - PDF stays an honestly-disabled chip with its reason (no PDF library in
 *    this build; [ExportFileFormat.Pdf] remains unavailable).
 *  - Share goes through the existing FileProvider path:
 *    [ExportShare.writeTempExport] under `cacheDir/exports` +
 *    [ExportShare.shareFileIntent]; when no provider resolves, the sheet says
 *    so instead of sending a `file://` URI.
 *
 * Share is the sheet's own action (temp file + system chooser); there is no
 * host save hook — the single caller never supplied one.
 *
 * IMP-128 unify: Markdown/JSON render via `core.export` (`MarkdownExportBackend`
 * / `JsonExportBackend` over an [ExportDocument] built from [messages], already
 * redacted by the app [ExportRedactor] — core redaction is shape-only and has
 * no host-secret literals, so the app pass stays first). DOCX (no core backend)
 * and HTML keep the app builder. Preview and share call the same renderer on
 * the same redacted list, so preview == shared bytes for every format.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportConversationSheet(
    messages: List<ExportMessage>,
    onDismiss: () -> Unit,
    secretValues: Collection<String> = emptyList(),
    baseName: String = "conversation",
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val sheetState = rememberModalBottomSheetState()
    var format by remember { mutableStateOf(ExportFileFormat.Markdown) }
    var hidePii by remember { mutableStateOf(true) }
    var shareNote by remember { mutableStateOf<String?>(null) }

    val options = ExportOptions(hidePii = hidePii)
    val scope = rememberCoroutineScope()
    var sharing by remember { mutableStateOf(false) }
    // IMP-128: redaction + preview rendering + DOCX/zip file generation are
    // CPU/IO work that used to run synchronously on Main during composition
    // (jank on a 100-turn chat). They now run on Dispatchers.IO; composition
    // only reads the landed state. One redaction pass per (messages, toggle,
    // secrets) feeds both preview and share, so preview == shared bytes.
    var redacted by remember(messages, hidePii, secretValues) { mutableStateOf<List<ExportMessage>?>(null) }
    var preview by remember(messages, hidePii, secretValues) { mutableStateOf<String?>(null) }
    LaunchedEffect(messages, hidePii, secretValues, format) {
        val red = withContext(Dispatchers.IO) { ExportRedactor.redactMessages(messages, options, secretValues) }
        redacted = red
        preview = withContext(Dispatchers.IO) { renderPreview(format, red, options) }
    }
    // IMP-128: prune stale cacheDir/exports temp files whenever the sheet
    // opens (old exports from earlier sheets/sessions otherwise pile up).
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { ExportShare.pruneStaleExports(context.cacheDir) }
    }

    fun shareNow() {
        if (sharing) return
        val red = redacted ?: return
        sharing = true
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
                    File(dir, ExportDocumentBuilder.fileName(baseName, format)).apply {
                        writeBytes(renderBytes(format, red, options))
                    }
                }.getOrNull()
            }
            sharing = false
            if (file == null) {
                shareNote = "Export failed — nothing was written."
                return@launch
            }
            val intent = ExportShare.shareFileIntent(context, file)
            if (intent == null) {
                shareNote = "Sharing isn't available on this device — no app could be given the file."
                return@launch
            }
            val launched = runCatching { context.startActivity(intent) }.isSuccess
            if (!launched) {
                shareNote = "No app available to share with."
                return@launch
            }
            onDismiss()
        }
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
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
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
            val previewText = preview
            Column(
                Modifier.fillMaxWidth().heightIn(max = 260.dp)
                    .background(c.fill)
                    .padding(12.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(previewText ?: "Preparing preview…", style = ShiinaType.Body, color = c.ink)
            }

            shareNote?.let { note ->
                Spacer(Modifier.height(8.dp))
                Text(note, style = ShiinaType.Hint, color = c.warn)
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
                    enabled = messages.isNotEmpty() && format.available && redacted != null && !sharing,
                ) {
                    Text(if (sharing) "Preparing…" else "Share", style = ShiinaType.BodyStrong, color = c.ink)
                }
            }
        }
    }
}

/** IMP-128: builds the single [ExportDocument] the core md/json backends render. [red] is already app-redacted. */
private fun coreDocument(messages: List<ExportMessage>): ExportDocument {
    val blocks = messages.mapIndexed { index, msg ->
        when (msg.role) {
            "user" -> ExportBlock.UserMessage(
                id = ExportIds.user(index), text = msg.text, quote = null, page = null,
                attachments = emptyList(), screens = emptyList(), atMs = msg.epochMs,
            )
            "assistant" -> ExportBlock.Answer(
                id = ExportIds.answer(index), markdown = msg.text, outcome = AnswerOutcome.Succeeded,
                atMs = msg.epochMs, model = msg.model, toolSteps = emptyList(), files = emptyList(),
            )
            else -> ExportBlock.UserMessage(
                id = ExportIds.user(index), text = msg.text, quote = null, page = null,
                attachments = emptyList(), screens = emptyList(), atMs = msg.epochMs,
            )
        }
    }
    return ExportDocument(
        meta = ExportMeta(
            conversationId = "conversation",
            title = "Conversation",
            exportedAtMs = System.currentTimeMillis(),
            appVersion = BuildConfig.VERSION_NAME,
            language = java.util.Locale.getDefault().toLanguageTag(),
        ),
        blocks = blocks,
        assets = emptyList(),
    )
}

/** In-memory [ExportSink] capturing the single entry a core backend writes (md/json are single-file). */
private class MemoryExportSink : ExportSink {
    var bytes: ByteArray? = null
    override fun open(path: String): java.io.OutputStream {
        val out = ByteArrayOutputStream()
        return object : java.io.OutputStream() {
            override fun write(b: Int) { out.write(b) }
            override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len) }
            override fun flush() { bytes = out.toByteArray() }
            override fun close() { bytes = out.toByteArray() }
        }
    }
}

/** IMP-128 unified render: md/json via core.export backends; docx/html via app builder. Caller runs on IO. */
private suspend fun renderBytes(format: ExportFileFormat, red: List<ExportMessage>, options: ExportOptions): ByteArray =
    when (format) {
        ExportFileFormat.Markdown, ExportFileFormat.Json -> {
            val sink = MemoryExportSink()
            val doc = coreDocument(red)
            val noAssets = object : ExportAssetReader {
                override suspend fun open(asset: com.example.shiina.core.export.ExportAsset): java.io.InputStream? = null
            }
            if (format == ExportFileFormat.Markdown) {
                com.example.shiina.core.export.markdown.MarkdownExportBackend().render(
                    doc, ExportPresentation(), noAssets, sink,
                ) { }
            } else {
                com.example.shiina.core.export.json.JsonExportBackend().render(
                    doc, ExportPresentation(), noAssets, sink,
                ) { }
            }
            checkNotNull(sink.bytes) { "core export backend wrote no entry for $format" }
        }
        else -> ExportDocumentBuilder.bytes(format, red, options)
    }

/** Preview text from the same bytes as share (docx previews as paragraph lines, app builder). Caller runs on IO. */
private suspend fun renderPreview(format: ExportFileFormat, red: List<ExportMessage>, options: ExportOptions): String =
    when (format) {
        ExportFileFormat.Docx -> ExportDocumentBuilder.previewText(format, red, options)
        else -> renderBytes(format, red, options).toString(Charsets.UTF_8)
    }
