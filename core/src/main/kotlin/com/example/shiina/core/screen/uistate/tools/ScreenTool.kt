package com.example.shiina.core.screen.uistate.tools

import com.example.shiina.core.screen.uistate.ScreenFamily
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.screen.uistate.PressKeys
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.screen.uistate.sessions

/**
 * One tool in a screen-tool set: its name is `<screen>_<verb>`, acting only on the [family] screen (the dispatcher records which screen it is before calling).
 * Descriptions use the shared template prompts/tools/<verb>.md (when this screen has its own, <screen>_<verb>.md), with tools named in the template replaced by this set's names.
 */
internal abstract class ScreenTool(val family: ScreenFamily, val base: String) : AgentTool {
    final override val name: String = family.tool(base)
    override val capability: String get() = family.id
    /** Text results in the phone set may be called from the sandbox; image-seeing ones (image results, needing a vision model) are not opened up. */
    override val sandboxCallable: Boolean get() = family.sandboxCallable && verb !in IMAGE_VERBS
    override val promptFile: String get() = if (base in family.ownPrompts) name else base

    /** Provided only when this screen has a port connected; [usable] is each tool's additional condition. */
    final override fun available(ctx: ToolContext): Boolean = family.id in ctx.sessions && usable(ctx)

    protected open fun usable(ctx: ToolContext): Boolean = true

    /** The full description: {{verb}} in the template becomes this set's tool names, {{keys}} are the keys this screen can press. */
    protected fun describe(vararg vars: Pair<String, Any?>): String =
        Prompts.tool(promptFile, *(MIRRORED.map { it to family.tool(it) } + ("keys" to keyNames(family)) + vars).toTypedArray())

    override fun toString() = name

    companion object {
        private val IMAGE_VERBS = setOf(Verb.Screenshot, Verb.Describe, Verb.FindVisually)

        /** Verbs every screen has, in the order sent to the model. */
        val MIRRORED = listOf(
            "observe", "list_elements", "screenshot", "describe", "find_visually",
            "tap", "scroll", "swipe", "type_text", "clear_text", "back", "press_key", "diagnose",
        )

        /** Key names press_key can press on one screen. */
        fun keyNames(f: ScreenFamily): String =
            PressKeys.BY_NAME.filterValues { f.keys == null || it in f.keys }.keys.joinToString()

        /** One screen's set of screen tools, in [MIRRORED] order. */
        fun of(f: ScreenFamily): List<AgentTool> = listOf(
            Observe(f), ListElements(f), Screenshot(f), Describe(f), FindVisually(f),
            Tap(f), Scroll(f), Swipe(f), TypeText(f), ClearText(f), Back(f), PressKey(f), Diagnose(f),
        ).also { tools -> check(tools.map { it.base } == MIRRORED) }
    }
}
