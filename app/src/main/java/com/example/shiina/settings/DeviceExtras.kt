package com.example.shiina.settings

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.provider.Settings
import android.speech.tts.TextToSpeech

/** Shizuku's official package name. */
private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

/**
 * Real device facts for the phone-control rows that used to be mocked.
 *
 * Following the [DeviceAccess] / [AppFacts] pattern: every `android.*` read lives
 * in a thin [Context]-taking wrapper that returns a safe value instead of throwing,
 * and every string the UI shows is produced by a pure function here so it is
 * JVM-testable without Robolectric or a device.
 */
object DeviceExtras {

    // ---------------------------------------------------------- shizuku

    /** True when Shizuku resolves through PackageManager; false on any failure. */
    fun shizukuInstalled(context: Context): Boolean = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getApplicationInfo(SHIZUKU_PACKAGE, 0) != null
    }.getOrDefault(false)

    /**
     * Shizuku's binder service, probed reflectively when its classes are on
     * this app's classpath. They are not (no Shizuku dependency is wired), so
     * the answer stays false and the UI must say the package state only —
     * never claim a live binder.
     */
    fun shizukuBinderLive(context: Context): Boolean = runCatching {
        @Suppress("UNUSED_PARAMETER") val unused = context
        val cls = Class.forName("rikka.shizuku.Shizuku")
        val ping = cls.getMethod("pingBinder")
        ping.invoke(null) as? Boolean ?: false
    }.getOrDefault(false)

    // --------------------------------------------------- wireless debugging

    /**
     * Reads the platform `adb_enabled` secure setting (1 = ADB/wireless debugging
     * on). The key is stable even though the Settings constant is @hide.
     */
    fun wirelessDebuggingOn(context: Context): Boolean = runCatching {
        Settings.Secure.getInt(context.contentResolver, "adb_enabled", 0) == 1
    }.getOrDefault(false)

    // ------------------------------------------------------- app access

    /** Counts non-system (user-installed) applications; 0 on any failure. */
    fun installedAppCount(context: Context): Int = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getInstalledApplications(0)
            .count { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
    }.getOrDefault(0)

    // ----------------------------------------------------------- TTS

    /**
     * Packages that expose an activity for the TTS data-check intent, de-duplicated
     * and sorted. No TextToSpeech instance is created — this is a pure query.
     */
    fun ttsEngines(context: Context): List<String> = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.queryIntentActivities(
            Intent(TextToSpeech.Engine.ACTION_CHECK_TTS_DATA),
            0,
        ).map { it.activityInfo.packageName }.distinct().sorted()
    }.getOrDefault(emptyList())

    // ---------------------------------------------------- pure labels

    /** Pure: Shizuku install state. */
    fun shizukuLabel(installed: Boolean): String =
        if (installed) "Installed" else "Not installed"

    /** Pure: wireless-debugging pairing state. */
    fun wirelessLabel(on: Boolean): String =
        if (on) "Paired" else "Not paired"

    /** Pure: "12 apps" (plural form used for every count, including 0 and 1). */
    fun appAccessLabel(count: Int): String = "$count apps"

    /** Pure: "1 engine" / "3 engines", or "None" when the list is empty. */
    fun ttsLabel(engines: List<String>): String =
        if (engines.isEmpty()) "None" else if (engines.size == 1) "1 engine" else "${engines.size} engines"
}
