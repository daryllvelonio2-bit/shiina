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
 * Every entry passes through SecretScan.redact first. The plain-text build()
 * remains for the clipboard-style quick copy; shareIntent now ships the zip.
 */
object DiagnosticsBundle {

    /** Entry names inside the bundle zip. */
    val ENTRY_NAMES = listOf("device.txt", "diag.log.json", "agent-screen.log", "selfcheck.txt", "last-failed-run.txt", "README.txt")

    fun build(context: Context): String {
        val sb = StringBuilder()
        fun line(text: String) {
            sb.append(SecretScan.redact(text)).append('\n')
        }
        line("Shiina diagnostics bundle — ${formatDiagTime(System.currentTimeMillis(), unknownLabel = "unknown")}")
        DiagnosticsFacts.headerLines(context).forEach { line(it) }
        line("")
        line("--- diag/diag.log.json (${DiagLog.size()} entries, oldest first) ---")
        line(DiagLog.exportText())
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
        return buildString {
            append(SecretScan.redact("id: ${failed.id}\n"))
            append(SecretScan.redact("status: ${failed.status}\n"))
            append(SecretScan.redact("started: ${formatDiagTime(failed.startedAtMs, unknownLabel = "unknown")} · ended: ${formatDiagTime(failed.endedAtMs, unknownLabel = "unknown")} · duration: ${failed.durationMs}ms\n"))
            append(SecretScan.redact("tools: ${failed.toolNames.joinToString(", ").ifBlank { "(none)" }}\n"))
            append(SecretScan.redact("model: ${failed.modelId ?: "(unknown)"}\n"))
            append("Trace spans (when present) live under traces/${failed.id}/ in app data; this summary carries no prompt or answer bodies.\n")
        }
    }

    fun selfCheckText(context: Context): String = runCatching {
        com.example.shiina.selfcheck.SelfCheckRunner.reportText(com.example.shiina.selfcheck.SelfCheckRunner.run(context))
    }.getOrDefault("Self-check unavailable: ${IllegalStateException::class.simpleName}\n")

    /** Pure zip writer over already-redacted entries; testable on the JVM. */
    fun writeZip(out: OutputStream, entries: Map<String, String>) {
        ZipOutputStream(out).use { zip ->
            for ((name, body) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(SecretScan.redact(body).toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }

    fun bundleEntries(context: Context): Map<String, String> = linkedMapOf(
        "device.txt" to (DiagnosticsFacts.headerLines(context).joinToString("\n") + "\n"),
        "diag.log.json" to DiagLog.exportText(),
        "agent-screen.log" to AgentScreenLog.recent(0).joinToString("\n") + "\n",
        "selfcheck.txt" to selfCheckText(context),
        "last-failed-run.txt" to lastFailedRunText(context),
        "README.txt" to "Shiina diagnostics bundle (redacted).\nEntries: device.txt, diag.log.json, agent-screen.log, selfcheck.txt, last-failed-run.txt.\nAll credential-shaped spans were replaced with [REDACTED] before writing.\n",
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
