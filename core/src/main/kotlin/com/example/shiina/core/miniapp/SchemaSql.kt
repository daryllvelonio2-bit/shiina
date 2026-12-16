package com.example.shiina.core.miniapp

/**
 * SQL for creating tables. Table names and column names are already restricted by [ManifestCheck] to lowercase letters, digits, and underscores,
 * but keywords such as order and group also comply, so always wrap them in double quotes.
 */
object SchemaSql {
    /** The internal columns at the front of every user table (design draft §6.3). */
    private const val INTERNAL_COLUMNS =
        "_id INTEGER PRIMARY KEY AUTOINCREMENT, _created INTEGER, _updated INTEGER, _source TEXT"

    /** A column's SQL type. required is not written as NOT NULL: validation is done in actions, so migration will not fail because of old data. */
    fun sqlType(type: ColType): String = when (type) {
        ColType.text, ColType.date, ColType.enum, ColType.json, ColType.file -> "TEXT"
        ColType.number -> "REAL"
        ColType.money, ColType.bool, ColType.time, ColType.ref -> "INTEGER"
    }

    fun quote(name: String): String = "\"" + name.replace("\"", "\"\"") + "\""

    /** CREATE TABLE for a user table: internal columns first, then the declared columns in manifest order. Executing when the table already exists errors (migration relies on this to detect leftovers). */
    fun createTable(name: String, t: TableDecl): String {
        val cols = t.columns.entries.joinToString("") { (col, decl) -> ", ${quote(col)} ${sqlType(decl.type)}" }
        return "CREATE TABLE ${quote(name)} ($INTERNAL_COLUMNS$cols)"
    }

    /**
     * Internal tables: _shiina_log is the change log (one batch per action, ordered by seq within a batch; op is insert|update|delete,
     * old/new are JSON of the affected fields of that row), _shiina_meta stores key-values (such as schema_version).
     */
    fun internalTables(): List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS _shiina_log (batch INTEGER, seq INTEGER, at INTEGER, action TEXT, source TEXT, " +
            "tbl TEXT, row INTEGER, op TEXT, old TEXT, new TEXT, PRIMARY KEY(batch, seq))",
        "CREATE TABLE IF NOT EXISTS _shiina_meta (key TEXT PRIMARY KEY, value TEXT)",
    )

    /** Create the internal tables and all user tables from the manifest, skipping ones that already exist; schema_version is written as 1 only if not present yet, without overwriting the post-migration value. */
    fun init(db: SqlDb, m: MiniAppManifest) = db.tx {
        internalTables().forEach { db.exec(it) }
        val existing = db.query("SELECT name FROM sqlite_master WHERE type = 'table'").rows.map { it.single() as String }.toSet()
        m.tables.filterKeys { it !in existing }.forEach { (name, t) -> db.exec(createTable(name, t)) }
        db.exec("INSERT OR IGNORE INTO _shiina_meta (key, value) VALUES ('schema_version', '1')")
    }
}
