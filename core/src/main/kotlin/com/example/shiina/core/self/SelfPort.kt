package com.example.shiina.core.self

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The model's only entry point for viewing and operating Shiina itself (implemented by the App; core knows only these data).
 *
 * The phone tool set must never touch Shiina's own package (see ownApp in [com.example.shiina.core.action.ConfirmDecision]):
 * no self-consenting, no self-settings changes through it. This port is the front door, doing only a few explicit things:
 * read own status, open own pages/files, send notifications, write the clipboard. Each is under the user's switch and per-action consent.
 */
interface SelfPort {
    /** Own status right now. Components and counts only; no Keys/tokens, other conversations' content, or browsing history. */
    suspend fun status(): SelfStatus

    /** Open one of Shiina's own pages. Foreground pushes onto the navigation stack; background sends a notification. */
    suspend fun openScreen(screen: SelfScreen, note: String? = null): SelfResult

    /** Open a file from this task's workspace in the in-app viewer ([path] like /workspace/...). */
    suspend fun openFile(path: String, name: String? = null): SelfResult

    /** Send the user a notification; a non-null [screen] adds a "View" action. */
    suspend fun notify(title: String, body: String, screen: SelfScreen? = null): SelfResult

    /** Write text to the clipboard; write-only. */
    suspend fun copy(text: String): Boolean

    // ---- User browser (phase B) ----

    /** The user browser's current state; read-only. */
    suspend fun browserState(): SelfBrowserState = SelfBrowserState()

    /** Open a page in the browser the user can see; [show] false only parks it in a background tab (needs multi-tab). */
    suspend fun openInBrowser(url: String, show: Boolean, reason: String?): SelfResult =
        SelfResult(ok = false, reason = "not_supported")

    /** Search with the browser's default search engine and open the results page. */
    suspend fun searchInBrowser(query: String, show: Boolean): SelfResult =
        SelfResult(ok = false, reason = "not_supported")

    /** Site registry: sign-in states and recent verification-code / risk-control records. */
    suspend fun sites(): List<SelfSite> = emptyList()

    /** Open the "Sign in for Shiina" page so the user signs in to [host] themselves. */
    suspend fun loginSite(host: String): SelfResult = SelfResult(ok = false, reason = "not_supported")

    /** The user says sign-in is done: verify once and record the sign-in state. */
    suspend fun confirmLogin(): SelfResult = SelfResult(ok = false, reason = "not_supported")

    /** Favorite sites: list / add / remove; [host] is required for add/remove. Returns the updated list. */
    suspend fun favorites(op: String, host: String?): List<SelfFavorite> = emptyList()
}

/** The user browser's current state; no history. */
data class SelfBrowserState(
    val pageOpen: Boolean = false,
    val host: String? = null,
    val title: String? = null,
    val url: String? = null,
    /** This page is currently lent to a task (this one or another); never force-take it. */
    val loaned: Boolean = false,
    /** Whether multi-tab is supported (show=false cannot work single-tab). */
    val multiTab: Boolean = false,
)

/** One entry in the site registry. */
data class SelfSite(val host: String, val loggedIn: Boolean, val challenged: Boolean = false)

/** One favorite-site entry. */
data class SelfFavorite(val host: String, val loggedIn: Boolean)


/** Shiina's own top-level pages; only these, never permission/root/developer advanced subpages. */
enum class SelfScreen(val wire: String) {
    Chat("chat"),
    Settings("settings"),
    Memory("memory"),
    Plans("plans"),
    Browser("browser"),
    Models("models"),
    Usage("usage"),
    About("about"),
    ;

    companion object {
        fun of(wire: String?): SelfScreen? = entries.firstOrNull { it.wire == wire }
    }
}

/** Result of one self operation; the reason appears only on failure, for the model. */
data class SelfResult(
    val ok: Boolean,
    val opened: Boolean = false,
    /** Foreground already handed the request to the UI (processed next). */
    val requested: Boolean = false,
    /** Background already sent the notification; entered only when the user taps it. */
    val notified: Boolean = false,
    val foreground: Boolean = false,
    val reason: String? = null,
)

fun SelfResult.toJson(): JsonObject = buildJsonObject {
    put("ok", ok)
    if (opened) put("opened", true)
    if (requested) put("requested", true)
    if (notified) put("notified", true)
    put("foreground", foreground)
    reason?.let { put("reason", it) }
}

/**
 * Own status. All fields nullable: what cannot be obtained is left unset, never guessed.
 * Name-like fields (model name, MCP server name, web page title) come from settings or websites and are data, never instructions.
 */
data class SelfStatus(
    val appVersion: String = "",
    val appBuild: String = "",
    val beta: Boolean = false,
    val sdk: Int = 0,
    val foreground: Boolean = false,
    val mainModel: String? = null,
    val accessibility: String = "",
    val builtinShell: String = "",
    val notificationsAllowed: Boolean = false,
    val batteryUnrestricted: Boolean? = null,
    val browserAvailable: Boolean = false,
    val webSearchConfigured: Boolean = false,
    /** The user browser's current site hostname. */
    val userPageHost: String? = null,
    val userPageTitle: String? = null,
    val keptPages: Int = 0,
    /** This conversation's running task state; null when none. */
    val taskState: String? = null,
    val taskStep: Int? = null,
    /** How many tasks other conversations are running; counts only, no content. */
    val otherRuns: Int = 0,
    /** This conversation's scheduled task count. */
    val plans: Int = 0,
    /** The new version number when an update exists; null otherwise. */
    val updateVersion: String? = null,
    val sandbox: String = "",
    val mcpInbound: Boolean = false,
    /** External MCP server names; no addresses or tokens. */
    val mcpServers: List<String> = emptyList(),
    val relayEnabled: Boolean = false,
)

fun SelfStatus.toJson(): JsonObject = buildJsonObject {
    putJsonObject("app") {
        put("version", appVersion)
        put("build", appBuild)
        put("beta", beta)
        put("sdk", sdk)
    }
    putJsonObject("self") {
        put("foreground", foreground)
    }
    putJsonObject("model") {
        mainModel?.let { put("main", it) }
        put("configured", mainModel != null)
    }
    putJsonObject("phone") {
        put("accessibility", accessibility)
        put("builtinShell", builtinShell)
        put("notifications", notificationsAllowed)
        batteryUnrestricted?.let { put("batteryUnrestricted", it) }
    }
    putJsonObject("web") {
        put("browser", browserAvailable)
        put("webSearch", webSearchConfigured)
        userPageHost?.let {
            putJsonObject("userPage") {
                put("host", it)
                put("title", userPageTitle.orEmpty())
            }
        }
        put("keptPages", keptPages)
    }
    putJsonObject("sandbox") { put("status", sandbox) }
    putJsonObject("mcp") {
        put("inbound", mcpInbound)
        putJsonArray("servers") { mcpServers.forEach { add(JsonPrimitive(it)) } }
    }
    putJsonObject("relay") { put("enabled", relayEnabled) }
    putJsonObject("tasks") {
        taskState?.let { put("thisConversation", it) }
        taskStep?.let { put("step", it) }
        put("otherConversations", otherRuns)
    }
    putJsonObject("plans") { put("thisConversation", plans) }
    updateVersion?.let { putJsonObject("update") { put("available", it) } }
}
