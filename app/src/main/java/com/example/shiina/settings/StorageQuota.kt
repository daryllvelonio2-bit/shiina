package com.example.shiina.settings

import android.content.Context
import android.content.SharedPreferences
import com.example.shiina.backup.BackupZipEngine
import java.io.File

/**
 * IMP-199 storage quota/cleanup manager (prefs + LRU eviction plan).
 * Sizes come from [BackupZipEngine.dirBytes]; nothing here invents a size.
 * Manual cleanup is the only auto-action: eviction of the *oldest* run
 * screenshot frames / source-pixels when a category is over quota. No
 * silent deletion, no auto-wipe of user files.
 */
class StorageQuotaPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    var sandboxQuotaMb: Long
        get() = prefs.getLong(KEY_SANDBOX, DEFAULT_SANDBOX_MB)
        set(v) { prefs.edit().putLong(KEY_SANDBOX, v.coerceAtLeast(0L)).apply() }

    var runFramesQuotaMb: Long
        get() = prefs.getLong(KEY_RUNS, DEFAULT_RUNS_MB)
        set(v) { prefs.edit().putLong(KEY_RUNS, v.coerceAtLeast(0L)).apply() }

    var sourcePixelsQuotaMb: Long
        get() = prefs.getLong(KEY_PIXELS, DEFAULT_PIXELS_MB)
        set(v) { prefs.edit().putLong(KEY_PIXELS, v.coerceAtLeast(0L)).apply() }

    var browserCacheQuotaMb: Long
        get() = prefs.getLong(KEY_BROWSER, DEFAULT_BROWSER_MB)
        set(v) { prefs.edit().putLong(KEY_BROWSER, v.coerceAtLeast(0L)).apply() }

    var voicePacksQuotaMb: Long
        get() = prefs.getLong(KEY_VOICE, DEFAULT_VOICE_MB)
        set(v) { prefs.edit().putLong(KEY_VOICE, v.coerceAtLeast(0L)).apply() }

    var cachedApksQuotaMb: Long
        get() = prefs.getLong(KEY_APKS, DEFAULT_APKS_MB)
        set(v) { prefs.edit().putLong(KEY_APKS, v.coerceAtLeast(0L)).apply() }

    companion object {
        const val FILE = "shiina_storage_quota"
        const val DEFAULT_SANDBOX_MB = 1024L
        const val DEFAULT_RUNS_MB = 256L
        const val DEFAULT_PIXELS_MB = 256L
        const val DEFAULT_BROWSER_MB = 256L
        const val DEFAULT_VOICE_MB = 512L
        const val DEFAULT_APKS_MB = 512L
        private const val KEY_SANDBOX = "sandbox_mb"
        private const val KEY_RUNS = "runs_mb"
        private const val KEY_PIXELS = "pixels_mb"
        private const val KEY_BROWSER = "browser_mb"
        private const val KEY_VOICE = "voice_mb"
        private const val KEY_APKS = "apks_mb"
    }
}

object StorageBreakdown {
    data class Category(
        val key: String,
        val label: String,
        val dir: File?,
        val quotaMb: Long,
        val bytes: Long,
    ) {
        val quotaBytes: Long get() = quotaMb * 1024 * 1024
        val overQuota: Boolean get() = quotaMb > 0 && bytes > quotaBytes
        val pct: Int get() = if (quotaBytes > 0L) ((bytes * 100L) / quotaBytes).toInt().coerceIn(0, 999) else 0
        /** Manual "Clear" is offered only for regenerable stores. */
        val clearable: Boolean get() = key in CLEARABLE_KEYS
    }

    /** Categories whose contents "Clear" may delete (contents only, dir kept). */
    val CLEARABLE_KEYS: Set<String> = setOf("runs", "source-pixels", "browser-cache", "cached-apks")

    fun categories(context: Context, prefs: StorageQuotaPrefs): List<Category> {
        val app = context.applicationContext
        fun cat(key: String, label: String, dir: File?, quota: Long) =
            Category(key, label, dir, quota, dir?.let { BackupZipEngine.dirBytes(it) } ?: 0L)
        val updatesDir = File(app.cacheDir, "updates")
        // Cached-APK bytes are the .apk files only (Updater.cachedApkBytes
        // rule); the dir itself also holds .tmp partials the updater owns.
        val apkBytes = updatesDir.listFiles()?.let {
            com.example.shiina.update.Updater.cachedApkBytes(it.toList())
        } ?: 0L
        return listOf(
            // IMP-199: sandbox rootfs dir (filesDir/sandbox/rootfs/), not the
            // whole sandbox tree — skills/home/workspaces are separate rows
            // in the full breakdown below.
            cat("sandbox", "Sandbox rootfs · filesDir/sandbox/rootfs/", com.example.shiina.files.SandboxWorkspaceDirs.rootfsDir(app), prefs.sandboxQuotaMb),
            cat("runs", "Run recordings · filesDir/runs/", File(app.filesDir, "runs"), prefs.runFramesQuotaMb),
            cat("source-pixels", "Source pixels · filesDir/source-pixels/", File(app.filesDir, "source-pixels"), prefs.sourcePixelsQuotaMb),
            // Browser cache = cacheDir minus the updater's updates/ subdir,
            // so the two rows never double-count and clearing the browser
            // cache row cannot delete a ready update APK.
            Category(
                "browser-cache", "Browser cache · cacheDir/", app.cacheDir, prefs.browserCacheQuotaMb,
                (BackupZipEngine.dirBytes(app.cacheDir) - BackupZipEngine.dirBytes(updatesDir)).coerceAtLeast(0L),
            ),
            Category("cached-apks", "Cached APKs · cacheDir/updates/", updatesDir, prefs.cachedApksQuotaMb, apkBytes),
            cat("voice-packs", "Voice packs · filesDir/voice-packs/", File(app.filesDir, "voice-packs"), prefs.voicePacksQuotaMb),
        )
    }

    /**
     * Oldest-first eviction candidates (frames + source-pixels only — the
     * two regenerable stores) until [targetBytes] is freed. Voice packs,
     * sandbox, browser cache and cached APKs are never auto-listed:
     * those are cleared only by the explicit manual "Clear" action.
     */
    fun evictionCandidates(category: Category, targetBytes: Long): List<File> {
        val dir = category.dir ?: return emptyList()
        if (targetBytes <= 0L || category.key !in setOf("runs", "source-pixels")) return emptyList()
        val files = dir.walkTopDown().filter { it.isFile }
            .sortedBy { it.lastModified() }
        val out = mutableListOf<File>()
        var freed = 0L
        for (f in files) {
            if (freed >= targetBytes) break
            out += f
            freed += f.length()
        }
        return out
    }

    fun humanBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        bytes < 1024 * 1024 * 1024 -> "${bytes / (1024 * 1024)} MB"
        else -> "${bytes / (1024 * 1024 * 1024)} GB"
    }

    /**
     * Deletes ONLY [dir]'s contents (dir kept) and returns measured freed
     * bytes. [spareDir] (the updater's `updates/` subdir when clearing the
     * browser-cache row) is never descended into, so a ready update APK
     * survives a browser-cache clear. Refuses dirs outside [root].
     */
    fun clearContents(dir: File?, root: File, spareDir: File? = null): Long {
        val target = dir ?: return 0L
        val targetCanon = runCatching { target.canonicalPath }.getOrDefault(target.absolutePath)
        val rootCanon = runCatching { root.canonicalPath }.getOrDefault(root.absolutePath)
        if (targetCanon != rootCanon && !targetCanon.startsWith(rootCanon + File.separator)) return 0L
        if (!target.exists()) return 0L
        val before = BackupZipEngine.dirBytes(target)
        val spareCanon = spareDir?.let {
            runCatching { it.canonicalPath }.getOrDefault(it.absolutePath)
        }
        target.listFiles()?.forEach { child ->
            val childCanon = runCatching { child.canonicalPath }.getOrDefault(child.absolutePath)
            if (childCanon == spareCanon) return@forEach
            if (childCanon.startsWith(targetCanon + File.separator) || childCanon == targetCanon) {
                child.deleteRecursively()
            }
        }
        val after = BackupZipEngine.dirBytes(target)
        return (before - after).coerceAtLeast(0L)
    }

    fun overQuotaLines(categories: List<Category>): List<String> =
        categories.filter { it.overQuota }.map {
            "${it.label} is ${humanBytes(it.bytes)} (${it.pct}% of ${it.quotaMb} MB quota)"
        }
}
