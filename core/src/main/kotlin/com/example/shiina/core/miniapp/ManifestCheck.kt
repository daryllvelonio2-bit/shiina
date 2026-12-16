package com.example.shiina.core.miniapp

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.time.ZoneOffset
import java.util.regex.PatternSyntaxException

/**
 * Checks a manifest item by item: each returned item is one English sentence starting with the path of where it went wrong (for example `actions.add.table: no table "entry"`),
 * shown directly to the model building a miniapp and to the import UI. An empty list means it passed.
 */
object ManifestCheck {
    /** The naming rule shared by table names, column names, action names and feed ids. */
    private val NAME = Regex("^[a-z][a-z0-9_]{0,39}$")
    private val HH_MM = Regex("^([01][0-9]|2[0-3]):[0-5][0-9]$")
    private val FILTER_OPS = setOf("=", "!=", "<", "<=", ">", ">=", "like")
    private const val FILTER_FORM = "expected \"<column> <op>\" with op one of = != < <= > >= like"

    /** The columns the runtime adds automatically to every table; actions may reference them. */
    private val INTERNAL_COLUMNS = setOf("_id", "_created", "_updated", "_source")
    private val WRITE_KINDS = setOf(ActionKind.insert, ActionKind.update, ActionKind.delete)
    private val TABLE_KINDS = WRITE_KINDS + setOf(ActionKind.query, ActionKind.aggregate)

    /** These action kinds must declare the corresponding capability in uses first. */
    internal val KIND_USES = mapOf(ActionKind.ai to "ai", ActionKind.ask_shiina to "task", ActionKind.script to "script")
    private const val MIN_EVERY_MINUTES = 15
    private const val MAX_LIMIT = 1000

    /** [files] is this version's package file paths (relative to the version directory), used to check that ui and scripts exist. */
    fun issues(m: MiniAppManifest, files: Set<String>): List<String> = buildList {
        if (m.schema != 1) add("schema: unsupported ${m.schema}")
        if (m.name.isBlank()) add("name: empty")
        if (m.lib != 1) add("lib: unsupported ${m.lib}")
        m.uses.filter { it !in KNOWN_USES }.forEach { add("uses: unknown \"$it\"") }
        if (m.ui !in files) add("ui: missing ${m.ui}")
        m.tables.forEach { (name, table) -> checkTable(m, name, table) }
        m.actions.forEach { (name, action) -> checkAction(m, name, action, files) }
        val seen = mutableSetOf<String>()
        m.feeds.forEach { feed ->
            checkFeed(m, feed)
            if (!seen.add(feed.id)) add("feeds.${feed.id}.id: duplicate")
        }
    }

    private fun MutableList<String>.checkTable(m: MiniAppManifest, name: String, table: TableDecl) {
        val at = "tables.$name"
        if (!NAME.matches(name)) add("$at: bad name")
        if (table.columns.isEmpty()) add("$at.columns: no columns")
        table.columns.forEach { (col, decl) ->
            val c = "$at.columns.$col"
            if (!NAME.matches(col)) add("$c: bad name")
            if (decl.type == ColType.ref) when {
                decl.ref == null -> add("$c.ref: required for ref")
                decl.ref !in m.tables -> add("$c.ref: no table \"${decl.ref}\"")
            }
            if (decl.type == ColType.enum) {
                if (decl.values.isEmpty()) add("$c.values: enum needs values")
                else if (decl.default != null && (decl.default as? JsonPrimitive)?.takeIf { it.isString }?.content !in decl.values) {
                    add("$c.default: not one of values")
                }
            }
        }
    }

    private fun MutableList<String>.checkAction(m: MiniAppManifest, name: String, a: ActionDecl, files: Set<String>) {
        val at = "actions.$name"
        if (!NAME.matches(name)) add("$at: bad name")
        KIND_USES[a.kind]?.let { use -> if (use !in m.uses) add("$at.kind: needs uses \"$use\"") }
        if (a.kind in TABLE_KINDS) {
            val table = a.table?.let { m.tables[it] }
            when {
                a.table == null -> add("$at.table: required for ${a.kind}")
                table == null -> add("$at.table: no table \"${a.table}\"")
                else -> checkColumns(at, a, table.columns.keys + INTERNAL_COLUMNS)
            }
        }
        // insert's params omits a required column without a default: the engine rejects it as required when missing and as unknown when given, so this action can never write
        if (a.kind == ActionKind.insert && a.params != null) {
            a.table?.let { m.tables[it] }?.columns.orEmpty().filter { (col, d) -> d.required && d.default == null && col !in a.params }
                .keys.forEach { add("$at.params: required column \"$it\" has no default and is not a param") }
        }
        if (a.limit != null && a.limit !in 1..MAX_LIMIT) add("$at.limit: must be 1..$MAX_LIMIT")
        if (a.kind == ActionKind.ask_shiina && a.goal.isNullOrBlank()) add("$at.goal: required for ask_shiina")
        if (a.kind == ActionKind.ai && a.prompt.isNullOrBlank()) add("$at.prompt: required for ai")
        // Templates may only reference this call's parameters (design doc section 7.1): everything referenced must be written in params
        listOfNotNull(a.goal?.takeIf { a.kind == ActionKind.ask_shiina }?.let { "goal" to it }, a.prompt?.takeIf { a.kind == ActionKind.ai }?.let { "prompt" to it })
            .forEach { (field, template) ->
                templateParams(template).filter { it !in a.params.orEmpty() }
                    .forEach { add("$at.$field: placeholder {{$it}} is not a declared param of $name") }
            }
        a.then?.let { writeActionIssue(m, it) }?.let { add("$at.then: $it") }
        if (a.kind == ActionKind.script) when {
            a.file == null -> add("$at.file: required for script")
            a.file !in files -> add("$at.file: missing ${a.file}")
        }
        a.writes.filter { writeActionIssue(m, it) != null }.forEach { add("$at.writes: \"$it\" is not a write action") }
    }

    /** Every column referenced in an action must be in the table (internal columns included); a filters value is "<column> <comparator>". */
    private fun MutableList<String>.checkColumns(at: String, a: ActionDecl, known: Set<String>) {
        fun refs(field: String, cols: List<String>) = cols.filter { it !in known }.forEach { add("$at.$field: no column \"$it\"") }
        refs("params", a.params.orEmpty())
        a.filters.forEach { (param, expr) ->
            val parts = expr.trim().split(Regex("\\s+"))
            when {
                parts.size != 2 || parts[1] !in FILTER_OPS -> add("$at.filters.$param: $FILTER_FORM")
                parts[0] !in known -> add("$at.filters.$param: no column \"${parts[0]}\"")
            }
        }
        a.orderBy?.let { order ->
            val parts = order.trim().split(Regex("\\s+"))
            when {
                parts.size !in 1..2 || (parts.size == 2 && parts[1] !in setOf("asc", "desc")) -> add("$at.orderBy: expected \"<column> [asc|desc]\"")
                parts[0] !in known -> add("$at.orderBy: no column \"${parts[0]}\"")
            }
        }
        refs("groupBy", a.groupBy)
        refs("sum", a.sum)
        refs("avg", a.avg)
        refs("min", a.min)
        refs("max", a.max)
    }

    /** Null when [name] is a write action, otherwise explains why not. */
    private fun writeActionIssue(m: MiniAppManifest, name: String): String? {
        val target = m.actions[name] ?: return "no action \"$name\""
        return if (target.kind in WRITE_KINDS) null else "not a write action"
    }

    private fun MutableList<String>.checkFeed(m: MiniAppManifest, f: FeedDecl) {
        val at = "feeds.${f.id}"
        if (!NAME.matches(f.id)) add("$at.id: bad name")
        val on = f.on
        val kinds = listOfNotNull(on.schedule?.let { "schedule" }, on.webCheck?.let { "webCheck" }, on.notification?.let { "notification" })
        if (kinds.size != 1) add("$at.on: needs exactly one of schedule, webCheck, notification")
        on.schedule?.let { s ->
            val p = "$at.on.schedule"
            if (s.everyMinutes == null && s.dailyAt.isEmpty()) add("$p: needs everyMinutes or dailyAt")
            if (s.everyMinutes != null && s.everyMinutes < MIN_EVERY_MINUTES) add("$p.everyMinutes: must be at least $MIN_EVERY_MINUTES")
            s.dailyAt.filter { !HH_MM.matches(it) }.forEach { add("$p.dailyAt: \"$it\" is not HH:mm") }
            s.weekdays.filter { it !in 1..7 }.forEach { add("$p.weekdays: $it is not 1..7") }
        }
        on.webCheck?.let { w ->
            if (w.everyMinutes < MIN_EVERY_MINUTES) add("$at.on.webCheck.everyMinutes: must be at least $MIN_EVERY_MINUTES")
        }
        on.notification?.let { n ->
            try { Regex(n.match) } catch (_: PatternSyntaxException) { add("$at.on.notification.match: bad regex") }
        }
        // Schedules and web conditions are fetched by an unattended Run, so it must be told what to do
        kinds.filter { it != "notification" }.forEach { if (f.goal.isNullOrBlank()) add("$at.goal: required for $it") }
        val issue = writeActionIssue(m, f.then)
        if (issue != null) add("$at.then: $issue")
        else m.actions.getValue(f.then).let { then ->
            val groups = on.notification?.let { Feeds.groupNames(it.match).toSet() }
            val accepted = if (groups != null) Feeds.acceptedColumns(then, m).toSet() else emptySet()
            then.table?.let { m.tables[it] }?.let { table ->
                f.fill.forEach { (key, value) ->
                    val keyIssue = fillIssue(f.then, then, table, key)
                    if (keyIssue != null) {
                        add("$at.fill: $keyIssue")
                    } else if (groups != null && key !in groups && !(f.ai && key in accepted && !Feeds.present(value))) {
                        // Only check values no other source can cover; whether a named group took part in a match is left to the actual notification
                        fillValueIssue(table, key, value)?.let { add("$at.fill: $it") }
                    }
                }
            }
            if (groups != null) requiredParamIssues(m, f, then, accepted, groups).forEach { add("$at.fill: $it") }
        }
        if (f.ai && "ai" !in m.uses) add("$at.ai: needs uses \"ai\"")
    }

    /**
     * When a notification feed [f] hits, its parameters have only three sources, consistent with [Feeds.matchNotice] and [Feeds.fillExtracted]: what fill writes;
     * what a regex named group captures that is a column the then action accepts; and, when ai is on, what the lightweight model fills in that is a column the action accepts. For a required parameter of the then action ([Feeds.requiredParams]:
     * insert's required columns without defaults, update's and delete's `_id`) with no source at all, every hit would fail to write and leave no trace, so it is pointed out at save time.
     * Schedules and web conditions are handled by Shiina itself, which supplies its own parameters and does not go through here.
     */
    private fun requiredParamIssues(
        m: MiniAppManifest, f: FeedDecl, then: ActionDecl, accepted: Set<String>, groups: Set<String>,
    ): List<String> {
        // When insert's required columns are not accepted by the action itself, no parameter arriving at the action can write them; already reported at actions.*.params, not repeated here
        return Feeds.requiredParams(then, m)
            .filter { p -> p !in f.fill && (if (p in accepted) p !in groups && !f.ai else then.kind != ActionKind.insert) }
            .map { p ->
                // The row an update or delete points at can only come from fill fixed in advance: do not fabricate an _id by referencing around; to record one entry per notification, hook up insert instead
                if (p == "_id") "${then.kind} action \"${f.then}\" needs \"_id\" in fill: a notification can only " +
                    "${then.kind} one fixed row; to record each notification, use an insert action"
                else "required param \"$p\" of ${f.then} has no source: put it in fill, " +
                    "capture it with a named group (?<$p>…) in match, or set \"ai\": true"
            }
    }

    /**
     * Whether fill's key [key] would be rejected when given to write action [then] (named [name]), consistent with how the action engine accepts parameters:
     * _id is accepted only by update and delete; other internal columns are filled by the engine; everything else must be a column the action accepts (insert and update use params, unwritten meaning all of the table's columns; delete accepts no columns). Null means it is fine.
     */
    private fun fillIssue(name: String, then: ActionDecl, table: TableDecl, key: String): String? = when {
        key == "_id" && then.kind != ActionKind.insert -> null
        key in INTERNAL_COLUMNS -> "\"$key\" is filled in automatically"
        key !in table.columns -> "no column \"$key\""
        then.kind == ActionKind.delete || key !in (then.params ?: table.columns.keys) -> "\"$key\" is not a param of $name"
        else -> null
    }

    /** Reuses write-time column value conversion. Validation only checks convertibility; "now" and "today" still take the actual write time. */
    private fun fillValueIssue(table: TableDecl, key: String, value: JsonElement): String? {
        if (key == "_id") {
            // The row-number parameter of update/delete differs from an ordinary ref column: only JSON integers are accepted
            val id = (value as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toLongOrNull()
            return if (id == null) "_id: expected an integer row id" else null
        }
        val column = table.columns.getValue(key)
        return try {
            Values.toDb(key, column, value, 0L, ZoneOffset.UTC).exceptionOrNull()?.let { it.message ?: "$key: bad value" }
        } catch (_: ArithmeticException) {
            // Extreme times or amounts may overflow when converted to the stored unit
            "$key: bad value"
        }
    }
}
