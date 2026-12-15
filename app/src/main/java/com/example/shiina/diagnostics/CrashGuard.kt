package com.example.shiina.diagnostics

import android.content.Context
import android.os.Process
import org.json.JSONObject
import java.io.File

/**
 * P234 crash guard: wraps the default uncaught-exception handler so a crash
 * is first recorded to [DiagLog] (`event="crash"`, type/message/thread +
 * capped stack), then chained to the previous handler. Never swallowed.
 * Idempotent [install]; host calls it first in `MainActivity.onCreate`
 * (host wiring, not in this wave).
 */
object CrashGuard {
    @Volatile
    private var installed = false

    @Volatile
    private var previous: Thread.UncaughtExceptionHandler? = null

    @Volatile
    private var wrapper: Thread.UncaughtExceptionHandler? = null

    fun isInstalled(): Boolean = installed

    @Synchronized
    fun install(context: Context) {
        DiagLog.bind(context)
        if (installed) return
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        previous = prev?.takeIf { it !== wrapper }
        val handler = Thread.UncaughtExceptionHandler { thread, error ->
            runCatching {
                DiagLog.recordAt(
                    atMs = System.currentTimeMillis(),
                    event = "crash",
                    detail = buildString {
                        append(error.javaClass.name); append(": ")
                        append(error.message.orEmpty())
                        append(" on thread "); append(thread.name); append('\n')
                        append(error.stackTraceToString())
                    },
                )
            }
            val chain = previous
            if (chain != null && chain !== wrapper) {
                chain.uncaughtException(thread, error)
            } else {
                Process.killProcess(Process.myPid())
            }
        }
        wrapper = handler
        Thread.setDefaultUncaughtExceptionHandler(handler)
        installed = true
    }
}

/**
 * P234 developer-option switches at `filesDir/diag/dev-options.json`.
 * Preference-only until host code reads them (ChatLoopRunner does not);
 * the screen says so on every row.
 */
data class DevOptions(
    val verboseLoopLog: Boolean = false,
    val recordRunHistory: Boolean = true,
    val mockLocationEnabled: Boolean = false,
    val captureScreenshotsForRuns: Boolean = false,
)

object DevOptionsStore {
    const val DIR_NAME = "diag"
    const val FILE_NAME = "dev-options.json"

    fun file(context: Context): File {
        val dir = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }
        return File(dir, FILE_NAME)
    }

    @Synchronized
    fun load(context: Context): DevOptions {
        val f = file(context)
        if (!f.isFile) return DevOptions()
        return runCatching { fromJson(JSONObject(f.readText())) }.getOrDefault(DevOptions())
    }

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

    fun fromJson(o: JSONObject): DevOptions {
        val d = DevOptions()
        return DevOptions(
            verboseLoopLog = o.optBoolean("verboseLoopLog", d.verboseLoopLog),
            recordRunHistory = o.optBoolean("recordRunHistory", d.recordRunHistory),
            mockLocationEnabled = o.optBoolean("mockLocationEnabled", d.mockLocationEnabled),
            captureScreenshotsForRuns = o.optBoolean("captureScreenshotsForRuns", d.captureScreenshotsForRuns),
        )
    }
}
