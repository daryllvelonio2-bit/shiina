package com.example.shiina.diagnostics

import android.content.Context
import com.example.shiina.BuildConfig
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.core.device.shell.KeyInjection
import com.example.shiina.device.DeviceProfiles
import com.example.shiina.settings.AppFacts
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Single diagnostics fact set shared by the sheet, the copy payload and the
 * bundle export — one read of each fact instead of three re-derivations.
 */
internal object DiagnosticsFacts {
    /** Five displayed/exported facts (Device, Android, App, Storage, Key injection). */
    fun lines(context: Context): List<Pair<String, String>> {
        val version = AppFacts.appVersion(context, AppFacts.fallbackVersion(BuildConfig.VERSION_NAME, 1L))
        val device = DeviceProfiles.identity.modelName.ifBlank { "Unknown device" }
        return listOf(
            "Device" to device,
            "Android" to AppFacts.osLabel(AppFacts.osFacts()),
            "App" to "Shiina ${AppFacts.versionLabel(version)} (${context.packageName})",
            "Storage" to "${AppFacts.storageLabel(AppFacts.internalStorage(context))} · app data ${AppFacts.appDataLabel(AppFacts.appDataUsage(context))}",
            "Key injection" to KeyInjection.diagnostics(keyInjectionState(context)),
        )
    }

    /** Exported header lines ("Label: value") for copy and bundle. */
    fun headerLines(context: Context): List<String> = lines(context).map { (label, value) -> "$label: $value" }

    /** Full stored-log counts for enablement/copy/dialog: the real ring sizes, never the capped display list. */
    fun counts(): Pair<Int, Int> = DiagLog.size() to AgentScreenLog.size()

    internal fun keyInjectionState(context: Context): Int? =
        runCatching { PhoneServices.of(context)?.hub?.shell?.value?.keyInjectState() }.getOrNull()
}

/** The one diagnostics timestamp format: "Dec 15, 14:03:22", or [unknownLabel] at/below 0. Thread-confined formatter. */
internal fun formatDiagTime(atMs: Long, unknownLabel: String = "unknown time"): String {
    if (atMs <= 0L) return unknownLabel
    return FORMATTER.get()!!.format(Date(atMs))
}

private val FORMATTER: ThreadLocal<SimpleDateFormat> =
    ThreadLocal.withInitial { SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()) }
