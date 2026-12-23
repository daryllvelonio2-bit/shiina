package com.example.shiina.diagnostics

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.example.shiina.BuildConfig
import com.example.shiina.core.learn.memory.SecretScan
import com.example.shiina.device.DeviceProfiles
import com.example.shiina.runrecords.RunRecordStatus
import com.example.shiina.runrecords.RunRecordStore
import com.example.shiina.settings.AppFacts
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * IMP-195 — one-click diagnostics bundle: device/app facts, the diag log,
 * the agent-screen log, and the last failed run, written to one text file
 * under cacheDir/diag/ and handed to the share sheet. Every line passes
 * through [SecretScan.redact] first — credential-shaped spans never leave
 * the device in a bundle.
 */
object DiagnosticsBundle {
    fun build(context: Context): String {
        val version = AppFacts.appVersion(
            context,
            AppFacts.fallbackVersion(BuildConfig.VERSION_NAME, 1L),
        )
        val sb = StringBuilder()
        fun line(text: String) {
            sb.append(SecretScan.redact(text)).append('\n')
        }
        line("Shiina diagnostics bundle — ${formatTime(System.currentTimeMillis())}")
        line("App: ${AppFacts.versionLabel(version)} (${context.packageName})")
        line("Device: ${DeviceProfiles.identity.modelName}")
        line("Android: ${AppFacts.osLabel(AppFacts.osFacts())}")
        line("Storage: ${AppFacts.storageLabel(AppFacts.internalStorage(context))}")
        line("App data: ${AppFacts.appDataLabel(AppFacts.appDataUsage(context))}")
        line("Key injection: ${keyInjectionText(context)}")
        line("")
        line("--- diag/diag.log.json (${DiagLog.size()} entries, oldest first) ---")
        line(DiagLog.exportText())
        line("")
        val screenLines = AgentScreenLog.recent(0)
        line("--- diag/agent-screen.log (${screenLines.size} lines) ---")
        screenLines.forEach { line(it) }
        line("")
        line("--- last failed run ---")
        val failed = RunRecordStore.load(context)
            .firstOrNull { it.status.startsWith(RunRecordStatus.FAILED) }
        if (failed == null) {
            line("None recorded.")
        } else {
            line("id: ${failed.id}")
            line("status: ${failed.status}")
            line("started: ${formatTime(failed.startedAtMs)} · ended: ${formatTime(failed.endedAtMs)} · duration: ${failed.durationMs}ms")
            line("tools: ${failed.toolNames.joinToString(", ").ifBlank { "(none)" }}")
            line("model: ${failed.modelId ?: "(unknown)"}")
        }
        return sb.toString()
    }

    /** Writes the bundle under cacheDir/diag/ and returns its FileProvider URI, or null when no provider is declared. */
    fun shareIntent(context: Context): Intent? {
        val dir = File(context.cacheDir, "diag").apply { mkdirs() }
        val file = File(dir, "shiina-diagnostics.txt")
        runCatching { file.writeText(build(context)) }.getOrNull() ?: return null
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull() ?: return null
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Shiina diagnostics bundle")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun keyInjectionText(context: Context): String =
        runCatching {
            com.example.shiina.core.device.shell.KeyInjection.diagnostics(
                com.example.shiina.cap.phone.PhoneServices.of(context)?.hub?.shell?.value?.keyInjectState(),
            )
        }.getOrDefault("unknown (helper unavailable)")

    private fun formatTime(atMs: Long): String =
        if (atMs <= 0L) "unknown"
        else SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()).format(Date(atMs))
}
