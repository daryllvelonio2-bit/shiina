package com.example.shiina.diagnostics

import android.content.Context
import android.os.Process

/**
 * P234 crash guard: wraps the default uncaught-exception handler so a crash
 * is first recorded to [DiagLog] (`event="crash"`, type/message/thread +
 * capped stack), then chained to the previous handler. Never swallowed.
 * Idempotent [install]; host calls it first in `MainActivity.onCreate`.
 *
 * DevOptions/DevOptionsStore live in DevOptionsStore.kt (single definition;
 * this file previously shadow-duplicated them, which made the
 * DeveloperOptionsRoot switches and the ChatLoopRunner reads resolve to
 * different types at compile time).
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
