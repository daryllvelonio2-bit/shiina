package com.example.shiina.core.miniapp

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** The Json used to read and write app.json: unknown keys error directly (a mistyped manifest key should be caught early), defaults are not written out. */
val MiniAppJson = Json { ignoreUnknownKeys = false; encodeDefaults = false }

/** Extra capabilities declarable in uses: ai calls the lightweight model, net lets pages go online, task dispatches Shiina, script is script actions. */
val KNOWN_USES = setOf("ai", "net", "task", "script")

/** A miniapp's manifest app.json (design doc section 6.2). Legality is judged by [ManifestCheck]; parsing only checks shape. */
@Serializable
data class MiniAppManifest(
    val schema: Int = 1,
    val name: String,
    val description: String = "",
    /** "When to use it, how to use it" for Shiina, entering the opening index. */
    val forShiina: String = "",
    val tables: Map<String, TableDecl> = emptyMap(),
    val actions: Map<String, ActionDecl> = emptyMap(),
    val feeds: List<FeedDecl> = emptyList(),
    val uses: Set<String> = emptySet(),
    /** UI entry point, relative to the version directory. */
    val ui: String = "ui/index.html",
    /** The referenced component library version. */
    val lib: Int = 1,
)

@Serializable
data class TableDecl(val columns: Map<String, ColumnDecl>)

@Serializable
data class ColumnDecl(
    val type: ColType,
    val required: Boolean = false,
    /** Default value; time columns may write "now" or "today", date columns may write "today" (varies with the write moment; see [Values.defaultDependsOnNow]). */
    val default: JsonElement? = null,
    /** The values an enum column may take. */
    val values: List<String> = emptyList(),
    /** The table of this same miniapp a ref column points to. */
    val ref: String? = null,
)

/** Column types (design doc section 6.3): money stores integer cents, time stores milliseconds, date stores yyyy-MM-dd, file stores a relative path under data/files/. */
@Serializable
enum class ColType { text, number, money, bool, time, date, `enum`, ref, json, file }

/** Action kinds (design doc section 7.1); the first three are write actions. */
@Serializable
enum class ActionKind { insert, update, delete, query, aggregate, ask_shiina, ai, script }

@Serializable
data class ActionDecl(
    val title: String,
    val kind: ActionKind,
    val table: String? = null,
    /** Which columns are accepted as parameters; unwritten, insert accepts all of the table's columns. */
    val params: List<String>? = null,
    /** Parameter name -> "<column> <comparator>", for example "from": "at >=". */
    val filters: Map<String, String> = emptyMap(),
    /** "<column>" or "<column> asc|desc". */
    val orderBy: String? = null,
    val limit: Int? = null,
    val groupBy: List<String> = emptyList(),
    val count: Boolean = false,
    val sum: List<String> = emptyList(),
    val avg: List<String> = emptyList(),
    val min: List<String> = emptyList(),
    val max: List<String> = emptyList(),
    /** The goal template ask_shiina dispatches to Shiina. */
    val goal: String? = null,
    /** The prompt template of an ai action. */
    val prompt: String? = null,
    /** Which write action an ai action's output is given to. */
    val then: String? = null,
    /** A script action's script, relative to the version directory. */
    val file: String? = null,
    /** Read-only queries run before a script action: name -> SQL. */
    val inputs: Map<String, String> = emptyMap(),
    /** Which write actions a script action may write through. */
    val writes: List<String> = emptyList(),
)

/** A feed (design doc section 9): when (on) + how to fetch (goal or notification regex) + through which write action to write (then). */
@Serializable
data class FeedDecl(
    val id: String,
    val title: String,
    val on: FeedOn,
    val then: String,
    /** The goal for the two unattended-Run kinds: schedules and web conditions. */
    val goal: String? = null,
    /** Parameters fixed into the write action. */
    val fill: Map<String, JsonElement> = emptyMap(),
    /** When a notification regex does not capture all parameters, extract again with the lightweight model. */
    val ai: Boolean = false,
)

/** Exactly one of the three trigger kinds is written. */
@Serializable
data class FeedOn(val schedule: ScheduleOn? = null, val webCheck: WebCheckOn? = null, val notification: NotificationOn? = null)

/** weekdays 1..7 are Monday through Sunday. */
@Serializable
data class ScheduleOn(val everyMinutes: Int? = null, val dailyAt: List<String> = emptyList(), val weekdays: List<Int> = emptyList())

@Serializable
data class WebCheckOn(val condition: String, val everyMinutes: Int)

/** apps is a binding item (cleared on export); match's named groups become write-action parameters directly. */
@Serializable
data class NotificationOn(val apps: List<String> = emptyList(), val match: String)

/** `{{parameter name}}` in an ask_shiina goal or an ai prompt (spaces allowed on both sides inside the braces). */
private val PLACEHOLDER = Regex("\\{\\{\\s*([^{}\\s]+)\\s*\\}\\}")

    /** Parameter names referenced in a template, in order of appearance, deduplicated. */
fun templateParams(template: String): List<String> = PLACEHOLDER.findAll(template).map { it.groupValues[1] }.distinct().toList()

/**
 * Fills a template by [values]: each `{{parameter name}}` is replaced once by its value (a `{{...}}` appearing in a value is not replaced again);
 * parameter names absent from [values] are left as-is; callers check completeness with [templateParams] first.
 */
fun fillTemplate(template: String, values: Map<String, String>): String =
    PLACEHOLDER.replace(template) { m -> values[m.groupValues[1]] ?: m.value }

/** Parses app.json; only the JSON shape is checked, content legality is [ManifestCheck.issues] separately. */
fun parseManifest(text: String): Result<MiniAppManifest> = runCatching { MiniAppJson.decodeFromString(MiniAppManifest.serializer(), text) }
