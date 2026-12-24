package com.example.shiina.core.miniapp

import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/** Where a miniapp came from: built by oneself, imported, or installed from a directory. */
@Serializable
enum class AppOrigin { Own, Imported, Directory }

/** The switch state of one of a miniapp's feeds; [apps] is the apps a notification feed is bound to, [triggerId] the scheduled trigger. */
@Serializable
data class FeedState(val enabled: Boolean = false, val apps: List<String> = emptyList(), val triggerId: String? = null)

/** An improvement suggestion drafted by Shiina (design doc section 11.5): [text] is for people, [goal] can be used directly as an iteration goal, [signal] is the cause. */
@Serializable
data class Suggestion(val id: String, val text: String, val goal: String, val signal: String, val atMs: Long)

/**
 * One registry entry in index.json; [version] is the current version, [feeds] keyed by feed id.
 * [suggestions] are the improvement suggestions not yet handled; [drafted] is when each kind of signal most recently drafted a suggestion (kept even after the suggestion is deleted, preventing repeats for 7 days).
 */
@Serializable
data class MiniAppEntry(
    val id: String,
    val name: String,
    val version: Int,
    val createdMs: Long,
    val updatedMs: Long,
    val usedMs: Long,
    val origin: AppOrigin,
    val conversationId: String? = null,
    val feeds: Map<String, FeedState> = emptyMap(),
    val suggestions: List<Suggestion> = emptyList(),
    val shortcut: Boolean = false,
    val drafted: Map<String, Long> = emptyMap(),
)

/** One item in the version list, stored at `versions/<n>/note.json`. */
data class VersionInfo(val version: Int, val atMs: Long, val note: String)

/** The result of a rollback (design doc section 11.4). */
sealed interface RollbackResult {
    data object Done : RollbackResult

    /** That version's table structure is not a subset of the current one: restoring the snapshot from [atMs] is needed, and the [newerRows] rows recorded since will be lost; call again with useSnapshot once the user agrees. */
    data class NeedsSnapshot(val atMs: Long, val newerRows: Int) : RollbackResult

    /** Not a subset, and no usable snapshot either. */
    data object NoSnapshot : RollbackResult
}

/**
 * A miniapp's file layout (design doc section 6.1):
 * ```
 * <root>/index.json                 all registry entries
 * <root>/<id>/versions/<n>/         version n: app.json, note.json, UI and script files
 * <root>/<id>/current               current version number
 * <root>/<id>/data/app.db           database (does not follow versions)
 * <root>/<id>/data/files/           files stored in file columns
 * <root>/<id>/data/snapshots/<n>.db snapshot taken before migrating away from version n
 * ```
 * Registry, file and version reads/writes all happen under one lock; action writes go through [engine], not this lock.
 */
class MiniAppStore(
    val root: File,
    private val opener: SqlOpener,
    /** Clock for the registry, versions and change log; the port's "recently used" refresh uses it too. */
    val clock: () -> Long,
    private val random: Random = Random.Default,
) {
    /** A miniapp's data changed (action write, undo, new version saved, rollback); open UIs refresh from this. */
    var onChange: (String) -> Unit = {}

    private val lock = Any()
    private val dbs = HashMap<String, SqlDb>()
    private val readDbs = HashMap<String, SqlDb>()
    private val dataVersions = ConcurrentHashMap<String, Long>()

    /** Non-null during a backup restore ([beginRestore] to [endRestore]): whoever needs to open a database waits here until the files are swapped before opening. */
    @Volatile private var restoreGate: java.util.concurrent.CountDownLatch? = null

    // ---- Registry ----

    fun list(): List<MiniAppEntry> = synchronized(lock) { loadIndex() }

    fun entry(id: String): MiniAppEntry? = if (!ID.matches(id)) null else list().firstOrNull { it.id == id }

    /**
     * Changes one registry entry (last-used time, feed switches, suggestions, etc.); the id cannot change.
     * When bound to another conversation this entry moves to the end of the registry: registry order is creation/binding order, and [boundTo] picks the most recent by it.
     */
    fun update(id: String, f: (MiniAppEntry) -> MiniAppEntry): Unit = synchronized(lock) {
        known(id)
        val all = loadIndex()
        val old = all.firstOrNull { it.id == id } ?: throw NoSuchElementException("no mini app $id")
        val new = f(old)
        require(new.id == id) { "update cannot change the id of $id" }
        val rebound = new.conversationId != null && new.conversationId != old.conversationId
        saveIndex(if (rebound) all.filter { it.id != id } + new else all.map { if (it.id == id) new else it })
    }

    /** The miniapp bound to this conversation (iteration conversation, design doc section 11.2); with several bound, the most recently created or bound. */
    fun boundTo(conversationId: String): String? = list().lastOrNull { it.conversationId == conversationId }?.id

    /**
     * The Latin letters and digits in a name, joined into a lowercase hyphenated string (the name "app" when there are none), plus 4 random hex digits; never collides with existing ones.
     */
    fun newId(name: String): String = synchronized(lock) {
        val slug = name.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.joinToString("-")
            .take(MAX_SLUG).trimEnd('-').ifEmpty { "app" }
        val taken = loadIndex().map { it.id }.toSet()
        generateSequence { "$slug-" + "%04x".format(random.nextInt(0x10000)) }
            .first { it !in taken && !root.resolve(it).exists() }
    }

    /**
     * When a name collides with another miniapp's ([self] itself excluded), append " (2)", " (3)", ...; unchanged when it does not collide; comparison ignores leading/trailing whitespace and case.
     * Creation, import, directory install and renaming all go through here: users and the model identify miniapps by name, and two miniapps with the same name cannot be told apart, leading to reads and writes against the wrong one.
     */
    private fun distinctName(m: MiniAppManifest, self: String?): MiniAppManifest {
        fun key(n: String) = n.trim().lowercase()
        val taken = loadIndex().filter { it.id != self }.map { key(it.name) }.toSet()
        if (key(m.name) !in taken) return m
        val base = m.name.trim()
        val name = generateSequence(2) { it + 1 }.map { "$base ($it)" }.first { key(it) !in taken }
        return m.copy(name = name)
    }

    // ---- Version contents ----

    /** Reads the manifest as of a specific version; the current manifest uses the registry name (the old name may already be taken at rollback time). */
    fun manifest(id: String, version: Int? = null): MiniAppManifest = synchronized(lock) {
        val n = version ?: currentVersion(known(id))
        val m = parseManifest(versionDir(known(id), n).resolve(APP_JSON).readText()).getOrThrow()
        val name = if (version == null) indexedName(id, n) else null
        if (name == null || name == m.name) m else m.copy(name = name)
    }

    private fun indexedName(id: String, version: Int): String? =
        loadIndex().firstOrNull { it.id == id && it.version == version }?.name

    /** The UI, script and other files of version [version]: relative path -> byte size (app.json excluded). */
    fun files(id: String, version: Int? = null): Map<String, Long> {
        val dir = versionDir(known(id), version ?: currentVersion(id))
        return dir.walkTopDown().filter { it.isFile }
            .map { it.relativeTo(dir).invariantSeparatorsPath to it.length() }
            .filter { (path, _) -> path != APP_JSON && path != NOTE_JSON }
            .toMap(sortedMapOf())
    }

    /** Reads one file of version [version]; null when the path is non-compliant or the file does not exist. */
    fun read(id: String, path: String, version: Int? = null): ByteArray? {
        if (!ID.matches(id) || (pathIssue(path) != null && path != APP_JSON)) return null
        if (path == APP_JSON && version == null) return synchronized(lock) {
            val n = currentVersion(id)
            val raw = read(id, path, n) ?: return@synchronized null
            val name = indexedName(id, n) ?: return@synchronized raw
            val m = parseManifest(raw.decodeToString()).getOrNull() ?: return@synchronized raw
            if (m.name == name) raw
            else MiniAppJson.encodeToString(MiniAppManifest.serializer(), m.copy(name = name)).toByteArray()
        }
        val f = versionDir(id, version ?: currentVersion(id)).resolve(path)
        return if (f.isFile) f.readBytes() else null
    }

    /** The current version's directory: UI addresses `https://app.shiina.local/` map here, and the manifest's ui is relative to it. */
    fun uiDir(id: String): File = versionDir(known(id), currentVersion(id))

    /** The version list, ascending by version number. */
    fun versions(id: String): List<VersionInfo> = synchronized(lock) {
        versionNumbers(known(id)).map { n ->
            val note = JSON.decodeFromString(VersionNote.serializer(), versionDir(id, n).resolve(NOTE_JSON).readText())
            VersionInfo(n, note.atMs, note.note)
        }
    }

    // ---- Create and save new version ----

    /**
     * Create: writes version 1 ([note] is this version's change note), builds the database, registers it. Any failed step deletes this miniapp's directory and then throws.
     * When the name collides with an existing miniapp it is stored as [requested] plus a name like " (2)"; the returned registry entry is authoritative.
     */
    fun create(
        requested: MiniAppManifest,
        files: Map<String, ByteArray>,
        origin: AppOrigin,
        conversationId: String?,
        note: String = "",
    ): MiniAppEntry {
        checkFiles(files)
        val entry = synchronized(lock) {
            val m = distinctName(requested, null)
            val id = newId(m.name)
            val now = clock()
            val dir = root.resolve(id)
            try {
                writeVersion(versionDir(id, 1), m, files, now, note)
                writeCurrent(id, 1)
                SchemaSql.init(db(id), m)
                MiniAppEntry(id, m.name, 1, now, now, now, origin, conversationId).also { saveIndex(loadIndex() + it) }
            } catch (e: Throwable) {
                closeDbs(id)
                dir.deleteRecursively()
                throw e
            }
        }
        // IMP-166 verify: create is a registry change like commit/rollback;
        // without the bump, MiniAppsRuntime.changes never fires and an
        // artifact saved from chat stays invisible until a resume/restart.
        bump(entry.id)
        return entry
    }

    /**
     * Saves a new version (design doc section 11.3 steps 3 and 5): with migration, snapshot first -> [SchemaDiff.apply] (transactional, also bumps schema_version by 1)
     * -> write `versions/<max+1>/` -> update current and the registry; keeps the most recent 20 versions and 3 snapshots.
     * Any failed step: database, files, current and registry all return to their pre-call state, then it throws.
     * When the changed name collides with another miniapp it is stored as [requested] plus a name like " (2)"; the returned registry entry is authoritative.
     */
    fun commit(
        id: String,
        requested: MiniAppManifest,
        files: Map<String, ByteArray>,
        plan: SchemaPlan,
        note: String,
        zone: ZoneId = ZoneId.systemDefault(),
    ): MiniAppEntry {
        known(id)
        checkFiles(files)
        val entry = synchronized(lock) {
            val m = distinctName(requested, id)
            val index = loadIndex()
            val old = index.firstOrNull { it.id == id } ?: throw NoSuchElementException("no mini app $id")
            val oldVersion = currentVersion(id)
            val newVersion = (versionNumbers(id).maxOrNull() ?: 0) + 1
            val now = clock()
            val staging = versionsDir(id).resolve("$newVersion$TMP")
            val final = versionDir(id, newVersion)
            val snapshot = snapshotFile(id, oldVersion)
            val snapshotTmp = File(snapshot.path + TMP)
            val snapshotBak = File(snapshot.path + BAK)
            val updated = old.copy(name = m.name, version = newVersion, updatedMs = now)
            var migrated = false
            var snapshotMoved = false
            try {
                staging.deleteRecursively()
                writeVersion(staging, m, files, now, note)
                if (plan.steps.isNotEmpty()) takeSnapshot(id, snapshotTmp, now)
                SchemaDiff.apply(db(id), plan, zone)
                migrated = plan.steps.isNotEmpty()
                move(staging, final)
                if (plan.steps.isNotEmpty()) {
                    if (snapshot.exists()) move(snapshot, snapshotBak)
                    move(snapshotTmp, snapshot)
                    snapshotMoved = true
                }
                writeCurrent(id, newVersion)
                saveIndex(index.map { if (it.id == id) updated else it })
            } catch (e: Throwable) {
                runCatching {
                    if (migrated) restoreDb(id, if (snapshotMoved) snapshot else snapshotTmp)
                    if (snapshotMoved) {
                        snapshot.delete()
                        if (snapshotBak.exists()) move(snapshotBak, snapshot)
                    }
                    snapshotTmp.delete()
                    staging.deleteRecursively()
                    final.deleteRecursively()
                    writeCurrent(id, oldVersion)
                    saveIndex(index)
                }.exceptionOrNull()?.let(e::addSuppressed)
                throw e
            }
            snapshotBak.delete()
            pruneVersions(id, newVersion)
            pruneSnapshots(id)
            updated
        }
        bump(id)
        return entry
    }

    // ---- Rollback ----

    /**
     * Rolls back to version [version] (design doc section 11.4). When that version's table structure is a subset of the database's current structure (only columns or tables added later are missing) it rolls back directly,
     * keeping extra columns and tables around but unshown; when not a subset a snapshot must be restored: with [useSnapshot] false only [RollbackResult.NeedsSnapshot] is returned.
     * Rollback creates no new version; it only points current there.
     */
    fun rollback(id: String, version: Int, useSnapshot: Boolean): RollbackResult {
        val result = synchronized(lock) {
            require(version in versionNumbers(known(id))) { "no version $version of $id" }
            val target = manifest(id, version)
            if (isSubset(id, target)) {
                pointTo(id, version, target)
                return@synchronized RollbackResult.Done
            }
            val (file, atMs) = findSnapshot(id, target) ?: return@synchronized RollbackResult.NoSnapshot
            if (!useSnapshot) return@synchronized RollbackResult.NeedsSnapshot(atMs, newerRows(id, atMs))
            restoreDb(id, file)
            pointTo(id, version, target)
            RollbackResult.Done
        }
        if (result == RollbackResult.Done) bump(id)
        return result
    }

    // ---- Databases ----

    /** Read-write connection, one cached per miniapp; callers must not close it. */
    fun db(id: String): SqlDb = synchronized(lock) {
        known(id)
        awaitRestore()
        dbs.getOrPut(id) { opener.open(dbFile(id).also { it.parentFile.mkdirs() }, false) }
    }

    /** Read-only connection (for read-only SQL), one cached per miniapp; callers must not close it. */
    fun readDb(id: String): SqlDb = synchronized(lock) {
        // Ensure the write connection has been opened first: the database file and WAL settings are built by it
        db(id)
        readDbs.getOrPut(id) { opener.open(dbFile(id), true) }
    }

    /** The engine executing actions per the current version's manifest; the data version bumps after each write or undo. Re-fetch after a rollback or a new version is saved. */
    fun engine(id: String, zone: ZoneId): ActionEngine = ActionEngine(db(known(id)), manifest(id), clock, zone) { bump(id) }

    /** Notification writes and switch/version changes share this lock, so a checked source cannot change before writing. */
    internal fun runIfNoticeFeedCurrent(
        id: String,
        version: Int,
        feed: FeedDecl,
        state: FeedState,
        write: () -> ActionResult,
    ): ActionResult? = synchronized(lock) {
        awaitRestore()
        val current = entry(id)
        if (current?.version != version || !state.enabled || current.feeds[feed.id] != state ||
            feed.on.notification == null || feed !in manifest(id).feeds
        ) return@synchronized null
        write()
    }

    /** The directory holding files stored in file columns, `data/files/` (does not follow versions; columns store paths relative to it). */
    fun filesDir(id: String): File = dataDir(known(id)).resolve("files")

    /** The in-memory data version: bumped after action writes, saving a new version, and rollbacks. */
    fun dataVersion(id: String): Long = dataVersions[id] ?: 0L

    /**
     * Data carried in an import package (design doc section 12.2 step 3): per the current manifest copies the rows of [source] into this miniapp's database ([ImportedData.copy]:
     * already checked, only manifest-declared columns, sources always import); on completion the data version bumps. The database file itself is not swapped, so connections need not be closed;
     * [source] is the caller's temporary copy; it is opened here. Returns rows copied; throws [IllegalArgumentException] when the data is unusable, leaving the database unchanged.
     */
    fun importData(id: String, source: File): Int {
        known(id)
        val n = synchronized(lock) { ImportedData.copy(source, db(id), manifest(id), opener) }
        bump(id)
        return n
    }

    /**
     * Closes all cached connections (around a backup restore's file swap): an open connection would keep reading and writing the already-swapped-out old file.
     * Next time [db] and [readDb] reopen from the file on disk. When [reopened] is true (after the files are swapped) each registered miniapp's data version bumps,
     * so open UIs re-read and re-fetch connections.
     */
    fun closeAll(reopened: Boolean = false) {
        val ids = synchronized(lock) {
            (dbs.keys + readDbs.keys).toSet().forEach(::closeDbs)
            if (reopened) loadIndex().map { it.id } else emptyList()
        }
        ids.forEach(::bump)
    }

    /**
     * A backup restore is about to swap database files: close all connections, and until [endRestore] nobody can open a database ([db] and [readDb] wait).
     * Unblocked, a notification dispatch or feed opening a connection at this moment would hold the old file about to be swapped out, and closing it after the swap would delete the restored -wal and -shm by path.
     */
    fun beginRestore(): Unit = synchronized(lock) {
        restoreGate = java.util.concurrent.CountDownLatch(1)
        (dbs.keys + readDbs.keys).toSet().forEach(::closeDbs)
    }

    /**
     * Restore finished swapping files (or failed halfway): release threads waiting to open a database (they open the files now on disk), bump each registered miniapp's data version,
     * open UIs re-read. Connections are not closed again: while the gate was shut nobody could open a database, connections opened after release attach to the new files, and closing them would instead cut off users in flight.
     * Releasing does not take [lock]: the waiters are waiting inside [lock].
     */
    fun endRestore() {
        restoreGate?.countDown()
        restoreGate = null
        synchronized(lock) { loadIndex().map { it.id } }.forEach(::bump)
    }

    /** Deletes this miniapp: closes connections, deletes the directory, removes the registry entry. */
    fun delete(id: String): Unit = synchronized(lock) {
        if (!ID.matches(id)) return
        closeDbs(id)
        root.resolve(id).deleteRecursively()
        val all = loadIndex()
        if (all.any { it.id == id }) saveIndex(all.filter { it.id != id })
    }

    // ---- Internals ----

    /**
     * An id must look like one made by [newId]; a non-compliant id is treated as no such miniapp (NoSuchElementException, like not found in the registry),
     * never spliced into a path. Defense in depth: callers (tools, bridge, MCP) all check the registry first; the store itself does not rely on this.
     */
    private fun known(id: String): String = id.takeIf { ID.matches(it) } ?: throw NoSuchElementException("no mini app $id")

    private fun bump(id: String) {
        dataVersions.merge(id, 1L, Long::plus)
        onChange(id)
    }

    private fun versionsDir(id: String) = root.resolve(id).resolve("versions")
    private fun versionDir(id: String, n: Int) = versionsDir(id).resolve(n.toString())
    private fun dataDir(id: String) = root.resolve(id).resolve("data")
    private fun dbFile(id: String) = dataDir(id).resolve("app.db")
    private fun snapshotsDir(id: String) = dataDir(id).resolve("snapshots")
    private fun snapshotFile(id: String, n: Int) = snapshotsDir(id).resolve("$n.db")
    private fun indexFile() = root.resolve("index.json")

    private fun currentVersion(id: String): Int =
        root.resolve(id).resolve("current").readText().trim().toIntOrNull() ?: error("bad current version of $id")

    private fun writeCurrent(id: String, n: Int) {
        AtomicFiles.write(root.resolve(id).resolve("current"), n.toString(), durable = true)
    }

    /** Existing version numbers (directory names that are pure digits). */
    private fun versionNumbers(id: String): List<Int> =
        versionsDir(id).list().orEmpty().mapNotNull { it.toIntOrNull() }.sorted()

    private fun writeVersion(dir: File, m: MiniAppManifest, files: Map<String, ByteArray>, atMs: Long, note: String) {
        dir.mkdirs()
        files.forEach { (path, bytes) -> dir.resolve(path).also { it.parentFile.mkdirs() }.writeBytes(bytes) }
        dir.resolve(APP_JSON).writeText(MiniAppJson.encodeToString(MiniAppManifest.serializer(), m))
        dir.resolve(NOTE_JSON).writeText(JSON.encodeToString(VersionNote.serializer(), VersionNote(atMs, note)))
    }

    /** Points current at version [version]; the registry uses that version's name, deduplicated by the save-time rule. */
    private fun pointTo(id: String, version: Int, target: MiniAppManifest) {
        val name = distinctName(target, id).name
        val all = loadIndex()
        writeCurrent(id, version)
        saveIndex(all.map { if (it.id == id) it.copy(name = name, version = version, updatedMs = clock()) else it })
    }

    /** Keeps only the most recent 20 versions; the current version is never deleted. */
    private fun pruneVersions(id: String, current: Int) {
        versionNumbers(id).dropLast(KEEP_VERSIONS).filter { it != current }.forEach { versionDir(id, it).deleteRecursively() }
    }

    /** Keeps only the most recent 3 snapshots (by snapshot time). */
    private fun pruneSnapshots(id: String) {
        snapshots(id).sortedByDescending { it.second }.drop(KEEP_SNAPSHOTS).forEach { (f, _) -> (sidecars(f) + f).forEach(File::delete) }
    }

    /** Existing snapshots: file -> snapshot time. */
    private fun snapshots(id: String): List<Pair<File, Long>> =
        snapshotsDir(id).listFiles().orEmpty().filter { it.isFile && SNAPSHOT_NAME.matches(it.name) }.map { it to snapshotAt(it) }

    /** Copies one out with VACUUM INTO, then records the snapshot time in the copied database (used by the rollback prompt "restore data as of X"). */
    private fun takeSnapshot(id: String, target: File, now: Long) {
        target.parentFile.mkdirs()
        target.delete()
        db(id).vacuumInto(target)
        opener.open(target, false).use { snap ->
            snap.exec("INSERT OR REPLACE INTO _shiina_meta (key, value) VALUES (?, ?)", listOf(SNAPSHOT_AT, now.toString()))
            // Snapshots switch back to ordinary journal mode: afterwards, opening read-only (to read the snapshot time) leaves no -wal or -shm; a snapshot is always a single file
            snap.exec("PRAGMA journal_mode=DELETE")
        }
        sidecars(target).forEach(File::delete)
    }

    private fun snapshotAt(file: File): Long = runCatching {
        opener.open(file, true).use { db ->
            (db.query("SELECT value FROM _shiina_meta WHERE key = ?", listOf(SNAPSHOT_AT)).rows.single().single() as String).toLong()
        }
    }.getOrElse { file.lastModified() }

    /**
     * Swaps the database for [source]: first close the cached connection, delete WAL, copy over, then open; the snapshot-time record is removed.
     * Before swapping, note the largest undo number issued; after swapping, write it back into the new database (taking the larger of the two): numbers given to the user after the snapshot will not be issued again.
     */
    private fun restoreDb(id: String, source: File) {
        val high = BatchNumbers.high(db(id))
        closeDbs(id)
        val target = dbFile(id)
        (sidecars(target) + target).forEach(File::delete)
        source.copyTo(target)
        val db = db(id)
        db.tx {
            db.exec("DELETE FROM _shiina_meta WHERE key = ?", listOf(SNAPSHOT_AT))
            BatchNumbers.record(db, maxOf(high, BatchNumbers.high(db)))
        }
    }

    /**
     * Waits here during a restore (called inside [lock]; [endRestore] releases without taking the lock, so there is no mutual wait).
     * Waiting too long (the restore is stuck) throws, rather than leaving whoever opens a database hanging forever.
     */
    private fun awaitRestore() {
        val gate = restoreGate ?: return
        check(gate.await(RESTORE_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) { "Restoring a backup; miniapp databases are temporarily unavailable" }
    }

    private fun closeDbs(id: String) {
        listOfNotNull(readDbs.remove(id), dbs.remove(id)).forEach { runCatching { it.close() } }
    }

    private fun sidecars(db: File) = listOf(File(db.path + "-wal"), File(db.path + "-shm"), File(db.path + "-journal"))

    /**
     * Whether [target]'s table structure is a subset of the database's current structure: every table and column exists in the database with the same storage type;
     * columns also declared by the current manifest must additionally have the same column type (money and time both store integers, so storage type alone cannot tell them apart).
     */
    private fun isSubset(id: String, target: MiniAppManifest): Boolean {
        val current = manifest(id)
        val db = db(id)
        return target.tables.all { (table, decl) ->
            val physical = db.query("PRAGMA table_info(${SchemaSql.quote(table)})").let { r ->
                val name = r.columns.indexOf("name")
                val type = r.columns.indexOf("type")
                r.rows.associate { it[name] as String to it[type] as String }
            }
            physical.isNotEmpty() && decl.columns.all { (col, d) ->
                physical[col].equals(SchemaSql.sqlType(d.type), ignoreCase = true) &&
                    current.tables[table]?.columns?.get(col)?.let { it.type == d.type } ?: true
            }
        }
    }

    /**
     * A snapshot that can swap the database back to [target]'s version structure: the snapshot version's table declarations are identical to [target]'s (including [target] version's own snapshots),
     * taking the newest one. Snapshots whose version directory has been cleaned away have unrecognizable structure and are not used.
     */
    private fun findSnapshot(id: String, target: MiniAppManifest): Pair<File, Long>? =
        snapshots(id).filter { (file, _) ->
            val n = file.name.removeSuffix(".db").toInt()
            n in versionNumbers(id) && manifest(id, n).tables == target.tables
        }.maxByOrNull { it.second }

    /** Rows newly recorded or changed after the snapshot (what swapping back to the snapshot would lose). */
    private fun newerRows(id: String, atMs: Long): Int {
        val db = db(id)
        val tables = db.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE '\\_shiina\\_%' ESCAPE '\\'")
            .rows.map { it.single() as String }
        return tables.sumOf { t ->
            (db.query("SELECT count(*) FROM ${SchemaSql.quote(t)} WHERE _created > ? OR _updated > ?", listOf(atMs, atMs)).rows.single().single() as Long).toInt()
        }
    }

    private fun loadIndex(): List<MiniAppEntry> {
        val f = indexFile()
        if (!f.isFile) return emptyList()
        return runCatching { JSON.decodeFromString(Index.serializer(), f.readText()).apps }.getOrElse {
            // A corrupt registry entry is left in place rather than preventing the whole feature from starting; each miniapp's directory remains
            AtomicFiles.quarantine(f, AtomicFiles.Quarantine.RenameCorrupt, clock())
            emptyList()
        }
    }

    private fun saveIndex(apps: List<MiniAppEntry>) {
        root.mkdirs()
        AtomicFiles.write(indexFile(), JSON.encodeToString(Index.serializer(), Index(apps)), durable = true)
    }

    private fun move(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    @Serializable
    private data class Index(val apps: List<MiniAppEntry> = emptyList())

    @Serializable
    private data class VersionNote(val atMs: Long, val note: String)

    companion object {
        const val KEEP_VERSIONS = 20
        const val KEEP_SNAPSHOTS = 3
        /** During a restore, opening a database waits at most this long; swapping files is a few renames, normally far less. */
        private const val RESTORE_WAIT_MS = 30_000L
        private const val APP_JSON = "app.json"
        private const val NOTE_JSON = "note.json"
        private const val TMP = ".tmp"
        private const val BAK = ".bak"
        private const val SNAPSHOT_AT = "snapshot_at"
        private const val MAX_SLUG = 32
        private val SNAPSHOT_NAME = Regex("^[0-9]+\\.db$")

        /** An id made by [newId]: a lowercase alphanumeric hyphenated string plus 4 hex digits. */
        val ID = Regex("^[a-z0-9]+(-[a-z0-9]+)*-[0-9a-f]{4}$")
        private val PATH = Regex("^[a-zA-Z0-9_\\-./]+$")
        private val JSON = ShiinaJson.lenientKeysNoDefaults

        /** What is non-compliant about a version file path; null means fine. app.json is written by the manifest and note.json is the version note; neither is accepted. */
        fun pathIssue(path: String): String? = when {
            !PATH.matches(path) -> "only letters, digits, _ - . / are allowed"
            path.startsWith("/") -> "must be relative"
            ".." in path -> "must not contain .."
            path.split('/').any { it.isEmpty() || it == "." } -> "empty or . segment"
            path == APP_JSON || path == NOTE_JSON -> "$path is reserved"
            else -> null
        }

        private fun checkFiles(files: Map<String, ByteArray>) {
            files.keys.forEach { p -> pathIssue(p)?.let { throw IllegalArgumentException("bad file path \"$p\": $it") } }
        }
    }
}
