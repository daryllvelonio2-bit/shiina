package com.example.shiina.learn

import android.content.Context
import com.example.shiina.core.learn.replay.MAX_ROUTE_BYTES
import com.example.shiina.core.learn.replay.MAX_ROUTE_STEPS
import com.example.shiina.core.learn.replay.Route
import com.example.shiina.core.learn.replay.RouteCodec
import com.example.shiina.core.learn.replay.RouteStore
import com.example.shiina.core.learn.replay.replacing
import com.example.shiina.core.learn.replay.sameTemplate
import com.example.shiina.core.learn.replay.withCurrentToolNames
import com.example.shiina.core.assembly.knownTools
import com.example.shiina.core.assembly.legacyNames
import com.example.shiina.core.tool.ToolIndex
import com.example.shiina.core.tool.LegacyNames
import com.example.shiina.core.workspace.AtomicFiles
import java.io.File

/**
 * Routes are stored as `<dir>/<first package name>/<id>.json`; when there are more than [max], delete the least recently used.
 * Unreadable files are deleted directly (no compatibility during development when the format changes). The product path uses [shared]: one instance and one lock per process.
 *
 * Shiina's `knowledge/FileRouteStore.kt` (package swap only,
 * plus [shared] as a plain process-wide instance instead of Shiina's
 * Application Owner seam). Consumed via core [RouteStore] by
 * `chat/ChatLoopRunner`: replay matching (`routes=`) + terminal route
 * recording (P17/P38/P149).
 */
class FileRouteStore(
    private val dir: File, private val max: Int = 200,
    /** When reading routes recorded before a rename, replace old tool names with current ones. */
    private val legacy: LegacyNames = legacyNames(), private val tools: ToolIndex = knownTools(),
) : RouteStore {
    init { require(max > 0) { "max must be positive" } }

    private val lock = Any()

    // IMP-034: load() used to walk the whole routes/ tree and re-decode every
    // JSON file on every all()/count()/put()/update()/remove() call (replay
    // matching calls all() per run; recording calls load() again per write).
    // Keep an in-memory index of (file, route) pairs, built lazily on first
    // use and maintained by every mutator. Disk is still the source of truth
    // at construction (corrupt files are deleted on first build, exactly as
    // before); seconds-resolution mtime is NOT trusted for freshness — the
    // index is only mutated through this instance's own lock, and `shared`
    // is the one process-wide instance, so nothing writes routes/ behind it.
    @Volatile private var index: List<Pair<File, Route>>? = null

    private fun indexLocked(): List<Pair<File, Route>> = index ?: scan().also { index = it }

    /** Full disk scan (also the corruption sweep: unreadable files are deleted). */
    private fun scan(): List<Pair<File, Route>> =
        (dir.listFiles()?.filter { it.isDirectory } ?: emptyList()).flatMap { d ->
            (d.listFiles()?.filter { it.isFile && it.name.endsWith(".json") } ?: emptyList()).mapNotNull { f ->
                try {
                    f to RouteCodec.decode(f.readText()).withCurrentToolNames(legacy, tools)
                } catch (e: Exception) {
                    f.delete()
                    null
                }
            }
        }

    override fun all(): List<Route> = synchronized(lock) { indexLocked().map { it.second } }

    override fun put(r: Route) = synchronized(lock) { putLocked(r, indexLocked()) }

    override fun putReplacing(r: Route) = synchronized(lock) {
        val existing = indexLocked()
        val old = existing.filter { sameTemplate(it.second, r) }
        putLocked(replacing(r, old.map { it.second }), existing)
        // Deleting replaced-away files must also drop them from the index;
        // putLocked already stored the fresh list (including the new route
        // when its id differs from the replaced ones), so just subtract.
        val gone = old.filter { it.second.id != r.id }
        gone.forEach { it.first.delete() }
        index = indexLocked() - gone.toSet()
        pruneEmptyDirs()
    }

    override fun update(id: String, change: (Route) -> Route?) = synchronized(lock) {
        val existing = indexLocked()
        existing.firstOrNull { it.second.id == id }?.second?.let(change)?.let { putLocked(it, existing) }
        Unit
    }

    override fun remove(id: String) = synchronized(lock) {
        val gone = indexLocked().filter { it.second.id == id }
        gone.forEach { it.first.delete() }
        if (gone.isNotEmpty()) index = indexLocked() - gone.toSet()
        pruneEmptyDirs()
    }

    override fun clear() = synchronized(lock) { dir.deleteRecursively(); index = emptyList(); Unit }

    override fun count(): Int = synchronized(lock) { indexLocked().size }

    private fun putLocked(r: Route, existing: List<Pair<File, Route>>) {
        val bytes = RouteCodec.encode(r).toByteArray()
        require(r.steps.size <= MAX_ROUTE_STEPS && bytes.size <= MAX_ROUTE_BYTES) { "route ${r.id} too large" }
        val f = fileOf(r)
        f.parentFile?.mkdirs()
        // Atomic replacement: the old file stays intact until the new file is in place
        AtomicFiles.write(f, bytes, durable = true)
        // Same id with a new first package name: delete the copy at the old location
        val stale = existing.filter { it.second.id == r.id && it.first.absoluteFile != f.absoluteFile }
        stale.forEach { it.first.delete() }
        val kept = existing.filter { it.second.id != r.id } + (f to r)
        val evicted = kept.sortedBy { it.second.lastUsedMs }.take((kept.size - max).coerceAtLeast(0))
        evicted.forEach { it.first.delete() }
        index = kept - evicted.toSet()
        pruneEmptyDirs()
    }

    private fun fileOf(r: Route) = File(File(dir, safe(r.packages.firstOrNull() ?: NO_PACKAGE)), "${safe(r.id)}.json")

    private fun load(): List<Pair<File, Route>> = indexLocked()

    private fun pruneEmptyDirs() {
        dir.listFiles()?.filter { it.isDirectory && it.list()?.isEmpty() == true }?.forEach { it.delete() }
    }

    companion object {
        const val DIR = "routes"
        private const val NO_PACKAGE = "_"
        private val UNSAFE = Regex("[^A-Za-z0-9._-]")
        private fun safe(s: String) = UNSAFE.replace(s, "_").ifEmpty { "_" }.let { if (it == "." || it == "..") "_" else it }

        /** The product copy (created by the app): under files/routes. */
        fun create(context: Context): FileRouteStore = FileRouteStore(File(context.applicationContext.filesDir, DIR))

        @Volatile private var sharedInstance: FileRouteStore? = null

        /** The process-wide shared copy (used by end-of-task recording and replay matching): one lock, one instance. */
        fun shared(context: Context): FileRouteStore =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: create(context).also { sharedInstance = it }
            }
    }
}
