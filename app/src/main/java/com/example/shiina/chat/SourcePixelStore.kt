package com.example.shiina.chat

import android.content.Context
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

/**
 * P62 app-side pixel store: screenshot PNGs keyed by the core media id.
 *
 * Core `AnswerSource` / `RunEvent.Media` carry ids only — the pixels travel
 * on the separate `RunSink.media(mediaId, png)` channel (AgentLoop calls
 * `sink.media(shotId, picture)` just before emitting the Media event), so
 * this store is a [RunSink] the producer can delegate to: its `media()`
 * puts the frame under its id and `SourceScreen` resolves zoom/thumbnails
 * by `AnswerSource.mediaIds` instead of guessing from a live capture.
 *
 * Memory-first, disk-backed once [bindDisk] has wired the app-private
 * `source-pixels/` dir under filesDir: every accepted [put] also persists
 * the PNG as `<mediaId>.png` there (bounded, LRU-by-mtime eviction on
 * put), so a run restored in a later process still resolves its frames.
 * [get] consults memory first, then disk; a disk hit is returned as read
 * (no promotion into memory, no version tick — `SourceScreen`'s
 * `remember` already bounds re-reads per recompose batch). A frame in
 * neither layer resolves to null and the source row keeps its
 * transcript-excerpt fallback. Until [bindDisk] is called (e.g. JVM unit
 * tests) behavior is exactly the old memory-only store.
 *
 * KNOWN LIMIT (pre-existing, amplified by disk): core media ids come from
 * a per-run counter (`ActionRecorder.nextShot()` starts at 1 for every
 * run), so the same id in a later run overwrites the earlier frame in
 * both layers — last writer wins. A restored older run can therefore
 * show a newer run's same-numbered frame. Run-scoping the key needs a
 * run id on the `RunSink.media` channel, which is outside this store.
 *
 * [size]/[mediaIds] report the in-memory view only; [get]/[has]/
 * [firstFor] are disk-aware. [clear] wipes both layers (when bound).
 * [version] ticks on every accepted put/clear and when [bindDisk]
 * changes the disk dir, so composed callers can re-read.
 */
object SourcePixelStore : RunSink {
    private const val MAX_ENTRIES = 48
    private const val MAX_BYTES = 64 * 1024 * 1024

    /** App-private dir (under filesDir) holding `<mediaId>.png` frames. */
    private const val DISK_DIR_NAME = "source-pixels"

    /** Disk budget: at most ~50 MB of persisted frames... */
    private const val DISK_MAX_BYTES = 50L * 1024 * 1024

    /** ...and at most 500 files, oldest (by mtime) evicted first on put. */
    private const val DISK_MAX_FILES = 500

    private val lock = Any()
    private val diskLock = Any()
    private val pixels = LinkedHashMap<Int, ByteArray>()
    private var totalBytes = 0

    /** Persisted-frame dir once [bindDisk] wires it; null = memory-only. */
    @Volatile
    private var diskDir: File? = null

    private val _version = MutableStateFlow(0L)

    /** Ticks whenever a frame is stored, the store is cleared, or the disk dir changes. */
    val version: StateFlow<Long> = _version.asStateFlow()

    /**
     * Wire the disk layer: persist future [put]s under [dir] (created if
     * needed) and enforce the disk budget there immediately. Idempotent
     * for the same dir; switching dirs ticks [version] so already-composed
     * rows re-resolve against the new backing. Never throws — a dir that
     * cannot be created simply stays unwritable and puts keep working
     * memory-only. Intended one-line wiring: `SourcePixelStore.bindDisk(appContext)`
     * once at process start (e.g. `ShiinaApplication.onCreate`).
     */
    fun bindDisk(dir: File) {
        val changed = diskDir?.absolutePath != dir.absolutePath
        diskDir = dir
        runCatching { dir.mkdirs() }
        synchronized(diskLock) { evictDiskLocked(dir) }
        if (changed) _version.update { it + 1 }
    }

    /** [bindDisk] against the app-private `source-pixels/` dir under filesDir. */
    fun bindDisk(context: Context) =
        bindDisk(File(context.applicationContext.filesDir, DISK_DIR_NAME))

    /** [RunEvent]s carry media ids only; pixels arrive exclusively via [media]. */
    override fun event(e: RunEvent) = Unit

    override fun media(mediaId: Int, png: ByteArray) = put(mediaId, png)

    fun put(mediaId: Int, png: ByteArray) {
        if (png.isEmpty()) return
        // A single frame larger than the whole budget can never be held and
        // must not evict everything else (or itself) trying to fit: reject it.
        if (png.size > MAX_BYTES) return
        val stored = png.copyOf()
        synchronized(lock) {
            // Re-insert so a refreshed frame counts as most-recent.
            pixels.remove(mediaId)?.let { totalBytes -= it.size }
            pixels[mediaId] = stored
            totalBytes += stored.size
            while (pixels.isNotEmpty() && (pixels.size > MAX_ENTRIES || totalBytes > MAX_BYTES)) {
                val eldest = pixels.entries.first()
                pixels.remove(eldest.key)
                totalBytes -= eldest.value.size
            }
        }
        // Persist after the memory insert; a disk failure must never reach
        // the producer (RunSink.media runs on the agent-loop thread).
        persistToDisk(mediaId, stored)
        _version.update { it + 1 }
    }

    /**
     * Frame for [mediaId]: memory first, then the persisted file when
     * bound. Disk bytes are freshly read, so mutating the result cannot
     * corrupt the store. Null when neither layer holds the frame.
     */
    fun get(mediaId: Int): ByteArray? {
        synchronized(lock) { pixels[mediaId] }?.let { return it.copyOf() }
        return readFromDisk(mediaId)
    }

    /** True when [get] would resolve: held in memory or persisted on disk. */
    fun has(mediaId: Int): Boolean =
        synchronized(lock) { pixels.containsKey(mediaId) } || diskFile(mediaId)?.isFile == true

    /** First resolvable frame for [mediaIds], in list order; null when none resolves. */
    fun firstFor(mediaIds: List<Int>): ByteArray? = mediaIds.firstNotNullOfOrNull { get(it) }

    /** Media ids currently held in memory (disk-only frames are not listed). */
    fun mediaIds(): List<Int> = synchronized(lock) { pixels.keys.toList() }

    /** Frames currently held in memory (disk-only frames are not counted). */
    fun size(): Int = synchronized(lock) { pixels.size }

    /** Wipes memory and, when bound, every persisted frame on disk. */
    fun clear() {
        synchronized(lock) {
            pixels.clear()
            totalBytes = 0
        }
        clearDisk()
        _version.update { it + 1 }
    }

    private fun diskFile(mediaId: Int): File? = diskDir?.let { File(it, "$mediaId.png") }

    private fun readFromDisk(mediaId: Int): ByteArray? {
        val file = diskFile(mediaId) ?: return null
        return runCatching {
            if (!file.isFile) null
            else {
                val len = file.length()
                if (len <= 0L || len > MAX_BYTES) null
                else {
                    // LRU touch: a viewed frame counts as recently used, so
                    // restored-run frames survive eviction longer than
                    // merely-recent ones. Best effort.
                    runCatching { file.setLastModified(System.currentTimeMillis()) }
                    file.readBytes()
                }
            }
        }.getOrNull()
    }

    /** Caller-thread only; soft-fails (memory copy already landed). */
    private fun persistToDisk(mediaId: Int, png: ByteArray) {
        val dir = diskDir ?: return
        runCatching {
            synchronized(diskLock) {
                dir.mkdirs()
                val tmp = File(dir, "$mediaId.png.tmp")
                val target = File(dir, "$mediaId.png")
                tmp.writeBytes(png)
                // Same-dir rename: a reader never sees a half-written frame.
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                evictDiskLocked(dir)
            }
        }
    }

    /** Caller must hold [diskLock]. Oldest mtime first; name breaks ties deterministically. */
    private fun evictDiskLocked(dir: File) {
        val files = dir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".png") }
            ?.sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
            ?: return
        var count = files.size
        var bytes = files.sumOf { it.length() }
        var i = 0
        while (i < files.size && (count > DISK_MAX_FILES || bytes > DISK_MAX_BYTES)) {
            val victim = files[i++]
            val len = victim.length()
            if (runCatching { victim.delete() }.getOrDefault(false)) {
                count--
                bytes -= len
            }
        }
    }

    private fun clearDisk() {
        val dir = diskDir ?: return
        synchronized(diskLock) {
            dir.listFiles()
                ?.filter { it.isFile && (it.name.endsWith(".png") || it.name.endsWith(".png.tmp")) }
                ?.forEach { runCatching { it.delete() } }
        }
    }
}
