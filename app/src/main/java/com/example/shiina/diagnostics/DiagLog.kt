package com.example.shiina.diagnostics

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** One diagnostics log line; persisted verbatim in `diag/diag.log.json`. */
data class DiagEntry(val atMs: Long, val event: String, val detail: String)

/**
 * P234 — ShiinaLog-equivalent: bounded ring (200 entries / 512 KiB) mirrored
 * synchronously to `filesDir/diag/diag.log.json` (oldest-first JSON array of
 * `{atMs,event,detail}`, detail capped at 4000 chars, tmp+rename write so a
 * crash mid-write cannot truncate it). IMP-032: when the serialized ring
 * would exceed [MAX_BYTES], the previous file is rotated to
 * `diag.log.json.1` (one generation kept) and oldest entries are dropped
 * until the live file fits. Empty until the host records.
 * [bind] once with an application context; pre-bind entries merge after
 * stored ones on first load. IMP-005: [bind] never reads the file on the
 * caller's thread — the merge runs on the writer thread, and a read
 * ([recent]/[size]/[exportText]) that arrives first completes it inline.
 */
object DiagLog {
    const val DIR_NAME = "diag"
    const val FILE_NAME = "diag.log.json"
    const val MAX_ENTRIES = 200
    const val MAX_DETAIL_CHARS = 4_000
    /** IMP-032: serialized-size cap for the live file; one rotated
     *  generation (`diag.log.json.1`) is kept beside it. */
    const val MAX_BYTES = 512 * 1024
    const val ROTATED_SUFFIX = ".1"

    private val lock = Any()
    private val ring = ArrayDeque<DiagEntry>()

    @Volatile
    private var boundContext: Context? = null
    private var loaded = false

    /**
     * IMP-005: true once the stored ring has been merged in ([loadStored]
     * on the writer thread, or an implicit load on a now-blocking read).
     * Exposed so hosts can tell a pre-bind empty ring from a loaded one.
     */
    val isLoaded: Boolean
        get() = synchronized(lock) { loaded }

    private val writer = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "shiina-diag-log").apply { isDaemon = true }
    }
    private val flushPending = AtomicBoolean(false)
    private const val FLUSH_DELAY_MS = 1_500L

    fun file(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }, FILE_NAME)

    fun rotatedFile(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }, FILE_NAME + ROTATED_SUFFIX)

    fun bind(context: Context) {
        boundContext = context.applicationContext
        // IMP-005: never read the stored file on the caller's thread
        // (onCreate used to do exactly that). The merge runs on the
        // writer thread; until it lands, reads return the in-memory
        // ring only (see [ensureLoadedLocked]) and [isLoaded] stays false.
        writer.execute { loadStored() }
    }

    /** Merge the stored ring into memory; runs on [writer], never on Main. */
    private fun loadStored() {
        synchronized(lock) { ensureLoadedLocked() }
        scheduleFlush()
    }

    fun record(event: String, detail: String = "") =
        recordAt(System.currentTimeMillis(), event, detail)

    /**
     * M32: the one logger for warnings and errors. Every warning/error in the
     * app routes here so it lands in the diagnostic bundle (the DiagLog ring)
     * instead of only in logcat. [tag] is the caller's short tag, [message]
     * the plain detail, [error] an optional throwable whose type and message
     * are appended. Safe before [bind]: entries land in the in-memory ring
     * and merge with stored ones on load.
     */
    fun warn(tag: String, message: String, error: Throwable? = null) =
        record("warn:$tag", detailOf(message, error))

    /** M32: see [warn]; for errors. */
    fun error(tag: String, message: String, error: Throwable? = null) =
        record("error:$tag", detailOf(message, error))

    private fun detailOf(message: String, error: Throwable?): String =
        if (error == null) message else "$message (${error::class.simpleName}: ${error.message ?: "no message"})"

    fun recordAt(atMs: Long, event: String, detail: String) {
        val ev = event.trim()
        if (ev.isEmpty()) return
        // IMP-005: record never blocks on the stored-file load — append to
        // the in-memory ring only; the async merge (already queued by
        // [bind]) prepends stored entries ahead of these on completion.
        synchronized(lock) {
            ring.addLast(DiagEntry(atMs, ev, detail.take(MAX_DETAIL_CHARS)))
            trimLocked()
            while (ring.size > MAX_ENTRIES) ring.removeFirst()
        }
        scheduleFlush()
    }

    /** Newest [n] entries, newest first; empty when [n] <= 0.
     *  IMP-005: a read is allowed to block on the stored-file load (the
     *  Diagnostics sheet's open/click paths) — [recordAt]/[bind] never do. */
    fun recent(n: Int): List<DiagEntry> {
        if (n <= 0) return emptyList()
        return synchronized(lock) {
            ensureLoadedLocked()
            ring.toList().takeLast(n).reversed()
        }
    }

    fun size(): Int = synchronized(lock) {
        ensureLoadedLocked()
        ring.size
    }

    fun clear() {
        synchronized(lock) {
            // IMP-005: mark the (async) stored-load consumed so a clear
            // issued before it lands cannot resurrect stored entries when
            // the merge runs. The queued merge then no-ops. Note the stored
            // file is not deleted here — the next [flushNow] overwrites it
            // with the (empty) ring, so the pre-load wipe is sticky.
            loaded = true
            ring.clear()
        }
        flushNow()
    }

    /** Whole ring (oldest first) — what "Copy diagnostics" sends. */
    fun exportText(): String = synchronized(lock) {
        ensureLoadedLocked()
        val arr = JSONArray()
        for (e in ring) arr.put(e.toJson())
        runCatching { arr.toString(2) }.getOrElse { arr.toString() }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        val ctx = boundContext ?: return
        loaded = true
        val stored = runCatching {
            val f = file(ctx)
            if (!f.isFile) return@runCatching emptyList()
            val arr = JSONArray(f.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val entry = runCatching { entryFromJson(arr.getJSONObject(i)) }.getOrNull()
                    if (entry != null && entry.event.isNotBlank()) add(entry)
                }
            }
        }.getOrDefault(emptyList())
        if (stored.isEmpty()) return
        val merged = (stored + ring).takeLast(MAX_ENTRIES)
        ring.clear()
        ring.addAll(merged)
        trimLocked()
    }

    /** IMP-032: drop oldest entries (by serialized size) until the ring
     *  fits under [MAX_BYTES]. Estimates UTF-8 bytes per field so trimming
     *  stays allocation-light; the exact check happens again at flush. */
    private fun trimLocked() {
        var bytes = 0L
        for (e in ring) bytes += estimateBytes(e)
        while (ring.isNotEmpty() && (ring.size > MAX_ENTRIES || bytes > MAX_BYTES)) {
            val head = ring.removeFirst()
            bytes -= estimateBytes(head)
        }
    }

    private fun estimateBytes(e: DiagEntry): Long =
        24L + e.event.length + e.detail.length

    /** Serialized form of [entries] (oldest first), trimmed to [MAX_BYTES]
     *  by dropping oldest entries; returns the JSON text. */
    private fun encodeCapped(entries: List<DiagEntry>): String {
        val kept = entries.toMutableList()
        fun render(): String {
            val arr = JSONArray()
            for (e in kept) arr.put(e.toJson())
            return arr.toString()
        }
        var text = render()
        while (kept.isNotEmpty() && text.toByteArray(Charsets.UTF_8).size > MAX_BYTES) {
            kept.removeAt(0)
            text = render()
        }
        return text
    }

    private fun scheduleFlush() {
        if (!flushPending.compareAndSet(false, true)) return
        runCatching {
            writer.schedule({
                flushPending.set(false)
                flushNow()
            }, FLUSH_DELAY_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun flushNow() {
        val ctx = boundContext ?: return
        val snapshot = synchronized(lock) { ring.toList() }
        runCatching {
            val text = encodeCapped(snapshot)
            val f = file(ctx)
            // IMP-032 rotation: previous live file becomes the one kept
            // generation before the new capped text replaces it.
            if (f.isFile) runCatching { f.copyTo(rotatedFile(ctx), overwrite = true) }
            val tmp = File(f.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) {
                f.writeText(text)
                tmp.delete()
            }
        }
    }

    private fun DiagEntry.toJson(): JSONObject =
        JSONObject().put("atMs", atMs).put("event", event).put("detail", detail)

    private fun entryFromJson(o: JSONObject): DiagEntry =
        DiagEntry(o.optLong("atMs", 0L), o.optString("event"), o.optString("detail"))
}
