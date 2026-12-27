package com.example.shiina.diagnostics

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.example.shiina.core.learn.memory.SecretScan
import com.example.shiina.runrecords.RunRecordStatus
import com.example.shiina.runrecords.RunRecordStore
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * IMP-195 — one-click diagnostics bundle (.zip): device facts, self-check
 * results, DiagLog, AgentScreenLog, and the latest failed run trace summary.
 * Every entry passes through [redact] (SecretScan + core BundleRedactor).
 * The plain-text build() remains for the clipboard-style quick copy;
 * shareIntent now ships the zip.
 */
object DiagnosticsBundle {

    /** Entry names inside the bundle zip, in emitted order. */
    val ENTRY_NAMES = listOf("device.txt", "diag.log.json", "diag.log.json.1", "agent-screen.log", "selfcheck.txt", "last-failed-run.txt", "README.txt")

    /** Bundle redaction: [SecretScan.redact] first, then the pure core [BundleRedactor] (JSON-colon pairs, bot tokens, OTPs, JWTs). */
    fun redact(body: String): String = com.example.shiina.core.export.BundleRedactor.redact(SecretScan.redact(body))

    fun build(context: Context): String {
        val sb = StringBuilder()
        fun line(text: String) {
            sb.append(redact(text)).append('\n')
        }
        line("Shiina diagnostics bundle — ${formatDiagTime(System.currentTimeMillis(), unknownLabel = "unknown")}")
        DiagnosticsFacts.headerLines(context).forEach { line(it) }
        line("")
        line("--- diag/diag.log.json (${DiagLog.size()} entries, oldest first) ---")
        line(DiagLog.exportText())
        line("")
        line("--- diag/diag.log.json.1 (${rotatedDiagText(context).lineSequence().count()} lines, oldest first) ---")
        line(rotatedDiagText(context))
        line("")
        val screenLines = AgentScreenLog.recent(0)
        line("--- diag/agent-screen.log (${screenLines.size} lines) ---")
        screenLines.forEach { line(it) }
        line("")
        line("--- last failed run ---")
        line(lastFailedRunText(context))
        return sb.toString()
    }

    fun lastFailedRunText(context: Context): String {
        val failed = RunRecordStore.load(context)
            .firstOrNull { it.status.startsWith(RunRecordStatus.FAILED) }
            ?: return "None recorded.\n"
        // IMP-195: structured trace — goal, answer/reason, outcome, steps and
        // the per-step events when a persisted timeline exists (redacted by
        // writeZip/bundleEntries). Falls back to the plain summary fields.
        val summary = runCatching {
            com.example.shiina.runrecords.RunEventsStore.loadSummary(context, failed.id)
        }.getOrNull()
        val events = runCatching {
            com.example.shiina.runrecords.RunEventsStore.loadEvents(context, failed.id)
        }.getOrDefault(emptyList())
        return buildString {
            append(redact("id: ${failed.id}\n"))
            append(redact("status: ${failed.status}\n"))
            append(redact("started: ${formatDiagTime(failed.startedAtMs, unknownLabel = "unknown")} · ended: ${formatDiagTime(failed.endedAtMs, unknownLabel = "unknown")} · duration: ${failed.durationMs}ms\n"))
            append(redact("tools: ${failed.toolNames.joinToString(", ").ifBlank { "(none)" }}\n"))
            append(redact("model: ${failed.modelId ?: "(unknown)"}\n"))
            if (summary != null) {
                append(redact("goal: ${summary.goal}\n"))
                summary.answerOrReason?.takeIf { it.isNotBlank() }?.let { append(redact("answer/reason: $it\n")) }
                summary.outcome?.takeIf { it.isNotBlank() }?.let { append(redact("outcome: $it\n")) }
                append(redact("steps: ${summary.steps}\n"))
            }
            if (events.isNotEmpty()) {
                append("--- events (${events.size}) ---\n")
                events.forEach { appendLine(com.example.shiina.core.run.record.RunEvent.encode(it)) }
            } else {
                append("Trace spans (when present) live under traces/${failed.id}/ in app data; this summary carries no prompt or answer bodies.\n")
            }
        }
    }

    /** Rotated diag generation text (newest recorded set is in the live ring; this is the previous one-generation buffer). Empty when absent. */
    private fun rotatedDiagText(context: Context): String =
        runCatching { DiagLog.rotatedFile(context).takeIf { it.isFile }?.readText().orEmpty() }.getOrDefault("")

    fun selfCheckText(context: Context): String = runCatching {
        com.example.shiina.selfcheck.SelfCheckRunner.reportText(com.example.shiina.selfcheck.SelfCheckRunner.run(context))
    }.getOrDefault("Self-check unavailable: ${IllegalStateException::class.simpleName}\n")

    /** Pure zip writer over already-redacted entries; testable on the JVM. */
    fun writeZip(out: OutputStream, entries: Map<String, String>) {
        ZipOutputStream(out).use { zip ->
            // IMP-195: emit in ENTRY_NAMES order so the zip layout is stable
            // regardless of the caller's map construction order.
            val ordered: List<Pair<String, String>> = ENTRY_NAMES.mapNotNull { name ->
                val body = entries[name]
                if (body != null) name to body else null
            } +
                entries.filterKeys { it !in ENTRY_NAMES }.map { (k, v) -> k to v }
            for ((name, body) in ordered) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(redact(body).toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }

    fun bundleEntries(context: Context): Map<String, String> = linkedMapOf(
        "device.txt" to (DiagnosticsFacts.headerLines(context).joinToString("\n") + "\n"),
        "diag.log.json" to DiagLog.exportText(),
        "diag.log.json.1" to rotatedDiagText(context),
        "agent-screen.log" to AgentScreenLog.recent(0).joinToString("\n") + "\n",
        "selfcheck.txt" to selfCheckText(context),
        "last-failed-run.txt" to lastFailedRunText(context),
        "README.txt" to "Shiina diagnostics bundle (redacted).\nEntries: device.txt, diag.log.json, diag.log.json.1, agent-screen.log, selfcheck.txt, last-failed-run.txt.\nAll credential-shaped spans were replaced with [REDACTED]/[redacted] before writing.\n",
    )

    /** Writes shiina-diagnostics.zip under cacheDir/diag/ and returns a share intent, or null when the provider/file write fails. */
    fun shareIntent(context: Context): Intent? {
        val dir = File(context.cacheDir, "diag").apply { mkdirs() }
        val file = File(dir, "shiina-diagnostics.zip")
        runCatching { file.outputStream().use { writeZip(it, bundleEntries(context)) } }.getOrNull() ?: return null
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull() ?: return null
        return Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Shiina diagnostics bundle")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
