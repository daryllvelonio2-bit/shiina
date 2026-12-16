package com.example.shiina.core.cap.web

import com.example.shiina.core.learn.knowledge.SiteCommandFile
import com.example.shiina.core.net.UrlHost
import com.example.shiina.core.screen.observation.Untrusted
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.tool.ArgError
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.fail
import com.example.shiina.core.tool.failCode
import com.example.shiina.core.tool.int
import com.example.shiina.core.tool.ok
import com.example.shiina.core.tool.str
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.example.shiina.core.screen.uistate.lastSnapshot

private fun timeoutProp() = int("Time limit, 1000-$READ_SCRIPT_MAX_TIMEOUT_MS ms (default $READ_SCRIPT_DEFAULT_TIMEOUT_MS).", 1000, READ_SCRIPT_MAX_TIMEOUT_MS)

/** Read scripts (data-read scripts, site commands) run on the port; results come from the web page, wrapped untrusted when handed to the model, and also handed to checking as observations. */
private suspend fun readScript(ctx: ToolContext, code: String, args: JsonObject?, timeoutMs: Int, what: String): ToolExecution {
    val r = try {
        ctx.web!!.evaluate(code, timeoutMs.toLong(), args)
    } catch (e: WebTabCrashed) {
        return failCode("tab_crashed")
    } catch (e: WebTabHandedOver) {
        return failCode("handed_over")
    } catch (e: WebDialogOpen) {
        return failCode(DIALOG_OPEN)
    }
    val url = ctx.lastSnapshot?.web?.url
    return when (r) {
        is EvalJs.Failed -> fail(r.error, r.message)
        is EvalJs.Ok -> ok {
            put("result", Untrusted.wrap(r.json))
            put("truncated", r.truncated)
            if (r.fresh) put("state", "new")
        }.observing(webRead("$what(${url ?: "current web page"})\n${r.json}", url))
    }
}

/** Data-read script: runs read-only in the current page's reading world (real DOM, same-origin GET); to change the page use the action tools. */
internal object EvaluateJs : WebTool {
    override val verb = Verb.EvaluateJs
    override val label = "Read web page data"
    override val risk = Risk.Read
    override val def = ToolDef("web_evaluate_js",
        Prompts.tool("web_evaluate_js", "result_max" to EVAL_RESULT_MAX_CHARS, "default_seconds" to READ_SCRIPT_DEFAULT_TIMEOUT_MS / 1000),
        mapOf(
            "script" to str("JavaScript, 1-$EVAL_SCRIPT_MAX_CHARS characters: one expression (e.g. `document.title`), or the body of an async function that returns the result."),
            "timeoutMs" to timeoutProp(),
        ),
        listOf("script"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val script = a.str("script", max = EVAL_SCRIPT_MAX_CHARS)!!
        PageScriptProtocol.codeProblem(script)?.let { throw ArgError("script", it) }
        val timeout = a.int("timeoutMs", 1000, READ_SCRIPT_MAX_TIMEOUT_MS) ?: READ_SCRIPT_DEFAULT_TIMEOUT_MS
        return readScript(ctx, script, null, timeout, "Result of the web data script")
    }
}

/**
 * Site command: a `scripts/<name>.js` declared in the current site's knowledge, run read-only in the reading world, arguments validated as declared.
 * Only offered when built-in knowledge has site commands; only commands of the current page's own site are recognized.
 */
internal object RunSiteCommand : WebTool {
    override val verb = Verb.SiteCommand
    override val label = "Run site command"
    override val risk = Risk.Read
    override fun available(ctx: ToolContext) = ctx.web != null && ctx.config.skills?.hasSiteCommands() == true
    override val def = ToolDef("web_run_site_command",
        Prompts.tool("web_run_site_command", "result_max" to EVAL_RESULT_MAX_CHARS),
        mapOf(
            "name" to str("Command name, as listed for the current site."),
            "args" to buildJsonObject {
                put("type", "object"); put("description", "Arguments the command declares, name to value (omit when it takes none).")
            },
            "timeoutMs" to timeoutProp(),
        ),
        listOf("name"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val name = a.str("name", max = 40)!!.trim()
        val args = when (val v = a.o["args"]) {
            null, is JsonNull -> JsonObject(emptyMap())
            is JsonObject -> v
            else -> throw ArgError("args", "must be an object")
        }
        val timeout = a.int("timeoutMs", 1000, READ_SCRIPT_MAX_TIMEOUT_MS) ?: READ_SCRIPT_DEFAULT_TIMEOUT_MS
        val url = currentUrl(ctx) ?: return failCode("no_tab_open")
        val host = UrlHost.of(url) ?: return fail("unknown_command", "The current page ($url) is not on a site with commands.")
        val commands = ctx.config.skills?.siteCommands(host).orEmpty()
        val command = commands.firstOrNull { it.decl.name == name }
            ?: return fail("unknown_command",
                if (commands.isEmpty()) "$host has no site commands; read the page with web_read_page or web_evaluate_js."
                else "$host has no command '$name'. Its commands: ${commands.joinToString { it.decl.name }}.")
        SiteCommandFile.checkArgs(command.decl, args)?.let { throw ArgError("args", it) }
        return readScript(ctx, command.body, args, timeout, "Result of site command ${command.site}/${command.decl.name}")
    }

    /** Current tab's URL: by the tab list, falling back to the most recent screen read when unreadable. */
    private suspend fun currentUrl(ctx: ToolContext): String? {
        val tabs = try { ctx.web!!.tabs() } catch (e: CancellationException) { throw e } catch (e: Exception) { emptyList() }
        return tabs.firstOrNull { it.current }?.url?.takeIf { it.isNotBlank() } ?: ctx.lastSnapshot?.web?.url
    }
}
