package com.example.shiina.core.miniapp

import kotlinx.serialization.json.JsonObject
import java.io.File

/**
 * A miniapp in the opening index (design doc section 10.2): [tables] is each table's row count, [foreign] true means someone else wrote it (imported, from a directory).
 */
data class IndexApp(
    val id: String,
    val name: String,
    val forShiina: String,
    val tables: Map<String, Int>,
    val usedMs: Long,
    val updatedMs: Long,
    val foreign: Boolean,
)

/**
 * Things the port itself cannot do and the host (App) must do. Core knows only this interface; the App side implements it; tests use a fake.
 */
interface MiniAppHost {
    /** Whether this phone can run script actions (sandbox installed, arm64). */
    fun scriptsAvailable(): Boolean

    /** Dispatches [goal] to Shiina as a task with the user present; returns an "already dispatched" explanation. */
    suspend fun askShiina(appId: String, goal: String): String

    /** Calls the lightweight model once (the main model when none is configured); returns the model's raw text. */
    suspend fun ai(appId: String, prompt: String): String

    /**
     * How long [ai] may go with no progress at all (sending a request, receiving a reply, data arriving in the stream): the chosen model's per-request read timeout (which the user may raise for slow local inference)
     * plus [AI_QUIET_MARGIN_MS]. The port only cuts off calls that have been completely still; calls in motion (retries, key rotation, transfer within a group, streaming output) are not cut off, so anything that could finish before still finishes.
     * By default computed from the model's default request read timeout (120 seconds).
     */
    fun aiQuietMs(appId: String): Long = DEFAULT_AI_QUIET_MS

    companion object {
        const val AI_QUIET_MARGIN_MS = 30_000L
        const val DEFAULT_AI_QUIET_MS = 120_000L + AI_QUIET_MARGIN_MS
    }

    /** Runs [file] in this miniapp's sandbox workspace, [input] is the input JSON; returns all of standard output, failures throw. */
    suspend fun script(appId: String, file: File, input: String): String
}

/**
 * Calls initiated by a page through the bridge (design doc section 8.3). Page scripts call as they please: on open, in a loop, on a timer,
 * so work handed to the model is judged by the port from this entry alone: whether the user is truly present (section 6: ask_shiina is a dispatch made with "the user present").
 */
fun interface PageCaller {
    /**
     * The user really did just tap this page (native touch, key or accessibility clicks that page scripts cannot fabricate): when present, take this one and return true,
     * so the same tap admits a dispatch only once; otherwise return false.
     */
    fun takeTouch(): Boolean
}

/**
 * Every caller (model tools, the UI bridge, MCP, feeds) uses miniapps through here.
 * When the miniapp is not found: reads return null, actions return `Rejected("no_app", ...)`.
 */
interface MiniAppPort {
    /** All miniapps, one item each (opening index, lists). */
    fun list(): List<IndexApp>

    /** A miniapp's "card" ([MiniAppCard]); null when there is no such miniapp. */
    fun card(id: String): String?

    /** The full text of one file in the current version (app.json included); null when absent. */
    fun file(id: String, path: String): String?

    /**
     * Runs a declared query/aggregate action ([action]), or one read-only SQL statement ([sql]) -- exactly one of the two.
     * At most 50 rows when [forModel] is true, otherwise 1,000 rows; [ActionResult.Rows.total] is the row count without truncation.
     * With [sql], [params] may only be empty, or `{"args":[...]}` filling the SQL's `?` in order.
     */
    fun query(id: String, action: String?, sql: String?, params: JsonObject, forModel: Boolean): ActionResult

    /**
     * Runs a declared action; the source of a write is recorded as [source]. ask_shiina, ai and script are also handled here;
     * when [allowAsk] is false (the caller is Shiina itself) ask_shiina is rejected.
     * A non-null [page] means page-initiated (the UI bridge): ask_shiina requires the user to have just tapped the page (otherwise `needs_gesture`),
     * ai allows at most one run per miniapp at a time (otherwise `busy`). Other callers pass null.
     */
    suspend fun run(id: String, action: String, params: JsonObject, source: String, allowAsk: Boolean, page: PageCaller? = null): ActionResult

    /** Undoes one batch by undo number. */
    fun undo(id: String, batch: Long, source: String): ActionResult

    /**
     * The batch that inserted row [row] in [table] (the latest insert in the change log, inserts made by undo-restores included);
     * the UI's per-row "undo this entry" finds its undo number through this. Null when absent from the change log (cleared after 30 days, row brought by a migration) or when there is no such miniapp.
     */
    fun batchOf(id: String, table: String, row: Long): Long?

    /** Creates new or saves a new version (design doc section 11). */
    suspend fun save(req: SaveRequest): SaveOutcome

    /** The miniapp bound to this conversation; with several bound, the most recently created or most recently bound. */
    fun boundTo(conversationId: String): String?

    /** Improvement signals for this miniapp in one task (design doc section 11.5), given to whoever drafts suggestions. */
    fun signals(id: String, signals: Set<String>)
}
