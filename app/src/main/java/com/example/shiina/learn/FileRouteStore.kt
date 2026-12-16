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

    override fun all(): List<Route> = synchronized(lock) { load().map { it.second } }

    override fun put(r: Route) = synchronized(lock) { putLocked(r, load()) }

    override fun putReplacing(r: Route) = synchronized(lock) {
        val existing = load()
        val old = existing.filter { sameTemplate(it.second, r) }
        putLocked(replacing(r, old.map { it.second }), existing)
        old.filter { it.second.id != r.id }.forEach { it.first.delete() }
        pruneEmptyDirs()
    }

    override fun update(id: String, change: (Route) -> Route?) = synchronized(lock) {
        val existing = load()
        existing.firstOrNull { it.second.id == id }?.second?.let(change)?.let { putLocked(it, existing) }
        Unit
    }

    override fun remove(id: String) = synchronized(lock) {
        load().filter { it.second.id == id }.forEach { it.first.delete() }
        pruneEmptyDirs()
    }

    override fun clear() = synchronized(lock) { dir.deleteRecursively(); Unit }

    override fun count(): Int = synchronized(lock) { load().size }

    private fun putLocked(r: Route, existing: List<Pair<File, Route>>) {
        val bytes = RouteCodec.encode(r).toByteArray()
        require(r.steps.size <= MAX_ROUTE_STEPS && bytes.size <= MAX_ROUTE_BYTES) { "route ${r.id} too large" }
        val f = fileOf(r)
        f.parentFile?.mkdirs()
        // Atomic replacement: the old file stays intact until the new file is in place
        AtomicFiles.write(f, bytes, durable = true)
        // Same id with a new first package name: delete the copy at the old location
        existing.filter { it.second.id == r.id && it.first.absoluteFile != f.absoluteFile }.forEach { it.first.delete() }
        val kept = existing.filter { it.second.id != r.id } + (f to r)
        kept.sortedBy { it.second.lastUsedMs }.take((kept.size - max).coerceAtLeast(0)).forEach { it.first.delete() }
        pruneEmptyDirs()
    }

    private fun fileOf(r: Route) = File(File(dir, safe(r.packages.firstOrNull() ?: NO_PACKAGE)), "${safe(r.id)}.json")

    private fun load(): List<Pair<File, Route>> =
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
