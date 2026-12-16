package com.example.shiina.core.self

import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.action.ActionRisk
import com.example.shiina.core.action.Risk as ApprovalRisk
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ArgError
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.Concurrency
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.argStr
import com.example.shiina.core.tool.bool
import com.example.shiina.core.tool.fail
import com.example.shiina.core.tool.ok
import com.example.shiina.core.tool.str
import com.example.shiina.core.workspace.SandboxPaths
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Self tools: read own status, open own pages/files, send notifications, write the clipboard.
 *
 * These tools never touch the screen (offScreen) and skip the phone/web screen gates; they are only for on-phone, user-present UI main tasks,
 * and sensitive actions must still ask the user per-action in execute via [com.example.shiina.core.tool.AskPort].
 * Phone tools still must never touch Shiina's own package (see ConfirmDecision.ownApp); this is not a bypass around it, but a separate front door.
 */
internal interface SelfTool : AgentTool {
    override val offScreen: Boolean get() = true
    override fun available(ctx: ToolContext) = ctx.config.self != null
}

private fun port(ctx: ToolContext): SelfPort =
    ctx.config.self ?: error("self tools are only offered to UI tasks")

private fun operate(ctx: ToolContext): SelfPort =
    ctx.config.selfOperate ?: error("self tools are only offered to UI tasks")

/** Read-only: own status. */
internal object ShiinaStatus : SelfTool {
    override val verb = Verb.SelfStatus
    override val label = "View own status"
    override val risk = Risk.Read
    /** Read-only, screen-free; goes the read-only call path, never the write entry. */
    override val offScreen = false
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("shiina_status", Prompts.tool("shiina_status"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val status = port(ctx).status()
        return ok { put("status", status.toJson()) }
    }
}

/** Open one of Shiina's own pages; changes only the page in front of the user, no settings. */
internal object ShiinaOpenScreen : SelfTool {
    override val verb = Verb.SelfOpenScreen
    override val label = "Open Shiina page"
    override val risk = Risk.Write
    override val def = ToolDef(
        "shiina_open_screen",
        Prompts.tool("shiina_open_screen"),
        mapOf(
            "screen" to str("Which Shiina screen to open.", SelfScreen.entries.map { it.wire }),
            "note" to str("Optional short reason shown to the user, in the user's language."),
        ),
        listOf("screen"),
    )

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val wire = a.str("screen")!!
        val screen = SelfScreen.of(wire) ?: throw ArgError("screen", "must be one of ${SelfScreen.entries.joinToString("|") { it.wire }}")
        val note = a.str("note", max = 200)
        return ToolExecution(operate(ctx).openScreen(screen, note).toJson())
    }
}

/** Open a workspace file in the in-app viewer. */
internal object ShiinaOpenFile : SelfTool {
    override val verb = Verb.SelfOpenFile
    override val label = "Open file"
    override val risk = Risk.Write
    override val def = ToolDef(
        "shiina_open_file",
        Prompts.tool("shiina_open_file"),
        mapOf(
            "path" to str("Sandbox path of a file under /workspace, e.g. /workspace/out/report.pdf."),
            "name" to str("Optional display name; defaults to the file name."),
        ),
        listOf("path"),
    )

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val path = a.str("path", max = 1000)!!
        if (!path.startsWith(SandboxPaths.WORKSPACE + "/") || path.split('/').any { it == ".." }) {
            return fail("invalid_path", "path must be a file under ${SandboxPaths.WORKSPACE}/")
        }
        val name = a.str("name", max = 200)
        return ToolExecution(operate(ctx).openFile(path, name).toJson())
    }
}

/** Send the user a notification; at most 3 per task. */
internal object ShiinaNotify : SelfTool {
    override val verb = Verb.SelfNotify
    override val label = "Send notification"
    override val risk = Risk.Write
    override val def = ToolDef(
        "shiina_notify",
        Prompts.tool("shiina_notify"),
        mapOf(
            "title" to str("Short notification title, in the user's language."),
            "body" to str("What happened, in one or two sentences, in the user's language."),
            "screen" to str("Optional Shiina screen to open from the notification.", SelfScreen.entries.map { it.wire }),
        ),
        listOf("title", "body"),
    )

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        if (ctx.selfNotifies >= MAX_NOTIFY) return fail("rate_limited", "At most $MAX_NOTIFY notifications per task.")
        val title = a.str("title", max = 120)!!
        val body = a.str("body", max = 500)!!
        val screen = a.str("screen")?.let { wire ->
            SelfScreen.of(wire) ?: throw ArgError("screen", "must be one of ${SelfScreen.entries.joinToString("|") { it.wire }}")
        }
        val result = operate(ctx).notify(title, body, screen)
        if (result.notified) ctx.selfNotifies++
        return ToolExecution(result.toJson())
    }

    private const val MAX_NOTIFY = 3
}

/** Write the clipboard; never read it. */
internal object ShiinaCopy : SelfTool {
    override val verb = Verb.SelfCopy
    override val label = "Copy text"
    override val risk = Risk.Write
    override val def = ToolDef(
        "shiina_copy",
        Prompts.tool("shiina_copy"),
        mapOf("text" to str("The text to put on the clipboard.")),
        listOf("text"),
    )

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val text = a.str("text", max = 4000)!!
        if (!operate(ctx).copy(text)) return fail("copy_failed", "The clipboard is not available.")
        return ok { put("copied", text.length) }
    }
}

/** Open a page in the browser the user can see; only with the user's per-action approval. */
internal object ShiinaOpenInBrowser : SelfTool {
    override val verb = Verb.SelfOpenBrowser
    override val label = "Open in browser"
    override val risk = Risk.External
    override val approvalRisk = ApprovalRisk(ActionRisk.External)
    override val logged = true
    override val def = ToolDef(
        "shiina_open_in_browser",
        Prompts.tool("shiina_open_in_browser"),
        mapOf(
            "url" to str("http/https URL to open in the user's browser."),
            "show" to bool("Switch to the page now (default true). Background tabs need multi-tab support."),
        ),
        listOf("url"),
    )

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val url = a.str("url", max = SelfUrlPolicy.MAX_URL)!!.trim()
        SelfUrlPolicy.check(url)?.let { return fail("invalid_url", it) }
        val show = a.bool("show", true)
        val port = operate(ctx)
        val state = port.browserState()
        if (state.loaned) return fail("page_in_use", "That page is borrowed by a task right now; do not take it over.")
        if (!show && !state.multiTab) return fail("not_supported", "Background tabs need multi-tab; open the page in the browser instead.")
        return ToolExecution(port.openInBrowser(url, show, a.str("reason", max = 200)).toJson())
    }

    override fun logTarget(o: kotlinx.serialization.json.JsonObject, r: ToolExecution, ctx: ToolContext): String? =
        o.argStr("url")?.let(SelfUrlPolicy::host) ?: o.argStr("url")
}

/** Search with the browser's default search engine and open the results page. */
internal object ShiinaSearchInBrowser : SelfTool {
    override val verb = Verb.SelfSearch
    override val label = "Search in browser"
    override val risk = Risk.External
    override val approvalRisk = ApprovalRisk(ActionRisk.External)
    override val logged = true
    override val def = ToolDef(
        "shiina_search_in_browser",
        Prompts.tool("shiina_search_in_browser"),
        mapOf(
            "query" to str("What to search for, 1-200 characters."),
            "show" to bool("Switch to the results now (default true)."),
        ),
        listOf("query"),
    )

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val query = a.str("query", max = 200)!!.trim()
        if (query.isEmpty()) return fail("invalid_query", "query must not be blank")
        val show = a.bool("show", true)
        val port = operate(ctx)
        val state = port.browserState()
        if (state.loaned) return fail("page_in_use", "That page is borrowed by a task right now; do not take it over.")
        if (!show && !state.multiTab) return fail("not_supported", "Background tabs need multi-tab; open the results in the browser instead.")
        return ToolExecution(port.searchInBrowser(query, show).toJson())
    }

    override fun logTarget(o: kotlinx.serialization.json.JsonObject, r: ToolExecution, ctx: ToolContext): String? = o.argStr("query")
}

/** Site registry: which sites are signed in, which recently hit verification codes / risk control. Read-only. */
internal object ShiinaSites : SelfTool {
    override val verb = Verb.SelfSites
    override val label = "View site sign-ins"
    override val risk = Risk.Read
    /** Goes the read-only call path; screen-free. */
    override val offScreen = false
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("shiina_sites", Prompts.tool("shiina_sites"))

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val sites = operate(ctx).sites()
        return ok {
            putJsonArray("sites") {
                sites.forEach { s ->
                    addJsonObject {
                        put("host", s.host)
                        put("loggedIn", s.loggedIn)
                        if (s.challenged) put("challenged", true)
                    }
                }
            }
        }
    }
}

/** The user browser's current page; read-only. */
internal object ShiinaUserPage : SelfTool {
    override val verb = Verb.SelfUserPage
    override val label = "View page being viewed"
    override val risk = Risk.Read
    override val offScreen = false
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("shiina_user_page", Prompts.tool("shiina_user_page"))

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val state = operate(ctx).browserState()
        return ok {
            put("pageOpen", state.pageOpen)
            state.host?.let { put("host", it) }
            state.title?.let { put("title", it) }
            state.url?.let { put("url", it) }
            put("loaned", state.loaned)
            put("multiTab", state.multiTab)
        }
    }
}

/** Open the "Sign in for Shiina" page so the user signs in themselves. */
internal object ShiinaLoginSite : SelfTool {
    override val verb = Verb.SelfLogin
    override val label = "Please sign in to the site"
    override val risk = Risk.External
    override val approvalRisk = ApprovalRisk(ActionRisk.External)
    override val logged = true
    override val def = ToolDef(
        "shiina_login_site",
        Prompts.tool("shiina_login_site"),
        mapOf("host" to str("Site host to sign in to, e.g. example.com.")),
        listOf("host"),
    )

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val raw = a.str("host", max = 300)!!.trim()
        val host = SelfUrlPolicy.hostOf(raw) ?: return fail("invalid_host", "host must be a site host such as example.com")
        val port = operate(ctx)
        val state = port.browserState()
        if (state.loaned) return fail("page_in_use", "That page is borrowed by a task right now; do not take it over.")
        return ToolExecution(port.loginSite(host).toJson())
    }

    override fun logTarget(o: kotlinx.serialization.json.JsonObject, r: ToolExecution, ctx: ToolContext): String? = o.argStr("host")
}

/** The user says sign-in is done: verify once and record the sign-in state. */
internal object ShiinaConfirmLogin : SelfTool {
    override val verb = Verb.SelfConfirmLogin
    override val label = "Verify sign-in"
    override val risk = Risk.Write
    override val logged = true
    override val def = ToolDef("shiina_confirm_login", Prompts.tool("shiina_confirm_login"))

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution =
        ToolExecution(operate(ctx).confirmLogin().toJson())
}

/** Favorite sites: list / add / remove; changes are reversible, no per-action consent needed. */
internal object ShiinaFavorites : SelfTool {
    override val verb = Verb.SelfFavorites
    override val label = "Favorite sites"
    override val risk = Risk.Write
    override val logged = true
    override val def = ToolDef(
        "shiina_favorites",
        Prompts.tool("shiina_favorites"),
        mapOf(
            "op" to str("list (default), add, or remove.", listOf("list", "add", "remove")),
            "host" to str("Site host for add/remove, e.g. example.com."),
        ),
    )

    override fun available(ctx: ToolContext) = ctx.config.selfOperate != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val op = a.str("op") ?: "list"
        if (op !in setOf("list", "add", "remove")) throw ArgError("op", "must be list, add or remove")
        val host = if (op == "list") null else {
            val raw = a.str("host", max = 300) ?: return fail("missing_host", "host is required for add and remove.")
            SelfUrlPolicy.hostOf(raw) ?: return fail("invalid_host", "host must be a site host such as example.com")
        }
        val list = operate(ctx).favorites(op, host)
        return ok {
            putJsonArray("favorites") {
                list.forEach { f ->
                    addJsonObject {
                        put("host", f.host)
                        put("loggedIn", f.loggedIn)
                    }
                }
            }
        }
    }

    override fun logTarget(o: kotlinx.serialization.json.JsonObject, r: ToolExecution, ctx: ToolContext): String? =
        listOfNotNull(o.argStr("op"), o.argStr("host")).joinToString(" ").ifEmpty { null }
}


internal object SelfGroup {
    val tools: List<AgentTool> = listOf(
        ShiinaStatus, ShiinaOpenScreen, ShiinaOpenFile, ShiinaNotify, ShiinaCopy,
        ShiinaOpenInBrowser, ShiinaSearchInBrowser, ShiinaSites, ShiinaUserPage, ShiinaLoginSite, ShiinaConfirmLogin, ShiinaFavorites,
    )
}
