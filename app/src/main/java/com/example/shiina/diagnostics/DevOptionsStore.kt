package com.example.shiina.diagnostics

import android.content.Context
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.settings.KeyCipher
import com.example.shiina.settings.KeystoreKeyCipher
import org.json.JSONObject
import java.io.File

/**
 * P234 developer-option switches, persisted as one JSON document at
 * `filesDir/diag/dev-options.json`.
 *
 * LIVE READERS (host, verified by grep): `ChatLoopRunner` reads this store
 * once per run — `verboseLoopLog` mirrors every RunEvent into DiagLog and
 * `recordRunHistory` gates the P238 RunRecordStore.recordRun write (both
 * terminal paths). So those two switches DO change behavior today.
 * `mockLocationEnabled` has no reader anywhere (no location code consults
 * it; Android mock providers are untouched) and `captureScreenshotsForRuns`
 * has no reader either (run records store no screenshots) — the options
 * screen says exactly that per row.
 *
 * P238 traces fields (`tracesEndpoint`/`tracesHeaderName`/`tracesHeaderValue`):
 * read by `runrecords/OtlpSender.send(context, runId)` — the run-records
 * "Send traces (OTLP)" action. Blank endpoint = sender reports
 * not-configured and sends nothing. The header VALUE is a secret (P236):
 * [save] seals it (`tracesHeaderValueSealed`, Keystore via
 * [SecretEnvelope]) and [load] unseals it; a legacy plaintext
 * `tracesHeaderValue` from an older build is read once and rewritten
 * sealed on the next save. The pure [toJson]/[fromJson] halves take an
 * optional cipher (null = legacy plaintext, for JVM tests) exactly like
 * `SettingsPrefs`.
 */
data class DevOptions(
    /** Read by ChatLoopRunner: mirrors every RunEvent into DiagLog when true. */
    val verboseLoopLog: Boolean = false,
    /** Read by ChatLoopRunner: gates RunRecordStore.recordRun on both terminal paths. */
    val recordRunHistory: Boolean = true,
    // CHAT-DEBUG: gates debug/ChatDebugRecorder (per-conversation chat transcript incl.
    // thinking). Off by default; remove with the debug/ cleanup.
    /** Read by ChatLoopRunner + ChatModels via debug/ChatDebugRecorder when true. */
    val recordChatDebug: Boolean = false,
    /** No reader anywhere yet. No location code consults this. */
    val mockLocationEnabled: Boolean = false,
    /** No reader yet: run records store no screenshots. */
    val captureScreenshotsForRuns: Boolean = false,
    /**
     * P238: OTLP traces endpoint, e.g. `https://collector.example/v1/traces`
     * or `http://localhost:4318/v1/traces`. Blank (default) = OtlpSender
     * reports not-configured and sends nothing. Validated at send time by
     * `runrecords/OtlpSender.endpoint` (https, or http to a
     * localhost/private/`.local` host; no credentials, no fragment).
     */
    val tracesEndpoint: String = "",
    /**
     * P238: optional single custom header name sent with the OTLP POST
     * (Shiina defaults its dialog to `Authorization`; blank here). Only sent
     * when [tracesHeaderValue] is non-empty; validated by
     * `runrecords/OtlpSender.validHeader` (token shape, reserved names
     * rejected).
     */
    val tracesHeaderName: String = "",
    /**
     * P238: optional custom header value. Sealed at rest (P236, see store
     * KDoc); sent only on the explicit user-initiated run-record export.
     */
    val tracesHeaderValue: String = "",
)

/** org.json store for [DevOptions] under `filesDir/diag/dev-options.json` (same pattern as CallPersonaStore). */
object DevOptionsStore {

    const val DIR_NAME = "diag"
    const val FILE_NAME = "dev-options.json"

    fun file(context: Context): File {
        val dir = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }
        return File(dir, FILE_NAME)
    }

    private fun cipher(): KeyCipher = KeystoreKeyCipher()

    /** Loads the switches; a missing/corrupt file yields the defaults in [DevOptions]. */
    @Synchronized
    fun load(context: Context): DevOptions {
        val f = file(context)
        if (!f.isFile) return DevOptions()
        return runCatching { fromJson(JSONObject(f.readText()), cipher()) }.getOrDefault(DevOptions())
    }

    /**
     * Persists [options] as the single dev-options document. The header
     * value is sealed; a keystore that cannot seal skips the write
     * entirely (previous document stays), never a plaintext write.
     */
    @Synchronized
    fun save(context: Context, options: DevOptions) {
        runCatching { file(context).writeText(toJson(options, cipher()).toString()) }
    }

    fun toJson(options: DevOptions, cipher: KeyCipher? = null): JSONObject =
        JSONObject()
            .put("verboseLoopLog", options.verboseLoopLog)
            .put("recordRunHistory", options.recordRunHistory)
            .put("recordChatDebug", options.recordChatDebug)
            .put("mockLocationEnabled", options.mockLocationEnabled)
            .put("captureScreenshotsForRuns", options.captureScreenshotsForRuns)
            .put("tracesEndpoint", options.tracesEndpoint)
            .put("tracesHeaderName", options.tracesHeaderName)
            .apply {
                if (cipher != null && options.tracesHeaderValue.isNotBlank()) {
                    put("tracesHeaderValueSealed", SecretEnvelope.sealText(cipher, options.tracesHeaderValue))
                } else if (options.tracesHeaderValue.isNotBlank()) {
                    put("tracesHeaderValue", options.tracesHeaderValue)
                }
            }

    /** Pure parse: unknown/missing keys fall back to the [DevOptions] defaults above. */
    fun fromJson(o: JSONObject, cipher: KeyCipher? = null): DevOptions {
        val defaults = DevOptions()
        return DevOptions(
            verboseLoopLog = o.optBoolean("verboseLoopLog", defaults.verboseLoopLog),
            recordRunHistory = o.optBoolean("recordRunHistory", defaults.recordRunHistory),
            recordChatDebug = o.optBoolean("recordChatDebug", defaults.recordChatDebug),
            mockLocationEnabled = o.optBoolean("mockLocationEnabled", defaults.mockLocationEnabled),
            captureScreenshotsForRuns = o.optBoolean("captureScreenshotsForRuns", defaults.captureScreenshotsForRuns),
            tracesEndpoint = o.optString("tracesEndpoint", defaults.tracesEndpoint),
            tracesHeaderName = o.optString("tracesHeaderName", defaults.tracesHeaderName),
            tracesHeaderValue = when {
                cipher == null -> o.optString("tracesHeaderValue", defaults.tracesHeaderValue)
                o.has("tracesHeaderValueSealed") ->
                    runCatching { SecretEnvelope.openText(cipher, o.optString("tracesHeaderValueSealed")) }
                        .getOrNull() ?: defaults.tracesHeaderValue
                else -> o.optString("tracesHeaderValue", defaults.tracesHeaderValue) // legacy plaintext, read once for migration
            },
        )
    }
}
