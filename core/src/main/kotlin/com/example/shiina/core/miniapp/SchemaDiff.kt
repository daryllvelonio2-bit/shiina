package com.example.shiina.core.miniapp

import java.time.ZoneId

/** A move in a manifest patch: column [from] of table [table] is renamed to [to]. Migration renames by this rather than guessing. */
data class Rename(val table: String, val from: String, val to: String)

/** One migration step. */
sealed interface SchemaStep {
    data class AddTable(val name: String, val decl: TableDecl) : SchemaStep

    /** ALTER TABLE ... ADD COLUMN; old rows get the constant default. */
    data class AddColumn(val table: String, val column: String, val decl: ColumnDecl) : SchemaStep

    /** Build a new table -> copy data -> drop the old table -> rename. [renames] is old column name -> new column name, [dropped] the old columns no longer kept. */
    data class Rebuild(val table: String, val decl: TableDecl, val renames: Map<String, String>, val dropped: List<String>) : SchemaStep

    data class DropTable(val name: String) : SchemaStep
}

/**
 * A change that loses data, which must be asked about first. [what] looks like `entries.note`, `entries`, `entries.amount type money->text`,
 * `entries.category values -Snacks`; [rowsWithValue] is the number of affected rows.
 */
data class Destructive(val what: String, val rowsWithValue: Int)

data class SchemaPlan(val steps: List<SchemaStep>, val destructive: List<Destructive>)

/**
 * Table-structure differences between old and new manifests (design doc section 11.3). Adding tables and columns migrates automatically; dropping columns or tables, changing types, and removing enum values are recorded as [Destructive];
 * changing required to optional, adding enum values and changing defaults need no database change. System SQLite has no DROP COLUMN or RENAME COLUMN, so renames, column drops and type changes all rebuild the table.
 */
object SchemaDiff {
    private val INTERNAL_COLUMNS = listOf("_id", "_created", "_updated", "_source")

    /**
     * Computes the steps from [old] to [new] and the data that would be lost (row counts checked live from [db]). Throws IllegalArgumentException when [renames] points at a nonexistent table or column.
     * When the database still holds tables or columns absent from the manifest (as after rolling back to a subset structure), re-adding a same-named table or column becomes a rebuild and the old data comes back with it.
     */
    fun plan(old: MiniAppManifest, new: MiniAppManifest, renames: List<Rename>, db: SqlDb): SchemaPlan {
        val byTable = renames.filter { it.from != it.to }.groupBy { it.table }
        byTable.forEach { (table, list) -> checkRenames(old, new, table, list) }
        val steps = mutableListOf<SchemaStep>()
        val destructive = mutableListOf<Destructive>()
        new.tables.forEach { (name, decl) ->
            val physical = columnTypes(db, name)
            val oldDecl = old.tables[name]
            if (oldDecl == null) {
                steps += if (physical.isEmpty()) SchemaStep.AddTable(name, decl) else SchemaStep.Rebuild(name, decl, emptyMap(), emptyList())
                return@forEach
            }
            val tableRenames = byTable[name].orEmpty().associate { it.from to it.to }
            val renamedFrom = tableRenames.entries.associate { (from, to) -> to to from }
            val sources = mutableSetOf<String>()
            val added = mutableListOf<String>()
            var typeChanged = false
            decl.columns.forEach { (col, d) ->
                val source = renamedFrom[col] ?: col.takeIf { it in oldDecl.columns && it !in tableRenames }
                if (source == null) {
                    added += col
                    return@forEach
                }
                sources += source
                val was = oldDecl.columns.getValue(source)
                when {
                    was.type != d.type -> {
                        typeChanged = true
                        destructive += Destructive("$name.$col type ${was.type}→${d.type}", countNotNull(db, name, source))
                    }
                    d.type == ColType.enum -> {
                        val removed = was.values.filter { it !in d.values }
                        if (removed.isNotEmpty()) {
                            destructive += Destructive("$name.$col values " + removed.joinToString(" ") { "-$it" }, countIn(db, name, source, removed))
                        }
                    }
                }
            }
            // An old column taken over by no column of the new table counts as dropped: including another column renamed onto its name, overwriting its original value.
            // Likewise a hidden column left in the database after a rollback loses its name to a rename
            val dropped = oldDecl.columns.keys.filter { it !in sources } +
                physical.keys.filter { it !in oldDecl.columns && it in renamedFrom }
            dropped.forEach { destructive += Destructive("$name.$it", countNotNull(db, name, it)) }
            val leftover = added.any { it in physical }
            if (tableRenames.isNotEmpty() || dropped.isNotEmpty() || typeChanged || leftover) {
                steps += SchemaStep.Rebuild(name, decl, tableRenames, dropped)
            } else {
                added.forEach { steps += SchemaStep.AddColumn(name, it, decl.columns.getValue(it)) }
            }
        }
        old.tables.keys.filter { it !in new.tables }.forEach { name ->
            steps += SchemaStep.DropTable(name)
            destructive += Destructive(name, count(db, "SELECT count(*) FROM ${SchemaSql.quote(name)}"))
        }
        return SchemaPlan(steps, destructive)
    }

    /**
     * Runs all steps of [plan] in one transaction and bumps _shiina_meta's schema_version by 1; any step throwing rolls back everything,
     * leaving no half-built `<table>__new`. [db] must already be [SchemaSql.init]ed. Local times in defaults are interpreted per [zone].
     */
    fun apply(db: SqlDb, plan: SchemaPlan, zone: ZoneId = ZoneId.systemDefault()) {
        if (plan.steps.isEmpty()) return
        db.tx {
            plan.steps.forEach { step ->
                when (step) {
                    is SchemaStep.AddTable -> db.exec(SchemaSql.createTable(step.name, step.decl))
                    is SchemaStep.AddColumn -> {
                        val t = SchemaSql.quote(step.table)
                        val c = SchemaSql.quote(step.column)
                        db.exec("ALTER TABLE $t ADD COLUMN $c ${SchemaSql.sqlType(step.decl.type)}")
                        backfill(step.decl, zone)?.let { db.exec("UPDATE $t SET $c = ?", listOf(it)) }
                    }
                    is SchemaStep.Rebuild -> rebuild(db, step, zone)
                    is SchemaStep.DropTable -> {
                        BatchNumbers.recordTableDrop(db, step.name)
                        db.exec("DROP TABLE ${SchemaSql.quote(step.name)}")
                    }
                }
            }
            db.exec("UPDATE _shiina_meta SET value = CAST(CAST(value AS INTEGER) + 1 AS TEXT) WHERE key = 'schema_version'")
        }
    }

    /**
     * Builds `<table>__new` -> copies over by the new types (internal columns as-is) -> drops the old table -> renames; the AUTOINCREMENT sequence is carried over too, so deleted _ids are never reused.
     * Columns present in the database, absent from the new manifest, and not consumed by a drop or rename (left behind after rolling back to a subset structure, design doc section 11.4) are carried over after the declared columns at their original storage types.
     */
    private fun rebuild(db: SqlDb, step: SchemaStep.Rebuild, zone: ZoneId) {
        val table = step.table
        val tmp = "${table}__new"
        val physical = columnTypes(db, table)
        val renamedFrom = step.renames.entries.associate { (from, to) -> to to from }
        val exprs = INTERNAL_COLUMNS.map(SchemaSql::quote).toMutableList()
        val args = mutableListOf<Any?>()
        val sources = mutableSetOf<String>()
        step.decl.columns.forEach { (col, d) ->
            val source = renamedFrom[col] ?: col.takeIf { it in physical && it !in step.renames }
            source?.let(sources::add)
            val type = SchemaSql.sqlType(d.type)
            exprs += when {
                source == null -> "?".also { args += backfill(d, zone) }
                // Same storage type: copy as-is, lest CAST truncate old data (such as decimals in an integer column)
                physical[source].equals(type, ignoreCase = true) -> SchemaSql.quote(source)
                else -> "CAST(${SchemaSql.quote(source)} AS $type)"
            }
        }
        val kept = physical.keys.filter {
            it !in INTERNAL_COLUMNS && it !in sources && it !in step.dropped && it !in step.decl.columns
        }
        exprs += kept.map(SchemaSql::quote)
        val targets = INTERNAL_COLUMNS + step.decl.columns.keys + kept
        db.exec(SchemaSql.createTable(tmp, step.decl))
        kept.forEach { db.exec("ALTER TABLE ${SchemaSql.quote(tmp)} ADD COLUMN ${SchemaSql.quote(it)} ${physical.getValue(it)}") }
        db.exec(
            "INSERT INTO ${SchemaSql.quote(tmp)} (${targets.joinToString(", ", transform = SchemaSql::quote)}) " +
                "SELECT ${exprs.joinToString(", ")} FROM ${SchemaSql.quote(table)}",
            args,
        )
        val seq = db.query("SELECT seq FROM sqlite_sequence WHERE name = ?", listOf(table)).rows.firstOrNull()?.single()
        db.exec("DROP TABLE ${SchemaSql.quote(table)}")
        db.exec("ALTER TABLE ${SchemaSql.quote(tmp)} RENAME TO ${SchemaSql.quote(table)}")
        if (seq != null) {
            db.exec("DELETE FROM sqlite_sequence WHERE name = ?", listOf(table))
            db.exec("INSERT INTO sqlite_sequence (name, seq) VALUES (?, ?)", listOf(table, seq))
        }
    }

    /**
     * The value a newly added column gives old rows: constant defaults converted per [Values.defaultOf] (illegal throws, the migration rolls back as a whole);
     * write-time-varying defaults (time's "now" and "today", date's "today"; see [Values.defaultDependsOnNow]) point at the write moment (or day),
     * which old rows do not know, so they are left empty rather than fabricated.
     */
    private fun backfill(d: ColumnDecl, zone: ZoneId): Any? {
        if (d.default == null || Values.defaultDependsOnNow(d, zone)) return null
        // Defaults reaching here are unrelated to "now"; nowMs is not needed
        return Values.defaultOf(d, nowMs = 0L, zone = zone)
    }

    private fun checkRenames(old: MiniAppManifest, new: MiniAppManifest, table: String, list: List<Rename>) {
        val before = requireNotNull(old.tables[table]) { "rename: no table \"$table\" in the old manifest" }
        val after = requireNotNull(new.tables[table]) { "rename: no table \"$table\" in the new manifest" }
        list.forEach { r ->
            require(r.from in before.columns) { "rename $table.${r.from}: no such column in the old manifest" }
            require(r.to in after.columns) { "rename $table.${r.to}: no such column in the new manifest" }
        }
        require(list.map { it.from }.toSet().size == list.size) { "rename $table: a column is renamed twice" }
        require(list.map { it.to }.toSet().size == list.size) { "rename $table: two columns renamed to the same name" }
    }

    /** Existing column names of this table in the database -> declared SQL type; empty when the table does not exist. */
    private fun columnTypes(db: SqlDb, table: String): Map<String, String> =
        db.query("PRAGMA table_info(${SchemaSql.quote(table)})").let { r ->
            val name = r.columns.indexOf("name")
            val type = r.columns.indexOf("type")
            r.rows.associate { it[name] as String to it[type] as String }
        }

    private fun countNotNull(db: SqlDb, table: String, col: String) =
        count(db, "SELECT count(*) FROM ${SchemaSql.quote(table)} WHERE ${SchemaSql.quote(col)} IS NOT NULL")

    private fun countIn(db: SqlDb, table: String, col: String, values: List<String>) = count(
        db,
        "SELECT count(*) FROM ${SchemaSql.quote(table)} WHERE ${SchemaSql.quote(col)} IN (${values.joinToString(", ") { "?" }})",
        values,
    )

    private fun count(db: SqlDb, sql: String, args: List<Any?> = emptyList()): Int =
        (db.query(sql, args).rows.single().single() as Long).toInt()
}
