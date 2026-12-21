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
 * P234 — ShiinaLog-equivalent: bounded ring (200) mirrored synchronously to
 * `filesDir/diag/diag.log.json` (oldest-first JSON array of
 * `{atMs,event,detail}`, detail capped at 4000 chars, tmp+rename write so a
 * crash mid-write cannot truncate it). Empty until the host records.
 * [bind] once with an application context; pre-bind entries merge after
 * stored ones on first load.
 */
object DiagLog {
    const val DIR_NAME = "diag"
    const val FILE_NAME = "diag.log.json"
    const val MAX_ENTRIES = 200
    const val MAX_DETAIL_CHARS = 4_000

    private val lock = Any()
    private val ring = ArrayDeque<DiagEntry>()

    @Volatile
    private var boundContext: Context? = null
    private var loaded = false

    private val writer = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "shiina-diag-log").apply { isDaemon = true }
    }
    private val flushPending = AtomicBoolean(false)
    private const val FLUSH_DELAY_MS = 1_500L

    fun file(context: Context): File =
        File(File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }, FILE_NAME)

    fun bind(context: Context) {
        boundContext = context.applicationContext
        synchronized(lock) { ensureLoadedLocked() }
    }

    fun record(event: String, detail: String = "") =
        recordAt(System.currentTimeMillis(), event, detail)

    fun recordAt(atMs: Long, event: String, detail: String) {
        val ev = event.trim()
        if (ev.isEmpty()) return
        synchronized(lock) {
            ensureLoadedLocked()
            ring.addLast(DiagEntry(atMs, ev, detail.take(MAX_DETAIL_CHARS)))
            while (ring.size > MAX_ENTRIES) ring.removeFirst()
        }
        scheduleFlush()
    }

    /** Newest [n] entries, newest first; empty when [n] <= 0. */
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
            ensureLoadedLocked()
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
            val arr = JSONArray()
            for (e in snapshot) arr.put(e.toJson())
            val text = arr.toString()
            val f = file(ctx)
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
