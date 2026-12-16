package com.example.shiina.core.cap.web

import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.argStr
import com.example.shiina.core.tool.failCode
import com.example.shiina.core.tool.ok
import com.example.shiina.core.tool.str
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Why the kept page closed; [wire] is recorded in the conversation. Expired, system-reclaimed under memory pressure, renderer crash, user-closed, replaced by another kept page, or Shiina exited.
 */
enum class KeptPageClose(val wire: String) {
    Expired("expired"), Memory("memory"), Crashed("crashed"), User("user"), Replaced("replaced"), AppExit("app_exit");

    companion object {
        fun of(wire: String?): KeptPageClose? = entries.firstOrNull { it.wire == wire }
    }
}

/** A page kept past task end stays at most a few hours (auto-closes then). */
const val KEEP_OPEN_HOURS = 2

/**
 * At task end all of this task's pages close by default; to keep the current page running after the answer (keep playing, wait, let it finish), use this to keep it.
 * Records only "keep at end" and changes nothing now; one page kept globally, keeping a new one closes the old; undo with keep=false.
 */
internal object KeepOpen : WebTool {
    override val verb = Verb.KeepOpen
    override val label = "Keep web page open"
    override val risk = Risk.Write
    override val logged = true
    override val def = ToolDef("web_keep_open",
        Prompts.tool("web_keep_open", "hours" to KEEP_OPEN_HOURS),
        mapOf(
            "reason" to str("Why this page must keep running after the task, in a few words (e.g. the user wants the video to keep playing)."),
            "keep" to buildJsonObject { put("type", "boolean"); put("description", "false takes back an earlier keep in this task (default true).") },
        ), listOf("reason"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val reason = a.str("reason", max = 200)!!.trim()
        val keep = a.bool("keep", true)
        val r = try { ctx.web!!.keepOpen(keep, reason) } catch (e: WebTabCrashed) { return failCode("tab_crashed") }
            catch (e: WebTabIsUsers) { return failCode("users_page") }
            catch (e: UnsupportedOperationException) { return failCode("keep_open_unavailable") }
            ?: return failCode("no_tab_open")
        return ok {
            put("keep", r.keep)
            r.tabId?.let { put("tabId", it) }
            r.host?.let { put("site", it) }
            r.title?.let { put("title", it) }
            if (r.keep) {
                put("hours", r.hours)
                r.replaces?.let { put("replaces", it) }
                put("hint", if (r.replaces != null) Feedback.format("keep_open.replaces", "site" to r.replaces, "hours" to r.hours.toString())
                    else Feedback.format("keep_open.kept", "hours" to r.hours.toString()))
            } else put("hint", Feedback["keep_open.taken_back"])
        }
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) = o.argStr("reason")
}
