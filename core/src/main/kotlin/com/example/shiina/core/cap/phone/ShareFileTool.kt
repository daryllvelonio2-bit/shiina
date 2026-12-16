package com.example.shiina.core.cap.phone

import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.screen.observation.Observation
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.action
import com.example.shiina.core.tool.ArgError
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.EvidenceLog
import com.example.shiina.core.tool.LinkPolicy
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.str
import com.example.shiina.core.workspace.SandboxPaths
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Share a workspace file to an app (ACTION_SEND + EXTRA_STREAM), opening its share page on Shiina's display:
 * open only, never send; the model completes recipient and "send" on that page with screen tools, and sending still passes the existing confirmation gates.
 * The audio, image, and video tools differ only in file kind, wording, and the one on-screen call.
 *
 * @param kind English kind word (audio / image / video), used in parameter text and errors
 * @param kindZh English kind word, used in observation text
 * @param pathExample Example path in the path parameter description
 */
internal abstract class ShareFileTool(
    toolName: String,
    private val kind: String,
    private val kindZh: String,
    pathExample: String,
) : PhoneTool {
    override val risk = Risk.Write
    override val showsScreenAfter = true
    override val logged = true
    override val def = ToolDef(toolName, Prompts.tool(toolName),
        mapOf(
            "package" to str("Exact package name of the app to share the $kind to, e.g. com.example.app."),
            "path" to str("Workspace $kind path, e.g. $pathExample."),
            "text" to str("Optional caption to share with the $kind, at most 2000 characters."),
        ),
        listOf("package", "path"))

    /** The step that actually opens the share page on screen. */
    protected abstract suspend fun share(ctx: ToolContext, packageName: String, path: String, text: String?): ActionResult

    override fun offered(ctx: ToolContext) = available(ctx)

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val p = a.str("package")!!
        if (!LinkPolicy.PACKAGE.matches(p)) throw ArgError("package", "must be an Android package name")
        val path = a.str("path", max = 500)!!.trim()
        val prefix = SandboxPaths.WORKSPACE + "/"
        if (!path.startsWith(prefix) || path.removePrefix(prefix).split('/').any { it.isEmpty() || it == "." || it == ".." }) {
            throw ArgError("path", "must be a workspace $kind path under $prefix")
        }
        val text = a.str("text", max = 2000)
        // App switched: an earlier refused payment declaration no longer applies.
        ctx.refusedPay = null
        val r = ctx.action(share(ctx, p, path, text))
        if (r.content["ok"] != JsonPrimitive(true)) return r
        ctx.appOpened = true
        return r
    }

    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext): String? =
        (o["package"] as? JsonPrimitive)?.content

    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        if (r.content["ok"] != JsonPrimitive(true)) return emptyList()
        return listOfNotNull((o["package"] as? JsonPrimitive)?.content?.let { p ->
            Observation(ObsKind.Fact, "$name opened the $p ${kindZh} share page (not sent yet)", source = PHONE)
        })
    }
}
