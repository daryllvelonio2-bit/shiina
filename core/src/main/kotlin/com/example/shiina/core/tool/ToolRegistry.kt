package com.example.shiina.core.tool

import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.prompt.Prompts

/**
 * This task's tools: [all] is every tool the capabilities and core may offer (in the order sent to the model), filtered by config to the ones
 * this task can call. Each call finds the tool by name and then runs it; the dispatcher does not know concrete tools. [groupOf] gives a tool's group (see [ToolGroups]; null means always there).
 */
internal class ToolRegistry(
    private val ctx: ToolContext,
    private val all: List<AgentTool>,
    private val groupOf: (AgentTool) -> String? = { null },
    private val dynamicCapabilities: Set<String> = emptySet(),
) {
    private val declared: Map<String, AgentTool> = all.associateBy { it.name }
    private fun dynamic(tool: AgentTool) = tool.capability in dynamicCapabilities
    private val tools: Map<String, AgentTool> = all.filter { !dynamic(it) && it.available(ctx) }.associateBy { it.name }

    init {
        check(declared.size == all.size) { "duplicate tool names" }
    }

    operator fun get(name: String): AgentTool? = declared[name]?.let { tool ->
        if (dynamic(tool)) tool.takeIf { it.available(ctx) } else tools[name]
    }

    /** Looks up a tool's declaration by name (risk, decision target, ...); tools this task does not offer are found too; null when unknown. */
    fun declared(name: String): AgentTool? = declared[name]

    private data class RegisteredSlot(val tool: AgentTool, val slot: ToolGroups.Slot)

    /**
     * Ordinary tools have their definitions frozen the first time the catalog is taken; dynamic capabilities freeze their immutable definition
     * text too but are filtered against the current ports every time. An entry's short description lives in prompts/entries/<tool name>.md, its arguments match the full text.
     */
    private val frozen: List<RegisteredSlot> by lazy {
        all.filter { dynamic(it) || tools.containsKey(it.name) }
            .filter { dynamic(it) || it.offered(ctx) }
            .map { t ->
                val d = t.def(ctx)
                RegisteredSlot(t, ToolGroups.Slot(
                    d.spec(),
                    t.entry?.let { ToolDef(d.name, Prompts.entry(d.name), d.props, d.required).spec() },
                    groupOf(t),
                ))
            }
    }

    private fun currentSlots(): List<ToolGroups.Slot> = frozen.filter { registered ->
        !dynamic(registered.tool) || registered.tool.available(ctx) && registered.tool.offered(ctx)
    }.map { it.slot }

    /** Every tool this task offers right now (every group opened, full text). */
    fun definitions(): List<ToolSpec> = currentSlots().map { it.full }

    /** Tools sent to the model right now: only the groups in [expanded] are opened (see [ToolGroups.layout]). */
    fun layered(expanded: Set<String>, extra: Map<String, List<ToolSpec>>): List<ToolSpec> =
        ToolGroups.layout(currentSlots(), expanded, extra)

    /** Whether group [group] has an entry tool offered to the model right now. */
    fun hasEntry(group: String): Boolean = currentSlots().any { it.group == group && it.entry != null }

    /** Names of the tools of group [group] offered to the model right now (in registration order). */
    fun members(group: String): List<String> = currentSlots().filter { it.group == group }.map { it.full.name }

    /** Tool names that can go into do_steps (names this task does not offer are listed too), in registration order. */
    fun batchable(): List<String> = declared.values.filter { it.batchable }.map { it.name }

    /** The names listed in the "unknown tool" message: the ones available right now (a group that does not touch the screen is left out unless the runtime is ready). */
    fun listedNames(): List<String> = all.filter { tool ->
        !tool.offScreen && if (dynamic(tool)) tool.available(ctx) else tools.containsKey(tool.name)
    }.map { it.name }
}
