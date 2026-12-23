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

    companion object {
        const val FILE = "shiina_storage_quota"
        const val DEFAULT_SANDBOX_MB = 1024L
        const val DEFAULT_RUNS_MB = 256L
        const val DEFAULT_PIXELS_MB = 256L
        const val DEFAULT_BROWSER_MB = 256L
        const val DEFAULT_VOICE_MB = 512L
        private const val KEY_SANDBOX = "sandbox_mb"
        private const val KEY_RUNS = "runs_mb"
        private const val KEY_PIXELS = "pixels_mb"
        private const val KEY_BROWSER = "browser_mb"
        private const val KEY_VOICE = "voice_mb"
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
    }

    fun categories(context: Context, prefs: StorageQuotaPrefs): List<Category> {
        val app = context.applicationContext
        fun cat(key: String, label: String, dir: File?, quota: Long) =
            Category(key, label, dir, quota, dir?.let { BackupZipEngine.dirBytes(it) } ?: 0L)
        return listOf(
            cat("sandbox", "Sandbox · filesDir/sandbox/", File(app.filesDir, "sandbox"), prefs.sandboxQuotaMb),
            cat("runs", "Run frames · filesDir/runs/", File(app.filesDir, "runs"), prefs.runFramesQuotaMb),
            cat("source-pixels", "Source pixels · filesDir/source-pixels/", File(app.filesDir, "source-pixels"), prefs.sourcePixelsQuotaMb),
            cat("browser-cache", "Cache · cacheDir/", app.cacheDir, prefs.browserCacheQuotaMb),
            cat("voice-packs", "Voice packs · filesDir/voice-packs/", File(app.filesDir, "voice-packs"), prefs.voicePacksQuotaMb),
        )
    }

    /**
     * Oldest-first eviction candidates (frames + source-pixels only — the
     * two regenerable stores) until [targetBytes] is freed. Voice packs and
     * sandbox are downloads/user data: never auto-listed for eviction.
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

    fun overQuotaLines(categories: List<Category>): List<String> =
        categories.filter { it.overQuota }.map {
            "${it.label} is ${humanBytes(it.bytes)} (${it.pct}% of ${it.quotaMb} MB quota)"
        }
}
