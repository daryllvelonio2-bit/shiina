package com.example.shiina.diagnostics

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Unified debug logger for the agent-screen (virtual display) path.
 *
 * One line per meaningful event — helper connect/disconnect, display
 * create/release, every launch (package + helper code + top app after),
 * frame source picks, preview surface picks, and task-end finish sorts —
 * so a stuck launch, a vanished helper, or a stale preview can be diagnosed
 * from the log alone instead of by guessing.
 *
 * Two sinks, both always on (no verbose switch: the events are few and the
 * ring is bounded):
 * 1. [DiagLog] (event `agent_screen`) — visible in Settings → Diagnostics,
 *    with live refresh on open.
 * 2. A plain-text file, `filesDir/diag/agent-screen.log` — pullable over adb:
 *    `adb exec-out run-as com.example.shiina cat files/diag/agent-screen.log`.
 *
 * The last [MAX_LINES] lines are kept in memory and on disk (the file is
 * rewritten from the ring on each write, so a crash mid-write cannot leave
 * a half-appended file; the cost is bounded by the ring size).
 */
object AgentScreenLog {
    const val TAG = "ShiinaScreen"
    const val FILE_NAME = "agent-screen.log"
    const val MAX_LINES = 500
    const val MAX_DETAIL_CHARS = 600

    private val lock = Any()
    private val ring = ArrayDeque<String>()

    @Volatile
    private var boundContext: Context? = null
    private var loaded = false

    fun file(context: Context): File =
        File(File(context.applicationContext.filesDir, DiagLog.DIR_NAME).apply { mkdirs() }, FILE_NAME)

    /** Bind once with an application context; loads any stored lines first. Call at process start (and from any entry point that may run first). */
    fun bind(context: Context) {
        boundContext = context.applicationContext
        synchronized(lock) { ensureLoadedLocked() }
    }

    /** Record one agent-screen event. [detail] may be long; it is capped. Never throws. */
    fun record(event: String, detail: String = "") {
        val ev = event.trim()
        if (ev.isEmpty()) return
        val line = formatLine(System.currentTimeMillis(), ev, detail.take(MAX_DETAIL_CHARS))
        runCatching { Log.i(TAG, line) }
        synchronized(lock) {
            ensureLoadedLocked()
            ring.addLast(line)
            while (ring.size > MAX_LINES) ring.removeFirst()
            persistLocked()
        }
    }

    /** Newest [n] lines (oldest first); all stored lines when n <= 0. */
    fun recent(n: Int = 0): List<String> = synchronized(lock) {
        ensureLoadedLocked()
        val all = ring.toList()
        if (n <= 0 || n >= all.size) all else all.takeLast(n)
    }

    fun size(): Int = synchronized(lock) {
        ensureLoadedLocked()
        ring.size
    }

    fun clear() {
        synchronized(lock) {
            ensureLoadedLocked()
            ring.clear()
            persistLocked()
        }
    }

    /** Whole ring as one text block (oldest first) — what Copy/export sends. */
    fun exportText(): String = synchronized(lock) {
        ensureLoadedLocked()
        ring.joinToString("\n")
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        val ctx = boundContext ?: return
        loaded = true
        val stored = runCatching {
            val f = file(ctx)
            if (!f.isFile) return@runCatching emptyList()
            f.readLines().filter { it.isNotBlank() }
        }.getOrDefault(emptyList())
        if (stored.isEmpty()) return
        val merged = (stored + ring).takeLast(MAX_LINES)
        ring.clear()
        ring.addAll(merged)
    }

    private fun persistLocked() {
        val ctx = boundContext ?: return
        runCatching {
            val f = file(ctx)
            val tmp = File(f.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(ring.joinToString("\n") + if (ring.isEmpty()) "" else "\n")
            if (!tmp.renameTo(f)) {
                f.writeText(ring.joinToString("\n") + if (ring.isEmpty()) "" else "\n")
                tmp.delete()
            }
        }
    }

    private fun formatLine(atMs: Long, event: String, detail: String): String {
        val ts = TIME_FORMAT.format(Date(atMs))
        return if (detail.isBlank()) "$ts $event" else "$ts $event $detail"
    }

    private val TIME_FORMAT = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
}
