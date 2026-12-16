package com.example.shiina.core.capability

import com.example.shiina.core.screen.uistate.ScreenFamily
import com.example.shiina.core.screen.uistate.Surface
import com.example.shiina.core.safety.guard.OffScreenGuard
import com.example.shiina.core.learn.knowledge.BundledScripts
import com.example.shiina.core.screen.observation.Look
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import kotlinx.serialization.json.JsonObject

/** Whether this capability can be used right now. */
sealed interface CapabilityStatus {
    data object Available : CapabilityStatus
    /** Usable, but something is still missing (runtime being prepared, some features absent). */
    data class Degraded(val reason: String) : CapabilityStatus
    data class Unavailable(val reason: String) : CapabilityStatus
}

/**
 * What each section group sees when assembling the system prompt: the tool names and switches sent to the model for this task;
 * [screens] is how many kinds of screens appear among the tools sent to the model for this task (phone, web, ...; a collapsed capability that only exposed an entry tool still counts).
 */
class PromptEnv(
    val offered: Set<String>, val inlineScreen: Boolean, val screens: Int = 1,
    /** Capabilities expanded (including uncollapsed ones); null means all expanded. A collapsed capability gets no section of its own. */
    val open: Set<String>? = null,
    /** The screens among [screens] that are expanded. */
    val openScreens: Int = screens,
) {
    /** Capability [id] is expanded (or uncollapsed). */
    fun isOpen(id: String): Boolean = open == null || id in open

    /**
     * A line inside a section that holds only when certain tools are present starts with `<!-- needs: tool name, ... -->`: the line is kept (marker removed)
     * only when all those tools are in this task's tool list; otherwise the whole line is dropped. Unmarked lines pass through unchanged.
     */
    fun gate(text: String): String = text.lines().mapNotNull { line ->
        val m = NEEDS.find(line) ?: return@mapNotNull line
        val tools = m.groupValues[2].split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (tools.all { it in offered }) m.groupValues[1] + m.groupValues[3] else null
    }.joinToString("\n")

    private companion object {
        val NEEDS = Regex("^(\\s*)<!-- needs: ([a-z0-9_, ]+) -->\\s?(.*)$")
    }
}

/** One group of sections in the system prompt; each capability supplies one group, and the core has its own. */
internal fun interface PromptSections {
    fun sections(env: PromptEnv): List<String>
}

/**
 * A capability (phone, web, sandbox, ...): its own tools, its system-prompt sections, screens and guards.
 * The core knows capabilities only through this interface; one instance per task, ports supplied at construction.
 */
internal interface Capability : PromptSections {
    val id: String

    fun status(): CapabilityStatus

    /** Expand this tool group only when used (see [com.example.shiina.core.tool.ToolGroups]): only entry tools at the start; uncollapsed capabilities are always fully present. */
    val folds: Boolean get() = false

    /** When port availability varies with external choices, re-check the catalogue and execution on every call; ordinary capabilities still freeze the opening catalogue. */
    val dynamicAvailability: Boolean get() = false

    /** Expand this group from the start for this task ([task]) when it is certainly needed; not expanded by default. */
    fun preload(task: String): Boolean = false

    /** The user's own words ([text]) with material specific to this capability removed (such as a browser page description); returned unchanged when there is no such material. */
    fun userWords(text: String): String = text

    /** Every tool this capability may provide; whether each may be used in this task is judged by the tool itself from context. */
    fun tools(): List<AgentTool>

    /** A capability with screens gives the shape of its set of screen tools (even when no port is connected). */
    val family: ScreenFamily? get() = null

    /** The screen with a port connected; null when there is none. This capability's screen tools act only on it. */
    val surface: Surface? get() = null

    /** Provided when skill scripts can be run. */
    val scripts: BundledScripts? get() = null

    /** This task starts: put the ports and state the tools need into the tool context. */
    fun onTaskStart(ctx: ToolContext) {}

    /** This task ends (finished, failed or cancelled all count): release things started during the task (background commands, etc.). */
    fun onTaskEnd(ctx: ToolContext) {}

    /** The user answered during the task (answered a follow-up question, handed back control). */
    fun onUserAnswered(ctx: ToolContext) {}

    /**
     * An outward action (send, submit; see [com.example.shiina.core.action.OutwardPacing]) is about to happen on this capability's screen; [site] is the site or app it is on.
     * [onOutwardEnd] ([done]: whether it succeeded) always follows when it completes.
     */
    fun onOutwardStart(ctx: ToolContext, site: String) {}

    fun onOutwardEnd(ctx: ToolContext, site: String, done: Boolean) {}

    /**
     * A screen-changing action ([verb]) is about to happen on this capability's screen: pause first at this capability's pace (see [com.example.shiina.core.action.ActionExecutor],
     * every step, single or in a batch, goes through here). [outward]: this step is an outward action (send, submit). No pause by default.
     */
    suspend fun beforeWrite(ctx: ToolContext, verb: Verb?, outward: Boolean): Paced = Paced.NONE

    /** That action has completed ([result] is its result); not called when [beforeWrite] pauses and skips it. */
    fun afterWrite(ctx: ToolContext, verb: Verb?, result: JsonObject) {}

    /** Guard for tools that do not touch the screen, one per task; null when there is none. */
    fun guard(): OffScreenGuard? = null

    /**
     * Look once more at what this capability looks like now before checking (nothing the model holds is changed); with [withImage], include the same frame. Null when there is nothing to look at.
     */
    suspend fun freshLook(ctx: ToolContext, withImage: Boolean): Look? = null
}

/**
 * Result of pausing at the capability's pace before a screen-changing action: paused [waitMs] (counted in this call's wait), idle-scrolled [idleScrolls] times during the pause (record only);
 * when [stop] is non-null the action is not performed and this is the call's result (screen-count cap reached, user interrupted during the pause).
 */
internal class Paced(val waitMs: Long = 0, val idleScrolls: Int = 0, val stop: ToolExecution? = null) {
    companion object {
        val NONE = Paced()
    }
}

/** Key for things a capability puts into the tool context; the core does not know what is inside. */
class CapabilityKey<T : Any>(val name: String)
