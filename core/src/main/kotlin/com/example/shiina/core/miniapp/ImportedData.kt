package com.example.shiina.core.miniapp

import java.io.File

/** Why an imported data.db cannot be used: the UI phrases it in the local language from this, English details only go to the log. */
enum class DataProblem {
    /** Not a SQLite database that can be opened. */
    Unreadable,

    /** The database is corrupt (quick_check failed). */
    Damaged,

    /** A table in the manifest is missing from the database. */
    MissingTable,

    /** The same-named thing is a view or a virtual table. */
    NotPlainTable,

    /** A column is missing or has the wrong type. */
    ColumnMismatch,

    /** Some row's `_id` is not an integer in 1..[ImportedData.MAX_ID] (other mismatched columns only null out or skip that row; see [DataCheck.Usable]). */
    WrongValue,

    /** Duplicate _ids. */
    RepeatedId,

    /** Checked usable, but copying failed (only happens at install time). */
    CopyFailed,
}

/** Whether the data.db in an import package can be used. */
sealed interface DataCheck {
    /**
     * Usable; [rows] is the number of rows to copy into each table in the manifest. [nulled] is the count of values that did not match their column (nulled, not copied),
     * [skipped] is the count of rows not copied because a required column's value did not match -- Shiina changing structure itself (removing an enum option, changing text to a date, etc.) leaves such old values behind.
     */
    data class Usable(val rows: Map<String, Int>, val nulled: Int = 0, val skipped: Int = 0) : DataCheck {
        val total: Int get() = rows.values.sum()
    }

    /** Unusable; [problem] is for the UI, [detail] is English detail for the log only. */
    data class Unusable(val problem: DataProblem, val detail: String) : DataCheck
}

/** Thrown when [ImportedData.copy] refuses, carrying the reason. */
class ImportedDataException(val problem: DataProblem, detail: String) : IllegalArgumentException(detail)

/**
 * The data.db inside an import package (design doc section 12.2 step 3). Someone else's file: export already changed sources to import and removed the change log,
 * but import trusts none of it: first [check] that it is an intact SQLite database with every table and column in the manifest, then run every value through the same conversion used at write time
 * ([Values.fromStored]). An `_id` that is not an integer in 1..[MAX_ID], or a duplicate, makes the whole thing unusable (ref columns and later ids rely on it);
 * other mismatched values (an enum value not among the options, a bool that is not 0/1, a corrupt date or JSON, an out-of-bounds file path, a wrong storage type) are nulled,
 * and a row whose required column mismatches is skipped entirely; both are counted for the user -- Shiina changing structure itself leaves such old values in the database, and they must not lose the whole dataset.
 * An out-of-bounds file path is also nulled: the value never enters the new database, so nothing will parse it, which is as safe as rejecting the whole package.
 * When usable, [copy] copies only the converted rows into a freshly built database, sources always written as import. The source database's schema, triggers, views,
 * extra tables and columns and internal tables are not carried over; the new database's structure always comes only from the manifest.
 */
object ImportedData {
    /** Time limit for each check query: a 5 MB database should come nowhere near it; exceeding it most likely means a tampered database. */
    private const val TIMEOUT_MS = 2_000L

    /**
     * The upper bound for `_id`: pages receive JS numbers, and above 2^53 - 1 they are no longer exact; also far from the Long limit,
     * so after copying, AUTOINCREMENT can keep assigning downwards (hitting the limit gives SQLITE_FULL and no further row can be recorded).
     */
    const val MAX_ID = (1L shl 53) - 1

    /** The internal columns every user table has, with their storage types (see [SchemaSql]). */
    private val INTERNAL = linkedMapOf("_id" to "INTEGER", "_created" to "INTEGER", "_updated" to "INTEGER", "_source" to "TEXT")

    /** The result of a check; when usable it carries the converted rows (in [select]'s columns). */
    private class Read(val check: DataCheck, val rows: Map<String, SqlRows> = emptyMap())

    /**
     * Checks whether [file] can be imported per manifest [m]. [file] must be a throwaway temporary copy that may be moved: it is opened read-write (a WAL database cannot be opened read-only).
     * Unopenable, corrupt, missing tables or columns, and bad `_id` values are all [DataCheck.Unusable]; other mismatched values only count into the nulled and skipped counts of [DataCheck.Usable].
     */
    fun check(file: File, m: MiniAppManifest, opener: SqlOpener): DataCheck = read(file, m, opener).check

    /**
     * Copies the rows of each table in manifest [m] from [source] (checked by [check] first, checked again here) into [target]: [target] is a database just built from the same manifest,
     * with all tables empty. `_id` (ref columns rely on it) and created/updated times are preserved, sources are always import; only columns declared in the manifest are copied, values converted (mismatches nulled, rows with a mismatched required column not copied).
     * Copied in one transaction; any row failing rolls back everything. Returns the number of rows copied; throws [ImportedDataException] when unusable.
     */
    fun copy(source: File, target: SqlDb, m: MiniAppManifest, opener: SqlOpener): Int {
        val read = read(source, m, opener)
        (read.check as? DataCheck.Unusable)?.let { throw ImportedDataException(it.problem, it.detail) }
        return target.tx {
            read.rows.entries.sumOf { (t, r) ->
                val left = target.query("SELECT count(*) FROM ${SchemaSql.quote(t)}").rows.single().single() as Long
                if (left != 0L) throw ImportedDataException(DataProblem.CopyFailed, "table $t of the new mini app is not empty")
                val cols = r.columns + "_source"
                val insert = "INSERT INTO ${SchemaSql.quote(t)} (${cols.joinToString(", ") { SchemaSql.quote(it) }}) " +
                    "VALUES (${r.columns.joinToString(", ") { "?" }}, 'import')"
                r.rows.forEach { target.exec(insert, it) }
                r.rows.size
            }
        }
    }

    private fun read(file: File, m: MiniAppManifest, opener: SqlOpener): Read = try {
        opener.open(file, false).use { inspect(it, m) }
    } catch (e: ImportedDataException) {
        Read(DataCheck.Unusable(e.problem, e.message.orEmpty()))
    } catch (e: Exception) {
        Read(DataCheck.Unusable(DataProblem.Unreadable, "not a readable SQLite database: ${e.message ?: e.javaClass.simpleName}"))
    }

    /** The columns of this table to copy per the manifest: internal columns except source, plus the declared columns. */
    private fun select(table: String, decl: TableDecl): String {
        val cols = INTERNAL.keys.filter { it != "_source" } + decl.columns.keys
        return "SELECT ${cols.joinToString(", ") { SchemaSql.quote(it) }} FROM ${SchemaSql.quote(table)} ORDER BY _id"
    }

    private fun inspect(db: SqlDb, m: MiniAppManifest): Read {
        fun bad(p: DataProblem, detail: String) = Read(DataCheck.Unusable(p, detail))
        val ok = db.query("PRAGMA quick_check", timeoutMs = TIMEOUT_MS).rows.firstOrNull()?.firstOrNull()
        if (ok != "ok") return bad(DataProblem.Damaged, "the database is damaged")
        val master = db.query("SELECT name, type, sql FROM sqlite_master", timeoutMs = TIMEOUT_MS).rows
            .associate { (it[0] as? String) to (it[1] as? String to it[2] as? String) }
        val counts = LinkedHashMap<String, Int>()
        val rows = LinkedHashMap<String, SqlRows>()
        val tally = Tally()
        for ((table, decl) in m.tables) {
            val (type, sql) = master[table] ?: return bad(DataProblem.MissingTable, "table $table is missing")
            // Views and virtual tables would run other people's code (recursive queries, extension modules); only plain tables are accepted
            if (type != "table" || sql.orEmpty().trimStart().startsWith("CREATE VIRTUAL", ignoreCase = true)) {
                return bad(DataProblem.NotPlainTable, "$table is not a plain table")
            }
            val q = SchemaSql.quote(table)
            val physical = db.query("PRAGMA table_info($q)", timeoutMs = TIMEOUT_MS).let { r ->
                val name = r.columns.indexOf("name")
                val ty = r.columns.indexOf("type")
                r.rows.associate { it[name] as String to (it[ty] as? String).orEmpty() }
            }
            val wanted = INTERNAL + decl.columns.mapValues { SchemaSql.sqlType(it.value.type) }
            wanted.forEach { (col, ty) ->
                if (!physical[col].equals(ty, ignoreCase = true)) return bad(DataProblem.ColumnMismatch, "$table.$col is missing or is not $ty")
            }
            val n = db.query("SELECT count(*), count(DISTINCT _id) FROM $q", timeoutMs = TIMEOUT_MS).rows.single()
            if (n[0] != n[1]) return bad(DataProblem.RepeatedId, "$table has repeated _id values")
            val r = db.query(select(table, decl), timeoutMs = TIMEOUT_MS)
            val kept = r.rows.mapNotNull { clean(table, decl, r.columns, it, tally) }
            rows[table] = r.copy(rows = kept)
            counts[table] = kept.size
        }
        return Read(DataCheck.Usable(counts, tally.nulled, tally.skipped), rows)
    }

    /** Counts of nulled values and skipped rows. */
    private class Tally {
        var nulled = 0
        var skipped = 0
    }

    /**
     * Runs each value of a row through the same write-time conversion ([Values.fromStored]) again and returns the values to write into the new database; null when the whole row is skipped.
     * An `_id` that is not an integer in 1..[MAX_ID] makes the whole thing unusable (thrown); a non-integer internal timestamp is nulled; a declared column that mismatches is nulled,
     * and a mismatched required column skips this row (nulled values in its other columns are then not counted).
     */
    private fun clean(table: String, decl: TableDecl, columns: List<String>, row: List<Any?>, tally: Tally): List<Any?>? {
        var nulled = 0
        var skip = false
        val out = columns.mapIndexed { i, col ->
            val v = row[i]
            when (col) {
                "_id" -> (v as? Long)?.takeIf { it in 1..MAX_ID }
                    ?: throw ImportedDataException(DataProblem.WrongValue, "$table._id $v is not an integer in 1..$MAX_ID")
                "_created", "_updated" -> if (v == null || v is Long) v else null.also { nulled++ }
                else -> {
                    val d = decl.columns.getValue(col)
                    Values.fromStored(col, d, v).getOrElse {
                        if (d.required) skip = true else nulled++
                        null
                    }
                }
            }
        }
        if (skip) {
            tally.skipped++
            return null
        }
        tally.nulled += nulled
        return out
    }
}
