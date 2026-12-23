package com.example.shiina.diagnostics

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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

    /**
     * IMP-005: true once the stored lines have been merged in ([loadStored]
     * on the writer thread, or an implicit load on a now-blocking read).
     * Exposed so hosts can tell a pre-bind empty ring from a loaded one.
     */
    val isLoaded: Boolean
        get() = synchronized(lock) { loaded }

    private val writer = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "shiina-agent-log").apply { isDaemon = true }
    }
    private val flushPending = AtomicBoolean(false)
    @Volatile private var pendingFuture: ScheduledFuture<*>? = null
    private const val FLUSH_DELAY_MS = 1_500L

    fun file(context: Context): File =
        File(File(context.applicationContext.filesDir, DiagLog.DIR_NAME).apply { mkdirs() }, FILE_NAME)

    /** Bind once with an application context; loads any stored lines first. Call at process start (and from any entry point that may run first).
     *  IMP-005: never reads the file on the caller's thread — the merge runs
     *  on the writer thread; until it lands, reads return the in-memory ring
     *  only (see [ensureLoadedLocked]) and [isLoaded] stays false. */
    fun bind(context: Context) {
        boundContext = context.applicationContext
        writer.execute { loadStored() }
    }

    /** Merge the stored lines into memory; runs on [writer], never on Main. */
    private fun loadStored() {
        synchronized(lock) { ensureLoadedLocked() }
        scheduleFlush()
    }

    /** Record one agent-screen event. [detail] may be long; it is capped. Never throws. */
    fun record(event: String, detail: String = "") {
        val ev = event.trim()
        if (ev.isEmpty()) return
        val line = formatLine(System.currentTimeMillis(), ev, detail.take(MAX_DETAIL_CHARS))
        runCatching { Log.i(TAG, line) }
        // IMP-005: record never blocks on the stored-file load — append to
        // the in-memory ring only; the async merge (queued by [bind])
        // prepends stored lines ahead of these on completion.
        synchronized(lock) {
            ring.addLast(line)
            while (ring.size > MAX_LINES) ring.removeFirst()
        }
        scheduleFlush()
    }

    /** Newest [n] lines (oldest first); all stored lines when n <= 0.
     *  IMP-005: a read is allowed to block on the stored-file load (the
     *  Diagnostics sheet's open/click paths) — [record]/[bind] never do. */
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
            // IMP-005: mark the (async) stored-load consumed so a clear
            // issued before it lands cannot resurrect stored lines when
            // the merge runs. The queued merge then no-ops. Note the stored
            // file is not deleted here — the next [flushNow] overwrites it
            // with the (empty) ring, so the pre-load wipe is sticky.
            loaded = true
            ring.clear()
        }
        flushNow()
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

    private fun scheduleFlush() {
        if (!flushPending.compareAndSet(false, true)) return
        pendingFuture = runCatching {
            writer.schedule({
                flushPending.set(false)
                flushNow()
            }, FLUSH_DELAY_MS, TimeUnit.MILLISECONDS)
        }.getOrNull()
    }

    private fun flushNow() {
        val ctx = boundContext ?: return
        val snapshot = synchronized(lock) {
            ring.joinToString("\n") + if (ring.isEmpty()) "" else "\n"
        }
        runCatching {
            val f = file(ctx)
            val tmp = File(f.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(snapshot)
            if (!tmp.renameTo(f)) {
                f.writeText(snapshot)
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
