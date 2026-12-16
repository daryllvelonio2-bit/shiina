package com.example.shiina.core.general

import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ArgError
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.argStr
import com.example.shiina.core.tool.str
import kotlinx.serialization.json.JsonObject
import com.example.shiina.core.screen.uistate.focus

private const val SURFACE = "surface"

/**
 * General tools that say which screen they mean (confirm, takeover, report obstacle): when this task has more than one screen, an extra surface parameter appears,
 * and when omitted it is the screen of the most recent screen tool. The dispatcher records which screen is being operated on from it before the call; tools use the current screen as usual.
 */
internal interface SurfaceAware : AgentTool {
    override fun def(ctx: ToolContext): ToolDef {
        val ids = ctx.focus.surfaces.map { it.id }
        if (ids.size < 2) return def
        return ToolDef(def.name, def.description, def.props + (SURFACE to str(SURFACE_NOTE, ids)), def.required)
    }

    override fun aimAt(o: JsonObject): String? = o.argStr(SURFACE)

    /** When surface is given, verify it is one of this task's screens. */
    fun checkSurface(a: Args, ctx: ToolContext) {
        val id = a.str(SURFACE) ?: return
        if (ctx.focus[id] == null) throw ArgError(SURFACE, "must be one of ${ctx.focus.surfaces.joinToString("|") { it.id }}")
    }

    companion object {
        const val SURFACE_NOTE = "Which screen this is about. Default: the screen your latest screen tool acted on."
    }
}
