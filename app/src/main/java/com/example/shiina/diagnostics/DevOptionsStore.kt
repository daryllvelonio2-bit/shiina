package com.example.shiina.diagnostics

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * P234 developer-option switches, persisted as one JSON document at
 * `filesDir/diag/dev-options.json`.
 *
 * HONEST SCOPE: these are preference-only until host code reads them. The
 * developer-options screen says so on every row. Nothing in this wave wires a
 * reader into ChatLoopRunner or anywhere else; the host wiring report names
 * the plausible read sites (verbose loop logging, run-history recording).
 */
data class DevOptions(
    /** Host could mirror each RunEvent into DiagLog when true. Not read yet. */
    val verboseLoopLog: Boolean = false,
    /** Host could gate RunRecordStore.recordRun on this. Not read yet. */
    val recordRunHistory: Boolean = true,
    /** Spec default off. No location code reads this yet. */
    val mockLocationEnabled: Boolean = false,
    /** Host could attach screenshots to run records when true. Not read yet. */
    val captureScreenshotsForRuns: Boolean = false,
)

/** org.json store for [DevOptions] under `filesDir/diag/dev-options.json` (same pattern as CallPersonaStore). */
object DevOptionsStore {

    const val DIR_NAME = "diag"
    const val FILE_NAME = "dev-options.json"

    fun file(context: Context): File {
        val dir = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }
        return File(dir, FILE_NAME)
    }

    /** Loads the switches; a missing/corrupt file yields the defaults in [DevOptions]. */
    @Synchronized
    fun load(context: Context): DevOptions {
        val f = file(context)
        if (!f.isFile) return DevOptions()
        return runCatching { fromJson(JSONObject(f.readText())) }.getOrDefault(DevOptions())
    }

    /** Persists [options] as the single dev-options document. */
    @Synchronized
    fun save(context: Context, options: DevOptions) {
        runCatching { file(context).writeText(toJson(options).toString()) }
    }

    fun toJson(options: DevOptions): JSONObject =
        JSONObject()
            .put("verboseLoopLog", options.verboseLoopLog)
            .put("recordRunHistory", options.recordRunHistory)
            .put("mockLocationEnabled", options.mockLocationEnabled)
            .put("captureScreenshotsForRuns", options.captureScreenshotsForRuns)

    /** Pure parse: unknown/missing keys fall back to the [DevOptions] defaults above. */
    fun fromJson(o: JSONObject): DevOptions {
        val defaults = DevOptions()
        return DevOptions(
            verboseLoopLog = o.optBoolean("verboseLoopLog", defaults.verboseLoopLog),
            recordRunHistory = o.optBoolean("recordRunHistory", defaults.recordRunHistory),
            mockLocationEnabled = o.optBoolean("mockLocationEnabled", defaults.mockLocationEnabled),
            captureScreenshotsForRuns = o.optBoolean("captureScreenshotsForRuns", defaults.captureScreenshotsForRuns),
        )
    }
}
