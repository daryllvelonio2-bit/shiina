package com.example.shiina.core.miniapp

import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** The package's meta.json: [format] is the package format version, [lib] the component library version, [note] the change notes, [withData] whether data.db is included. */
@Serializable
data class PackageMeta(val format: Int = 1, val shiinaVersion: String, val lib: Int, val note: String, val withData: Boolean)

/** Everything in a package; [files] are the files under ui/ and scripts/ plus icon.png (relative path -> bytes), [data] is data.db. */
data class PackageContent(val manifest: MiniAppManifest, val files: Map<String, ByteArray>, val meta: PackageMeta, val data: ByteArray?)

/**
 * The result of installing a package (import page and MCP-from-computer import take the same path): [outcome] is the saver's result; when it succeeds and the package carries data, [dataRows] is the number of rows copied in,
 * [dataError] is why the data was unusable (the miniapp is still installed then, just empty; English details go only to the log).
 */
data class InstallResult(val outcome: SaveOutcome, val dataRows: Int? = null, val dataError: DataProblem? = null)

/** Why a package cannot be accepted: the UI phrases it in the local language from this. */
enum class PackageProblem {
    /** Not a valid package (corrupt zip, wrong entries, unreadable manifest or meta, etc.). */
    Invalid,

    /** The package itself, or once unzipped, exceeds 5 MB. */
    TooLarge,

    /** The package format is newer than this Shiina recognizes. */
    NewerFormat,

    /** This address may not be opened from here (app layer). */
    NotAllowed,

    /** The package could not be obtained (app layer). */
    Empty,
}

/** Reading a package failed; [problem] is for the UI, the message is English detail for the log only. */
class PackageException(message: String, val problem: PackageProblem = PackageProblem.Invalid) : Exception(message)

/**
 * A shareable .shiinaapp package (design doc section 12): a zip holding app.json, meta.json, ui/..., scripts/..., icon.png, plus data.db when data is included.
 * Reading packages faces files given by other people: paths are checked entry by entry, limits are set on the actually-inflated byte and entry counts, and any single problem fails the whole thing with no partial content.
 */
object MiniAppPackage {
    const val MAX_BYTES = 5L * 1024 * 1024
    const val MAX_FILES = 200
    const val FORMAT = 1

    private const val APP_JSON = "app.json"
    private const val META_JSON = "meta.json"
    private const val ICON = "icon.png"
    private const val DATA_DB = "data.db"
    private val DIRS = listOf("ui/", "scripts/")
    private val TOP_FILES = setOf(APP_JSON, META_JSON, ICON, DATA_DB)

    /** meta.json is first checked for format version, then parsed as the current format; unknown keys do not error, the format version is the gatekeeper. */
    private val META_CODEC = ShiinaJson.lenientKeysEncodeDefaults

    /**
     * Packs. Entry order is fixed (app.json, meta.json, icon.png, ui/ and scripts/ sorted by path, data.db last),
     * and times are all written as one fixed value, so identical content packs to identical bytes. Binding items must be cleared with [stripBindings] beforehand; here they are written as-is.
     */
    fun export(content: PackageContent): ByteArray {
        content.files.keys.forEach { p -> fileIssue(p)?.let { throw IllegalArgumentException("bad file path \"$p\": $it") } }
        require(content.meta.withData == (content.data != null)) { "meta.withData must match whether data is given" }
        val entries = buildList {
            add(APP_JSON to MiniAppJson.encodeToString(MiniAppManifest.serializer(), content.manifest).toByteArray())
            add(META_JSON to META_CODEC.encodeToString(PackageMeta.serializer(), content.meta).toByteArray())
            content.files[ICON]?.let { add(ICON to it) }
            content.files.filterKeys { it != ICON }.toSortedMap().forEach { (p, b) -> add(p to b) }
            content.data?.let { add(DATA_DB to it) }
        }
        // A fixed instant converted in the local timezone, written as DOS time it is 2000-01-01 00:00 in any timezone, with no extended timestamps
        val fixedTime = LocalDateTime.of(2000, 1, 1, 0, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name).apply { time = fixedTime })
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** Reads a package given by someone else. Any failed check returns failure (the message says what is wrong) and never returns half-read content. */
    fun read(bytes: ByteArray): Result<PackageContent> = try {
        Result.success(readChecked(bytes))
    } catch (e: PackageException) {
        Result.failure(e)
    } catch (e: Exception) {
        // Corrupt zip structure (ZipException, EOF, a name that is not valid UTF-8, etc.)
        Result.failure(PackageException("not a valid package: ${e.message ?: e.javaClass.simpleName}"))
    }

    /** Clears machine-local binding items: the apps of every notification feed. Nothing else is touched. */
    fun stripBindings(m: MiniAppManifest): MiniAppManifest = m.copy(
        feeds = m.feeds.map { f ->
            val n = f.on.notification ?: return@map f
            f.copy(on = f.on.copy(notification = n.copy(apps = emptyList())))
        },
    )

    /**
     * Exports [db] as a database [target] that may go into a package (must not already exist): checkpoint first, then VACUUM INTO,
     * then open the copy with [opener], delete _shiina_log, change every user table's _source to import, remove log-batch records from _shiina_meta,
     * and finally tidy up so deleted content does not linger in free pages. The original database is untouched.
     */
    fun exportData(db: SqlDb, target: File, opener: SqlOpener) {
        db.checkpoint()
        db.vacuumInto(target)
        opener.open(target, false).use { copy ->
            copy.tx {
                copy.exec("DROP TABLE IF EXISTS _shiina_log")
                userTables(copy).forEach { t ->
                    val hasSource = copy.query("PRAGMA table_info(${SchemaSql.quote(t)})").rows.any { it[1] == "_source" }
                    if (hasSource) copy.exec("UPDATE ${SchemaSql.quote(t)} SET _source = 'import'")
                }
                copy.exec(
                    "DELETE FROM _shiina_meta WHERE key LIKE 'undone:%' OR key = 'batch_high' OR key LIKE ?",
                    listOf(BatchNumbers.TABLE_DROP_PREFIX + "%"),
                )
            }
            copy.exec("VACUUM")
            copy.checkpoint()
        }
    }

    /** User tables: all tables other than internal tables starting with _shiina_ and system tables starting with sqlite_. */
    private fun userTables(db: SqlDb): List<String> = db.query(
        "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE '\\_shiina\\_%' ESCAPE '\\' " +
            "AND name NOT LIKE 'sqlite\\_%' ESCAPE '\\' ORDER BY name",
    ).rows.map { it.single() as String }

    private fun readChecked(bytes: ByteArray): PackageContent {
        if (bytes.size > MAX_BYTES) fail("package is larger than 5 MB", PackageProblem.TooLarge)
        val entries = LinkedHashMap<String, ByteArray>()
        val dirs = HashSet<String>()
        var total = 0L
        var count = 0
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                // Directories count as entries too: otherwise tens of thousands of empty directory entries could squeeze into 5 MB
                if (++count > MAX_FILES) fail("package has more than $MAX_FILES entries")
                if (name in entries || name in dirs) fail("duplicate entry \"$name\"")
                if (entry.isDirectory) {
                    dirIssue(name)?.let { fail("bad entry \"$name\": $it") }
                    // A directory entry should have no content. Skipping without reading would make the next nextEntry inflate its data wholesale and uncounted (directory-form zip bomb);
                    // try reading just one byte; if there is any, fail immediately
                    if (zip.read() >= 0) fail("directory entry \"$name\" has data")
                    dirs += name
                    continue
                }
                entryIssue(name)?.let { fail("bad entry \"$name\": $it") }
                val data = readLimited(zip, MAX_BYTES - total)
                total += data.size
                entries[name] = data
            }
        }
        val appJson = entries.remove(APP_JSON) ?: fail("missing app.json")
        val metaJson = entries.remove(META_JSON) ?: fail("missing meta.json")
        val manifest = parseManifest(appJson.toString(Charsets.UTF_8))
            .getOrElse { fail("app.json is not a valid manifest: ${it.message}") }
        val meta = parseMeta(metaJson)
        val data = entries.remove(DATA_DB)
        if (meta.withData && data == null) fail("meta.json says withData but data.db is missing")
        if (!meta.withData && data != null) fail("data.db is present but meta.json says withData is false")
        return PackageContent(manifest, entries, meta, data)
    }

    private fun parseMeta(bytes: ByteArray): PackageMeta {
        val obj = runCatching { META_CODEC.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject }
            .getOrElse { fail("meta.json is not a JSON object") }
        val format = obj["format"]?.let { e -> runCatching { e.jsonPrimitive.int }.getOrElse { fail("meta.json format is not a number") } } ?: FORMAT
        if (format < 1) fail("meta.json format $format is not valid")
        if (format > FORMAT) {
            fail("package format $format is newer than this version of Shiina supports ($FORMAT); update Shiina to import it", PackageProblem.NewerFormat)
        }
        return runCatching { META_CODEC.decodeFromJsonElement(PackageMeta.serializer(), obj) }
            .getOrElse { fail("meta.json is invalid: ${it.message}") }
    }

    /**
     * Reads all bytes from the current entry, at most [budget]; exceeding it fails. Counts actually-inflated bytes and does not trust the size in the entry header.
     */
    private fun readLimited(input: InputStream, budget: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var read = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            read += n
            if (read > budget) fail("package unpacks to more than 5 MB", PackageProblem.TooLarge)
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** What is wrong with a package file entry's path; null means it is fine. */
    private fun entryIssue(name: String): String? = when {
        name in TOP_FILES -> null
        else -> fileIssue(name)
    }

    /** Path rules for files under ui/ and scripts/ and icon.png: reuse the version-directory rules [MiniAppStore.pathIssue], additionally restricted to the top-level location. */
    private fun fileIssue(path: String): String? {
        if (path == ICON) return null
        MiniAppStore.pathIssue(path)?.let { return it }
        return if (DIRS.any { path.startsWith(it) }) null else "only app.json, meta.json, icon.png, data.db, ui/ and scripts/ are allowed"
    }

    /** A directory entry may only be ui/, scripts/ or a compliant subdirectory of them. */
    private fun dirIssue(name: String): String? {
        val path = name.removeSuffix("/")
        if ("$path/" in DIRS) return null
        MiniAppStore.pathIssue(path)?.let { return it }
        return if (DIRS.any { path.startsWith(it) }) null else "only ui/ and scripts/ directories are allowed"
    }

    private fun fail(message: String, problem: PackageProblem = PackageProblem.Invalid): Nothing = throw PackageException(message, problem)
}
