package com.example.shiina.selfcheck

import android.content.Context
import android.content.pm.PackageManager
import android.os.StatFs
import android.provider.Settings
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.core.device.shell.KeyInjection
import com.example.shiina.settings.ComponentList
import com.example.shiina.settings.DeviceAccess
import com.example.shiina.settings.ProviderStore
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.settings.TtsEngine
import java.io.File
import java.util.Locale

/**
 * P102 — one self-check row. [detail] always comes from the real call that
 * produced it; a row whose check could not run is [Status.SKIPPED] with the
 * reason, never a guessed pass. ([UNKNOWN] is kept as the legacy spelling
 * of a row that ran but could not tell; both render as "unknown" in the
 * report header counts via [SelfCheckSummary].)
 */
enum class SelfCheckStatus { PASS, FAIL, PARTIAL, UNKNOWN, SKIPPED }

/**
 * P102 overall verdicts, derived by [SelfCheckSummary.of] from the rows:
 * every row passed → [PASS]; any failure with no partial/skipped → [FAIL];
 * failures mixed with passes, any partial row, or skipped rows beside ran
 * rows → [PARTIAL]; nothing ran at all (no rows, or every row
 * skipped/unknown) → [SKIPPED].
 */
enum class SelfCheckVerdict { PASS, PARTIAL, FAIL, SKIPPED }

/** Counts behind the P102 overall line ("3 pass · 1 partial · 2 failed · 1 skipped"). */
data class SelfCheckSummary(
    val pass: Int = 0,
    val partial: Int = 0,
    val failed: Int = 0,
    val skipped: Int = 0,
    val unknown: Int = 0,
) {
    val total: Int get() = pass + partial + failed + skipped + unknown

    /** P102 wording: pass / partial / failed / skipped (unknown counts as skipped). */
    val verdict: SelfCheckVerdict get() = ofCounts(pass, partial, failed, skipped + unknown)

    /** One-line overall, e.g. "18 pass · 2 partial · 1 failed · 1 skipped". */
    fun line(): String =
        "$pass pass · $partial partial · $failed failed · ${skipped + unknown} skipped"

    companion object {
        fun of(rows: List<SelfCheckRow>): SelfCheckSummary {
            var pass = 0; var partial = 0; var failed = 0; var skipped = 0; var unknown = 0
            rows.forEach { row ->
                when (row.status) {
                    SelfCheckStatus.PASS -> pass++
                    SelfCheckStatus.PARTIAL -> partial++
                    SelfCheckStatus.FAIL -> failed++
                    SelfCheckStatus.SKIPPED -> skipped++
                    SelfCheckStatus.UNKNOWN -> unknown++
                }
            }
            return SelfCheckSummary(pass, partial, failed, skipped, unknown)
        }

        /** Pure verdict rule shared with [verdict]. */
        fun ofCounts(pass: Int, partial: Int, failed: Int, skipped: Int): SelfCheckVerdict = when {
            pass + partial + failed == 0 -> SelfCheckVerdict.SKIPPED
            failed == 0 && partial == 0 && skipped == 0 -> SelfCheckVerdict.PASS
            failed > 0 && pass == 0 && partial == 0 && skipped == 0 -> SelfCheckVerdict.FAIL
            else -> SelfCheckVerdict.PARTIAL
        }
    }
}

/** One rendered row: [title], its [status], and the real-call [detail]. */
data class SelfCheckRow(
    val title: String,
    val status: SelfCheckStatus,
    val detail: String,
    /** IMP-094: one-tap fix action attached by the runner (opens the relevant system page). Null renders no action. */
    val fixIntent: android.content.Intent? = null,
)

/**
 * P233 — the on-device self-check runner. Every check below performs a
 * real app-side call through a public API and reports the value that call
 * returned:
 *
 * 1. App version — `PackageManager.getPackageInfo` (versionName/Code).
 * 2. Providers — `ProviderStore.load(context).size` (public load; the
 *    count only, never key material).
 * 3. Language prefs — `SettingsPrefs.getLanguage` / `getLanguageTag`
 *    (public getters, SettingsPrefs.kt:167-176).
 * 4. Device accesses — one row per `DeviceAccess.rows(context)` entry,
 *    reporting each row's real `granted`/`supported` booleans. A granted
 *    access passes; a supported-but-not-granted access fails with
 *    "not granted" (that is the honest state, not a broken app); an
 *    unsupported access is SKIPPED ("not supported on this device";
 *    [SelfCheckSummary] counts SKIPPED and the legacy UNKNOWN together).
 * 5. Notification listener — direct `Settings.Secure` read of
 *    `enabled_notification_listeners` via [ComponentList], cross-checked
 *    against `DeviceAccess.notificationAccessEnabled`.
 * 6. Storage — `StatFs` on `filesDir`: total/available bytes, plus a
 *    recursive walk counting files under `filesDir` (count only).
 * 7. Text-to-speech — `TtsEngine.installedEngines(context)` (public
 *    companion, PackageManager query; no engine is created) plus the
 *    persisted choice from `SettingsPrefs.getTtsEngine`. There is no
 *    public live-engine state to read without constructing a
 *    `TextToSpeech`, so "engine ready" is UNKNOWN by design — this check
 *    never starts an engine just to claim readiness.
 *
 * Nothing here touches the network, keys, or message contents.
 */
object SelfCheckRunner {

    /** Runs every check. Each check is isolated: a throw becomes UNKNOWN. */
    fun run(context: Context): List<SelfCheckRow> {
        val app = context.applicationContext
        return listOf(
            runCatchingRow("App version") { appVersion(app) },
            runCatchingRow("Providers saved") { providers(app) },
            runCatchingRow("Language preference") { language(app) },
            runCatchingRow("Notification listener") { notificationListener(app) },
            runCatchingRow("Internal storage (filesDir)") { storage(app) },
            runCatchingRow("Text-to-speech engines") { tts(app) },
        ) + deviceAccessRows(app) + listOf(runCatchingRow("Key injection (helper)") { keyInjection(app) })
    }

    /**
     * M30 — key-injection permission of the phone-control helper: a refused key press is a vendor
     * security switch (Developer options, "USB debugging (Security settings)"), not a bug, so the
     * row says exactly that instead of a generic failure.
     */
    private fun keyInjection(app: Context): SelfCheckRow {
        val state: Int? = runCatching { PhoneServices.of(app)?.hub?.shell?.value?.keyInjectState() }.getOrNull()
        val detail = KeyInjection.diagnostics(state)
        val status = when (state) {
            // IMP-147: null = helper absent/unreadable — never PASS on no
            // evidence. UNKNOWN (held by the helper) is SKIPPED; a real
            // OK is PASS; a refusal is PARTIAL.
            null -> SelfCheckStatus.SKIPPED
            KeyInjection.OK -> SelfCheckStatus.PASS
            KeyInjection.UNKNOWN -> SelfCheckStatus.SKIPPED
            else -> SelfCheckStatus.PARTIAL
        }
        return SelfCheckRow(title = "Key injection (helper)", status = status, detail = detail)
    }

    /** One-line plain-text report for clipboard/GitHub issue bodies. Pure. */
    fun reportText(rows: List<SelfCheckRow>, resStringCount: Int? = null): String = buildString {
        appendLine("Shiina self-check")
        val summary = SelfCheckSummary.of(rows)
        appendLine("Overall: ${summary.verdict.name.lowercase(Locale.ROOT)} (${summary.line()})")
        for (row in rows) {
            appendLine("[${reportStatus(row.status)}] ${row.title} — ${row.detail}")
        }
        if (resStringCount != null) {
            appendLine("strings.xml resource strings: $resStringCount")
        }
    }

    /** Report spelling: PASS→pass, FAIL→fail, PARTIAL→partial, UNKNOWN→unknown, SKIPPED→skipped. */
    internal fun reportStatus(status: SelfCheckStatus): String = when (status) {
        SelfCheckStatus.PASS -> "pass"
        SelfCheckStatus.FAIL -> "fail"
        SelfCheckStatus.PARTIAL -> "partial"
        SelfCheckStatus.UNKNOWN -> "unknown"
        SelfCheckStatus.SKIPPED -> "skipped"
    }

    /**
     * P102/P233 — the GitHub new-issue URL with the report prefilled as the
     * body. Pure string work (JVM-tested): the host opens it with ACTION_VIEW.
     * The [title] is truncated to 120 chars and the [report] body to
     * [MAX_ISSUE_BODY_CHARS] (with an explicit truncation note appended) so
     * the URL stays under browser/manifest intent length limits — a silent
     * ACTION_VIEW failure on an over-long URL would lose the report.
     */
    fun githubIssueUrl(report: String, title: String = ISSUE_TITLE): String {
        val base = ISSUE_NEW_URL
        val cleanTitle = title.lineSequence().firstOrNull().orEmpty().take(120)
        val encodedTitle = encodeQuery(cleanTitle)
        val body = if (report.length > MAX_ISSUE_BODY_CHARS) {
            report.take(MAX_ISSUE_BODY_CHARS) + "\n…(report truncated to fit the issue URL; use Copy diagnostics for the full text)"
        } else {
            report
        }
        val encodedBody = encodeQuery(body)
        return "$base?title=$encodedTitle&body=$encodedBody"
    }

    /** Max report chars prefilled into the GitHub issue body (see [githubIssueUrl]). */
    const val MAX_ISSUE_BODY_CHARS: Int = 6000

    private fun encodeQuery(value: String): String =
        java.net.URLEncoder.encode(value, Charsets.UTF_8.name())

    const val ISSUE_TITLE = "Shiina self-check report"

    /**
     * Upstream Shiina's new-issue page: Shiina has no repo of its own yet, so
     * the prefilled report currently lands on Shiina's tracker. Repointing
     * this (and settings/SettingsLinks.kt) is a repo-URL decision tracked
     * as blocked-host — the prefilling behaviour itself is real either way.
     */
    const val ISSUE_NEW_URL = "https://github.com/daryllvelonio2-bit/shiina/issues/new"

    // --- individual checks (each returns its row from a real call) ----------

    private fun appVersion(context: Context): SelfCheckRow {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val code: Long = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION") info.versionCode.toLong()
        }
        val name = info.versionName?.takeIf { it.isNotBlank() } ?: "unknown"
        return SelfCheckRow(
            title = "App version",
            status = SelfCheckStatus.PASS,
            detail = "${info.packageName} versionName=$name versionCode=$code",
        )
    }

    private fun providers(context: Context): SelfCheckRow {
        val loaded = ProviderStore.load(context)
        return SelfCheckRow(
            title = "Providers saved",
            status = SelfCheckStatus.PASS,
            detail = "ProviderStore.load returned ${loaded.size} provider(s)",
        )
    }

    private fun language(context: Context): SelfCheckRow {
        val label = SettingsPrefs.getLanguage(context)
        val tag = SettingsPrefs.getLanguageTag(context)
        return SelfCheckRow(
            title = "Language preference",
            status = SelfCheckStatus.PASS,
            detail = "SettingsPrefs language=\"$label\" languageTag=\"$tag\"",
        )
    }

    private fun notificationListener(context: Context): SelfCheckRow {
        val raw = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners",
        )
        val listed = ComponentList.isPackageListed(raw, context.packageName)
        val viaApi = DeviceAccess.notificationAccessEnabled(context)
        val enabled = listed || viaApi
        return SelfCheckRow(
            title = "Notification listener",
            status = if (enabled) SelfCheckStatus.PASS else SelfCheckStatus.FAIL,
            detail = "Settings.Secure enabled_notification_listeners lists this package: $listed; " +
                "DeviceAccess.notificationAccessEnabled: $viaApi",
        )
    }

    private fun storage(context: Context): SelfCheckRow {
        val filesDir: File = context.filesDir
        val stat = StatFs(filesDir.path)
        val total = stat.totalBytes
        val available = stat.availableBytes
        val fileCount = countFiles(filesDir)
        val usedPct = if (total > 0) ((total - available) * 100 / total).toInt() else -1
        return SelfCheckRow(
            title = "Internal storage (filesDir)",
            status = if (available > 0) SelfCheckStatus.PASS else SelfCheckStatus.FAIL,
            detail = "filesDir=${filesDir.path}; StatFs total=${formatBytes(total)} " +
                "available=${formatBytes(available)}${if (usedPct >= 0) " ($usedPct% used)" else ""}; " +
                "$fileCount file(s) under filesDir",
        )
    }

    private fun tts(context: Context): SelfCheckRow {
        val engines = TtsEngine.installedEngines(context)
        val chosen = SettingsPrefs.getTtsEngine(context)
        val status = when {
            engines.isEmpty() -> SelfCheckStatus.FAIL
            chosen != null && chosen !in engines -> SelfCheckStatus.FAIL
            else -> SelfCheckStatus.PASS
        }
        return SelfCheckRow(
            title = "Text-to-speech engines",
            status = status,
            detail = "PackageManager found ${engines.size} engine(s) ${engines.joinToString()}" +
                "; persisted choice=${chosen ?: "(system default)"}" +
                "; live engine readiness: unknown (no public live-state API; none was started)",
        )
    }

    private fun deviceAccessRows(context: Context): List<SelfCheckRow> =
        DeviceAccess.rows(context).map { row ->
            val status = when {
                !row.supported -> SelfCheckStatus.SKIPPED
                row.granted -> SelfCheckStatus.PASS
                else -> SelfCheckStatus.FAIL
            }
            val detail = if (!row.supported) {
                "DeviceAccess reports supported=false, granted=${row.granted} on this device"
            } else {
                "DeviceAccess granted=${row.granted} supported=${row.supported}"
            }
            // IMP-094: attach the one-tap fix (the same system-settings intent
            // the Permissions page opens) so FAIL/PARTIAL rows are actionable.
            val fix = if (status == SelfCheckStatus.FAIL || status == SelfCheckStatus.PARTIAL) {
                row.settingsIntent
            } else {
                null
            }
            SelfCheckRow(title = row.label, status = status, detail = detail, fixIntent = fix)
        }

    // --- helpers ------------------------------------------------------------

    private fun runCatchingRow(title: String, block: () -> SelfCheckRow): SelfCheckRow =
        runCatching(block).getOrElse { error ->
            SelfCheckRow(
                title = title,
                status = SelfCheckStatus.SKIPPED,
                detail = "check could not run: ${error.javaClass.simpleName}: ${error.message ?: "no message"}",
            )
        }

    private fun countFiles(dir: File): Int =
        dir.walkTopDown().count { it.isFile }

    /** `1234567` → `1.18 MiB`. Pure. */
    internal fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "$bytes B"
        val units = arrayOf("B", "KiB", "MiB", "GiB", "TiB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        return if (unit == 0) "$bytes B" else String.format(Locale.US, "%.2f %s", value, units[unit])
    }

    /** PackageManager presence test kept for callers that probe engines. */
    internal fun hasTtsEngine(context: Context): Boolean =
        runCatching {
            context.packageManager.queryIntentActivities(
                android.content.Intent(android.speech.tts.TextToSpeech.Engine.ACTION_CHECK_TTS_DATA),
                PackageManager.MATCH_DEFAULT_ONLY,
            ).isNotEmpty()
        }.getOrDefault(false)
}
