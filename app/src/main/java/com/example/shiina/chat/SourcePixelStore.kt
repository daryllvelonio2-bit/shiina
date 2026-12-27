package com.example.shiina.chat

import android.content.Context
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.Executors

/**
 * P62 app-side pixel store: screenshot PNGs keyed by (run, core media id).
 *
 * Core `AnswerSource` / `RunEvent.Media` carry ids only — the pixels travel
 * on the separate `RunSink.media(runId, mediaId, png)` channel (AgentLoop
 * calls `sink.media(runId, shotId, picture)` just before emitting the
 * Media event), so this store is a [RunSink] the producer can delegate
 * to: its `media()` puts the frame under `(runId, mediaId)` and
 * `SourceScreen` resolves zoom/thumbnails by `AnswerSource.mediaIds`
 * (with the caller's run id) instead of guessing from a live capture.
 *
 * Memory-first, disk-backed once [bindDisk] has wired the app-private
 * `source-pixels/` dir under filesDir: every accepted [put] also persists
 * the PNG there — as `<mediaId>.png` for the legacy unscoped (null-run)
 * key, and as `<runId>_<mediaId>.png` (run id sanitized to
 * `[A-Za-z0-9_-]`, anything else `_`) for a run-scoped key — bounded,
 * LRU-by-mtime eviction on put, so a run restored in a later process
 * still resolves its frames. [get] consults memory first, then disk; a
 * disk hit is returned as read (no promotion into memory, no version
 * tick — `SourceScreen`'s `remember` already bounds re-reads per
 * recompose batch). A frame in neither layer resolves to null and the
 * source row keeps its transcript-excerpt fallback. Until [bindDisk]
 * is called (e.g. JVM unit tests) behavior is exactly the old
 * memory-only store.
 *
 * Core media ids come from a per-run counter (`ActionRecorder.nextShot()`
 * starts at 1 for every run), so the run id is part of the key in both
 * layers: the same media id in two runs never overwrites the other
 * run's frame. The Int-only overloads ([put]/[get]/[has]/[firstFor]
 * without a run id) are the legacy unscoped key (null run), kept for
 * callers that resolve without a run (e.g. `SourceScreen`'s defaults)
 * and for frames persisted before run-scoping; a run-scoped lookup
 * never falls back to another run's frame.
 *
 * [size]/[mediaIds] report the in-memory view only; [get]/[has]/
 * [firstFor] are disk-aware. [clear] wipes both layers (when bound).
 * [version] ticks on every accepted put/clear and when [bindDisk]
 * changes the disk dir, so composed callers can re-read.
 */
object SourcePixelStore : RunSink {
    private const val MAX_ENTRIES = 48
    // 32 MB in memory; evicted frames stay resolvable from the disk layer.
    private const val MAX_BYTES = 32 * 1024 * 1024

    /** App-private dir (under filesDir) holding persisted frames. */
    private const val DISK_DIR_NAME = "source-pixels"

    /** Disk budget: at most ~50 MB of persisted frames... */
    private const val DISK_MAX_BYTES = 50L * 1024 * 1024

    /** ...and at most 500 files, oldest (by mtime) evicted first on put. */
    private const val DISK_MAX_FILES = 500

    /** One stored frame's key: the run it belongs to (null = legacy unscoped) and its per-run media id. */
    private data class FrameKey(val runId: String?, val mediaId: Int)

    private val lock = Any()
    private val diskLock = Any()
    private val diskWriter = Executors.newSingleThreadExecutor { r ->
        Thread(r, "shiina-pixel-disk").apply { isDaemon = true }
    }
    /** In-memory disk index (name -> size) so puts avoid rescanning/sorting the whole directory. */
    private val diskIndex = LinkedHashMap<String, Long>()
    private var diskTotalBytes = 0L
    private var diskIndexedDir: String? = null
    private val pixels = LinkedHashMap<FrameKey, ByteArray>()
    private var totalBytes = 0

    /** Persisted-frame dir once [bindDisk] wires it; null = memory-only. */
    @Volatile
    private var diskDir: File? = null

    /** Disk-write generation (IMP-136): queued persists stamped with an old
     *  generation (queued before a [clear]) must not resurrect cleared
     *  frames when they run after the wipe. Bumped in [clear] before the
     *  wipe is queued on [diskWriter]; every [persistToDisk] rechecks it
     *  under [diskLock] before touching the dir, so a persist queued
     *  before — or in flight when — [clear] runs drops silently instead
     *  of resurrecting the frame after the wipe. */
    @Volatile private var diskGeneration = 0L

    private val _version = MutableStateFlow(0L)

    /** Ticks whenever a frame is stored, the store is cleared, or the disk dir changes. */
    val version: StateFlow<Long> = _version.asStateFlow()

    /**
     * Wire the disk layer: persist future [put]s under [dir] (created if
     * needed) and enforce the disk budget there.
     *
     * IMP-005: cheap on the caller thread by design — only the dir field
     * write + [version] tick happen synchronously, so a [put] that lands
     * before the deferred startup runs still persists (closing the window
     * where the old fully-deferred bind dropped frames' disk copies).
     * The `mkdirs` + budget eviction scan run on [diskWriter]; [get]/[has]
     * read the dir directly regardless, so frames are resolvable even
     * before the eviction scan completes. Idempotent for the same dir;
     * switching dirs ticks [version] so already-composed rows re-resolve
     * against the new backing. Never throws — a dir that cannot be created
     * simply stays unwritable and puts keep working memory-only. Intended
     * one-line wiring: `SourcePixelStore.bindDisk(appContext)` once at
     * process start (e.g. `ShiinaApplication.onCreate`).
     */
    fun bindDisk(dir: File) {
        val changed = diskDir?.absolutePath != dir.absolutePath
        diskDir = dir
        if (changed) _version.update { it + 1 }
        runCatching {
            diskWriter.execute {
                runCatching { dir.mkdirs() }
                synchronized(diskLock) { evictDiskLocked(dir) }
            }
        }
    }

    /** [bindDisk] against the app-private `source-pixels/` dir under filesDir. */
    fun bindDisk(context: Context) =
        bindDisk(File(context.applicationContext.filesDir, DISK_DIR_NAME))

    /** [RunEvent]s carry media ids only; pixels arrive exclusively via [media]. */
    override fun event(e: RunEvent) = Unit

    override fun media(runId: String?, mediaId: Int, png: ByteArray) = put(runId, mediaId, png)

    fun put(runId: String?, mediaId: Int, png: ByteArray) {
        if (png.isEmpty()) return
        // A single frame larger than the whole budget can never be held and
        // must not evict everything else (or itself) trying to fit: reject it.
        if (png.size > MAX_BYTES) return
        val stored = png.copyOf()
        val key = FrameKey(runId, mediaId)
        synchronized(lock) {
            // Re-insert so a refreshed frame counts as most-recent.
            pixels.remove(key)?.let { totalBytes -= it.size }
            pixels[key] = stored
            totalBytes += stored.size
            while (pixels.isNotEmpty() && (pixels.size > MAX_ENTRIES || totalBytes > MAX_BYTES)) {
                val eldest = pixels.entries.first()
                pixels.remove(eldest.key)
                totalBytes -= eldest.value.size
            }
        }
        // Persist asynchronously so disk IO never stalls the agent loop thread.
        val dir = diskDir
        if (dir != null) {
            val generation = diskGeneration
            runCatching {
                diskWriter.execute { persistToDisk(dir, runId, mediaId, stored, generation) }
            }
        }
        _version.update { it + 1 }
    }

    /** Legacy unscoped put (null run); see the class KDoc. */
    fun put(mediaId: Int, png: ByteArray) = put(null, mediaId, png)

    /**
     * Frame for ([runId], [mediaId]): memory first, then the persisted
     * file when bound. Disk bytes are freshly read, so mutating the
     * result cannot corrupt the store. Null when neither layer holds
     * the frame.
     */
    fun get(runId: String?, mediaId: Int): ByteArray? {
        synchronized(lock) { pixels[FrameKey(runId, mediaId)] }?.let { return it.copyOf() }
        return readFromDisk(runId, mediaId)
    }

    /** Legacy unscoped get (null run); see the class KDoc. */
    fun get(mediaId: Int): ByteArray? = get(null, mediaId)

    /** True when [get] would resolve: held in memory or persisted on disk. */
    fun has(runId: String?, mediaId: Int): Boolean =
        synchronized(lock) { pixels.containsKey(FrameKey(runId, mediaId)) } || diskFile(runId, mediaId)?.isFile == true

    /** Legacy unscoped has (null run); see the class KDoc. */
    fun has(mediaId: Int): Boolean = has(null, mediaId)

    /** First resolvable frame for [mediaIds] under [runId], in list order; null when none resolves. */
    fun firstFor(runId: String?, mediaIds: List<Int>): ByteArray? =
        mediaIds.firstNotNullOfOrNull { get(runId, it) }

    /** Legacy unscoped firstFor (null run); see the class KDoc. */
    fun firstFor(mediaIds: List<Int>): ByteArray? = firstFor(null, mediaIds)

    /**
     * Media ids currently held in memory (disk-only frames are not listed).
     * The same id can repeat when held for several runs.
     */
    fun mediaIds(): List<Int> = synchronized(lock) { pixels.keys.map { it.mediaId } }

    /** Frames currently held in memory (disk-only frames are not counted). */
    fun size(): Int = synchronized(lock) { pixels.size }

    /** Wipes memory and, when bound, every persisted frame on disk. The
     *  disk wipe is serialized on [diskWriter] (IMP-136) behind every
     *  persist queued before it, and the generation bumped here makes
     *  those queued/in-flight persists drop silently (in-lock recheck in
     *  [persistToDisk]) instead of resurrecting cleared frames. */
    fun clear() {
        synchronized(lock) {
            pixels.clear()
            totalBytes = 0
        }
        // Bump BEFORE queueing the wipe: persists already queued (or in
        // flight) on diskWriter carry the old generation and drop at
        // their in-lock recheck; persists put after this clear carry the
        // new generation and land after the wipe in queue order.
        diskGeneration++
        clearDisk()
        _version.update { it + 1 }
    }

    /**
     * Persisted file name for a frame: `<mediaId>.<ext>` for the legacy
     * unscoped key, `<runId>_<mediaId>.<ext>` for a run-scoped key. The
     * run id is sanitized so it can never escape the disk dir.
     */

  private fun diskFileName(runId: String?, mediaId: Int, ext: String = "png"): String {
        val suffix = if (ext == "jpg") ".jpg" else ".png"
        if (runId == null) return "$mediaId$suffix"
        val safe = runId.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }.joinToString("")
        return "${safe}_$mediaId$suffix"
    }

    private fun diskFile(runId: String?, mediaId: Int): File? =
        diskDir?.let { dir ->
            val jpg = File(dir, diskFileName(runId, mediaId, "jpg"))
            if (jpg.isFile) jpg else File(dir, diskFileName(runId, mediaId, "png"))
        }

    private fun readFromDisk(runId: String?, mediaId: Int): ByteArray? {
        val file = diskFile(runId, mediaId) ?: return null
        return runCatching {
            if (!file.isFile) null
            else {
                val len = file.length()
                if (len <= 0L || len > MAX_BYTES) null
                else {
                    // LRU touch (IMP-136): a viewed frame counts as recently
                    // used — move it to the newest end of [diskIndex] (the
                    // in-memory eviction order) AND bump mtime (the on-disk
                    // order a fresh [evictDiskLocked] scan seeds from), so
                    // restored-run frames survive eviction longer than
                    // merely-recent ones. Best effort; a frame read before
                    // the index is seeded (pre-bind scan) is touched by
                    // mtime only and re-seeded in mtime order on bind.
                    runCatching { file.setLastModified(System.currentTimeMillis()) }
                    synchronized(diskLock) {
                        diskIndex.remove(file.name)?.let { size ->
                            diskIndex[file.name] = size
                        }
                    }
                    file.readBytes()
                }
            }
        }.getOrNull()
    }

    /** Runs on [diskWriter]; soft-fails (memory copy already landed). A
     *  stale [generation] (queued before a [clear]) drops silently —
     *  checked at entry AND again under [diskLock] (IMP-136), so a persist
     *  that was mid-write when [clear] bumped the generation still drops
     *  instead of resurrecting the cleared frame after the wipe.
     *  IMP-019: opaque PNG frames are re-encoded as JPEG (quality 82) on
     *  disk — screen captures have no alpha, so this is a large saving
     *  with no visual loss at display sizes; frames that carry alpha (or
     *  fail to decode/re-encode) keep their PNG bytes. */
    private fun persistToDisk(dir: File, runId: String?, mediaId: Int, png: ByteArray, generation: Long) {
        if (generation != diskGeneration) return
        runCatching {
            synchronized(diskLock) {
                // In-lock recheck (IMP-136): a clear queued ahead of this
                // persist on diskWriter already ran (or is running) — drop
                // rather than resurrect a cleared frame.
                if (generation != diskGeneration) return@synchronized
                if (diskIndexedDir != dir.absolutePath) evictDiskLocked(dir)
                dir.mkdirs()
                val bytes = recompressOpaque(png)
                val ext = if (bytes === png) "png" else "jpg"
                val name = diskFileName(runId, mediaId, ext)
                val tmp = File(dir, "$name.tmp")
                val target = File(dir, name)
                tmp.writeBytes(bytes)
                // Same-dir rename: a reader never sees a half-written frame.
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                // Drop the other-encoding twin so has/get resolve one file.
                val twin = File(dir, diskFileName(runId, mediaId, if (ext == "jpg") "png" else "jpg"))
                if (twin.exists()) runCatching { twin.delete() }
                diskIndex.remove(name)?.let { diskTotalBytes -= it }
                diskIndex[name] = bytes.size.toLong()
                diskTotalBytes += bytes.size.toLong()
                while (diskIndex.isNotEmpty() && (diskIndex.size > DISK_MAX_FILES || diskTotalBytes > DISK_MAX_BYTES)) {
                    val eldest = diskIndex.entries.first()
                    diskIndex.remove(eldest.key)
                    diskTotalBytes -= eldest.value
                    runCatching { File(dir, eldest.key).delete() }
                }
            }
        }
    }

    /** [png] unchanged when it cannot be decoded, carries alpha, or JPEG
     *  would not actually shrink it; otherwise the JPEG bytes. */
    private fun recompressOpaque(png: ByteArray): ByteArray {
        val bmp = runCatching { android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size) }.getOrNull()
            ?: return png
        return try {
            if (bmp.hasAlpha()) {
                png
            } else {
                val out = java.io.ByteArrayOutputStream()
                val ok = bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, out)
                val bytes = out.toByteArray()
                if (ok && bytes.isNotEmpty() && bytes.size < png.size) bytes else png
            }
        } finally {
            bmp.recycle()
        }
    }

    /** Caller must hold [diskLock]. Scans once on bind/dir change to seed [diskIndex]. */
    private fun evictDiskLocked(dir: File) {
        val files = dir.listFiles()
            ?.filter { it.isFile && (it.name.endsWith(".png") || it.name.endsWith(".jpg")) }
            ?.sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
            ?: return
        diskIndex.clear()
        diskTotalBytes = 0L
        diskIndexedDir = dir.absolutePath
        for (f in files) {
            val len = f.length()
            diskIndex[f.name] = len
            diskTotalBytes += len
        }
        while (diskIndex.isNotEmpty() && (diskIndex.size > DISK_MAX_FILES || diskTotalBytes > DISK_MAX_BYTES)) {
            val eldest = diskIndex.entries.first()
            if (runCatching { File(dir, eldest.key).delete() }.getOrDefault(false)) {
                diskIndex.remove(eldest.key)
                diskTotalBytes -= eldest.value
            } else {
                break
            }
        }
    }

    /**
     * Serialize the wipe on [diskWriter] (IMP-136) instead of deleting on
     * the caller thread: persists queued before [clear] have already run
     * (and drop at their in-lock generation recheck), and persists queued
     * after land after the wipe — queue order is the only order, so no
     * pre-clear frame can resurrect. [clear] already bumped
     * [diskGeneration]; the wipe itself needs no further guard. Falls
     * back to an inline wipe only if the executor rejects the task.
     */
    private fun clearDisk() {
        val dir = diskDir ?: return
        val wipe = Runnable { wipeDiskLocked(dir) }
        runCatching { diskWriter.execute(wipe) }
            .onFailure { wipeDiskLocked(dir) }
    }

    /** Caller must hold [diskLock] (or be the [diskWriter] thread fallback). */
    private fun wipeDiskLocked(dir: File) {
        synchronized(diskLock) {
            dir.listFiles()
                ?.filter { it.isFile && (it.name.endsWith(".png") || it.name.endsWith(".jpg") || it.name.endsWith(".png.tmp") || it.name.endsWith(".jpg.tmp")) }
                ?.forEach { runCatching { it.delete() } }
            diskIndex.clear()
            diskTotalBytes = 0L
        }
    }
}
