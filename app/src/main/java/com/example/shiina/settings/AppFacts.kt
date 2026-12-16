package com.example.shiina.settings

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.StatFs
import com.example.shiina.device.DeviceProfiles
import java.io.File
import java.util.Locale

/**
 * Real values for Settings › Advanced and Settings › About.
 *
 * Every `android.*` read lives in this file behind a small wrapper that either
 * takes a [Context] or reads a static [Build] field, and every string the UI
 * shows is produced by a pure function here — no Robolectric needed: the tests
 * call [AppFacts.resolveVersion], [AppFacts.androidCodename],
 * [AppFacts.formatBytes], [AppFacts.dirSize], [AppFacts.storageFromBlocks],
 * [AppFacts.deviceLabel], [AppFacts.osLabel], [AppFacts.storageLabel],
 * [AppFacts.appDataLabel] and [AppFacts.updateCheckLabel] on the JVM.
 *
 * Wrappers fall back instead of throwing, so a restricted context still draws
 * a page (it shows the [AppVersionInfo] passed in as `fallback`, and 0 bytes
 * for sizes) rather than crashing the screen.
 */
object AppFacts {

    /** Shiina's applicationId, the package whose versionName/versionCode is shown. */
    const val PACKAGE_NAME = "com.example.shiina"

    /** False on purpose: Shiina has no update server, so there is no self-update channel. */
    const val HAS_SELF_UPDATE_CHANNEL = false

    /** One MiB in bytes; the formatters below use binary (1024-based) math with an "MB" label. */
    const val BYTES_PER_MIB = 1024L * 1024L

    /** Shown for a size that is unknown or negative. */
    const val UNKNOWN = "—"

    private const val BYTES_PER_KIB = 1024L
    private const val BYTES_PER_GIB = BYTES_PER_MIB * 1024L

    // ---------------------------------------------------------------- version

    /**
     * Reads versionName/versionCode from PackageManager for [Context.getPackageName]
     * (com.example.shiina in the shipped app). [fallback] is returned unchanged if the
     * lookup fails, and is used field by field when a value is null/blank/non-positive —
     * which is also how the pure test path exercises this logic.
     */
    fun appVersion(context: Context, fallback: AppVersionInfo): AppVersionInfo = runCatching {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, 0)
        }
        resolveVersion(
            rawName = info.versionName,
            rawCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            },
            fallback = fallback,
        )
    }.getOrDefault(fallback)

    /** Pure: fills blank names and non-positive codes from [fallback]. */
    fun resolveVersion(rawName: String?, rawCode: Long, fallback: AppVersionInfo): AppVersionInfo =
        AppVersionInfo(
            versionName = rawName?.trim()?.takeIf { it.isNotEmpty() } ?: fallback.versionName,
            versionCode = if (rawCode > 0L) rawCode else fallback.versionCode,
        )

    /** Pure: "0.1.0 (1)" — name plus code, for the About header. */
    fun versionLabel(version: AppVersionInfo): String =
        "${version.versionName} (${version.versionCode})"

    /** Pure fallback used when nothing can be read: the values from build.gradle.kts. */
    fun fallbackVersion(versionName: String = "0.1.0", versionCode: Long = 1L): AppVersionInfo =
        AppVersionInfo(versionName = versionName.takeIf { it.isNotBlank() } ?: "0.1.0", versionCode = versionCode)

    // ------------------------------------------------------------------ os

    /** Reads Build.VERSION: release string, SDK int, plus the pure [androidCodename] mapping. */
    fun osFacts(): OsFacts = runCatching {
        val sdkInt = Build.VERSION.SDK_INT
        OsFacts(
            release = Build.VERSION.RELEASE?.trim().orEmpty(),
            sdkInt = sdkInt,
            codename = androidCodename(sdkInt),
        )
    }.getOrElse { OsFacts(release = "", sdkInt = 0, codename = androidCodename(0)) }

    /** Pure: friendly name for an SDK level ("Android 14 (Upside Down Cake)"). */
    fun androidCodename(sdkInt: Int): String = when {
        sdkInt <= 0 -> "Unknown Android version"
        sdkInt > 36 -> "Newer than Android 16"
        sdkInt == 36 -> "Android 16 (Baklava)"
        sdkInt == 35 -> "Android 15 (Vanilla Ice Cream)"
        sdkInt == 34 -> "Android 14 (Upside Down Cake)"
        sdkInt == 33 -> "Android 13 (Tiramisu)"
        sdkInt == 32 -> "Android 12L (Snow Cone v2)"
        sdkInt == 31 -> "Android 12 (Snow Cone)"
        sdkInt == 30 -> "Android 11 (Red Velvet Cake)"
        sdkInt == 29 -> "Android 10 (Quince Tart)"
        else -> "Older than Android 10"
    }

    /** Pure: "Android 14 · Android 14 (Upside Down Cake) · API 34", skipping blanks. */
    fun osLabel(facts: OsFacts): String = listOfNotNull(
        facts.release.trim().takeIf { it.isNotEmpty() }?.let { "Android $it" },
        facts.codename.trim().takeIf { it.isNotEmpty() },
        "API ${facts.sdkInt}",
    ).joinToString(" · ")

    // -------------------------------------------------------------- device

    /** Reads the device identity from the one M33 Build read (device/DeviceProfiles.identity). */
    fun deviceFacts(): DeviceFacts = runCatching {
        val identity = DeviceProfiles.identity
        DeviceFacts(
            manufacturer = identity.manufacturer.trim(),
            model = identity.model.trim(),
        )
    }.getOrElse { DeviceFacts(manufacturer = "", model = "") }

    /**
     * Pure: "Google Pixel 7" — the maker is prefixed only when the model does not
     * already start with it (in which case the model string is kept verbatim).
     */
    fun deviceLabel(facts: DeviceFacts): String {
        val manufacturer = facts.manufacturer.trim()
        val model = facts.model.trim()
        return when {
            model.isEmpty() -> manufacturer
            manufacturer.isEmpty() -> model
            model.startsWith(manufacturer, ignoreCase = true) -> model
            else -> "$manufacturer $model"
        }
    }

    // ------------------------------------------------------------- storage

    /** Internal storage of the data partition holding [Context.getFilesDir], via StatFs. */
    fun internalStorage(context: Context): StorageFacts = runCatching {
        val stat = StatFs(context.filesDir.absolutePath)
        storageFromBlocks(
            blockCount = stat.blockCountLong,
            freeBlocks = stat.availableBlocksLong,
            blockSize = stat.blockSizeLong,
        )
    }.getOrElse { StorageFacts(totalBytes = 0L, freeBytes = 0L) }

    /** Pure: StatFs block math (total, free) in bytes, clamped at zero. */
    fun storageFromBlocks(blockCount: Long, freeBlocks: Long, blockSize: Long): StorageFacts {
        val size = blockSize.coerceAtLeast(0L)
        return StorageFacts(
            totalBytes = (blockCount.coerceAtLeast(0L) * size),
            freeBytes = (freeBlocks.coerceAtLeast(0L) * size),
        )
    }

    /** Pure: "41.2 GB free of 118.6 GB". */
    fun storageLabel(facts: StorageFacts): String =
        "${formatBytes(facts.freeBytes)} free of ${formatBytes(facts.totalBytes)}"

    // --------------------------------------------------------- app data

    /** Recursive size of [Context.getFilesDir] plus [Context.getCacheDir]. */
    fun appDataUsage(context: Context): AppDataUsage = runCatching {
        AppDataUsage(
            filesBytes = dirSize(context.filesDir),
            cacheBytes = dirSize(context.cacheDir),
        )
    }.getOrElse { AppDataUsage(filesBytes = 0L, cacheBytes = 0L) }

    /** Pure: recursive byte size of [dir]; a null/unreadable directory counts as 0. */
    fun dirSize(dir: File?): Long {
        val entries = dir?.listFiles() ?: return 0L
        var total = 0L
        for (entry in entries) {
            total += if (entry.isDirectory) dirSize(entry) else entry.length()
        }
        return total
    }

    /** Pure: "12.3 MB (files 11.1 MB · cache 1.2 MB)". */
    fun appDataLabel(usage: AppDataUsage): String =
        "${formatBytes(usage.totalBytes)} (files ${formatBytes(usage.filesBytes)} · cache ${formatBytes(usage.cacheBytes)})"

    // --------------------------------------------------------- formatting

    /** Pure: bytes as MiB (binary), e.g. 12897484 -> 12.299... */
    fun bytesToMiB(bytes: Long): Double = bytes / BYTES_PER_MIB.toDouble()

    /**
     * Pure: human-readable size with 1024-based math and a one-decimal value:
     * "900 B", "512.0 KB", "12.3 MB", "2.5 GB". Negative/unknown input is [UNKNOWN].
     */
    fun formatBytes(bytes: Long): String = when {
        bytes < 0L -> UNKNOWN
        bytes < BYTES_PER_KIB -> "$bytes B"
        bytes < BYTES_PER_MIB -> formatUnit(bytes / BYTES_PER_KIB.toDouble(), "KB")
        bytes < BYTES_PER_GIB -> formatUnit(bytesToMiB(bytes), "MB")
        else -> formatUnit(bytes / BYTES_PER_GIB.toDouble(), "GB")
    }

    /** Pure: the same formatter pinned to MB ("12.3 MB") regardless of magnitude. */
    fun formatMiB(bytes: Long): String =
        if (bytes < 0L) UNKNOWN else formatUnit(bytesToMiB(bytes), "MB")

    private fun formatUnit(value: Double, unit: String): String =
        String.format(Locale.US, "%.1f %s", value, unit)

    // ------------------------------------------------------ update checks

    /**
     * "Check for updates" for Shiina. There is no update server to query, so this
     * returns the honest [UpdateCheckResult.NoSelfUpdateChannel] instead of a
     * pretend probe — the UI must not show "Up to date" for a check that cannot
     * happen. Kept free of Context/network so it is trivially testable.
     */
    fun checkForUpdates(): UpdateCheckResult = UpdateCheckResult.NoSelfUpdateChannel

    /** Pure: wording for the About row; says plainly that nothing was checked. */
    fun updateCheckLabel(result: UpdateCheckResult): String = when (result) {
        UpdateCheckResult.NoSelfUpdateChannel ->
            "No self-update channel — Shiina has no server of its own, so there is nothing to check here"
    }
}

/** App identity: [versionName] plus [versionCode] from PackageManager (or a pure fallback). */
data class AppVersionInfo(val versionName: String, val versionCode: Long)

/** Android platform facts: Build.VERSION release + SDK int and the pure codename. */
data class OsFacts(val release: String, val sdkInt: Int, val codename: String)

/** Hardware facts from the Build fields. */
data class DeviceFacts(val manufacturer: String, val model: String)

/** Internal storage in bytes (StatFs on the app data partition). */
data class StorageFacts(val totalBytes: Long, val freeBytes: Long) {
    val usedBytes: Long get() = (totalBytes - freeBytes).coerceAtLeast(0L)
}

/** Bytes Shiina itself occupies on disk: filesDir plus cacheDir. */
data class AppDataUsage(val filesBytes: Long, val cacheBytes: Long) {
    val totalBytes: Long get() = filesBytes + cacheBytes
}

/**
 * Honest outcome of an update check. Only [NoSelfUpdateChannel] can happen today:
 * Shiina ships no updater, so there is no version to compare against and no
 * download to offer.
 */
sealed interface UpdateCheckResult {
    data object NoSelfUpdateChannel : UpdateCheckResult
}
