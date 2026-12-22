package com.example.shiina.core.assembly

import com.example.shiina.core.capability.Capability
import com.example.shiina.core.agent.CoreSections
import com.example.shiina.core.general.GeneralGroup
import com.example.shiina.core.general.SurfaceAware
import com.example.shiina.core.run.GUEST_VERBS
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.run.Attendance
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.ToolConfig
import com.example.shiina.core.tool.ToolDispatcher
import com.example.shiina.core.tool.NoSurfaces
import com.example.shiina.core.screen.uistate.Interfaces

/** For each Run, a Provider opens its capabilities at startup; a Provider captures its own ports and resources and stays out of the core loop. */
internal interface CapabilityProvider {
    val id: String
    fun open(spec: RunSpec): Capability?
}

internal class RunAssembler(private val providers: List<CapabilityProvider>) {
    fun assemble(spec: RunSpec, config: ToolConfig, stableRefs: Boolean,
        formerPrefix: Map<String, String>, renamed: Map<String, String>,
        retired: Map<String, String>, moved: Map<String, List<String>>): ToolDispatcher {
        check(providers.map { it.id }.distinct().size == providers.size) { "duplicate capability provider ids" }
        val child = spec.provenance.origin == RunOrigin.Child
        val readOnly = spec.readOnly
        // Which capabilities a child task has is written into capabilities by SpawnAgent (it can operate like the parent task; side-by-side spawns get no phone screen)
        val capabilities = providers.filter { !spec.guest && (spec.capabilities == null || it.id in spec.capabilities) }
            .mapNotNull { it.open(spec) }
        // No capability in this run provides a screen (Shiina's Phase-1 text chat): drop the general
        // tools that read one, so they are neither offered nor able to fail for want of a screen.
        val hasSurfaces = capabilities.any { it.surface != null }
        val general = GeneralGroup.tools
            .filterNot { !hasSurfaces && (it.withScreens || it is SurfaceAware) }
            .filterNot { (spec.readOnly || child) && it.verb in setOf(Verb.MemoryEdit, Verb.MemorySave) }
            .filterNot { spec.provenance.attendance == Attendance.Unattended &&
            it.verb in setOf(Verb.AskUser, Verb.RequestConfirmation, Verb.HandToUser, Verb.ScheduleTask, Verb.ProfileEdit, Verb.SkillSave, Verb.SkillImport, Verb.MemoryEdit) }
            .filterNot { spec.provenance.origin == RunOrigin.Child && it.verb in setOf(Verb.SpawnAgent, Verb.MemorySave, Verb.MemoryEdit, Verb.ProfileEdit, Verb.ScheduleTask, Verb.SkillSave, Verb.SkillImport,
                Verb.AskUser, Verb.RequestConfirmation, Verb.HandToUser) }
            .filter { !readOnly || it.risk == Risk.Read }
            // Not the owner speaking: keep only the few tools that never touch the owner's data (an allowlist; newly added general tools are withheld by default)
            .filter { !spec.guest || it.verb in GUEST_VERBS }
        val capabilityTools = capabilities.flatMap { it.tools() }.filter { !readOnly || it.risk == Risk.Read ||
            it.capability == "web" && it.verb == Verb.Navigate }
        return ToolDispatcher(capabilities, general + capabilityTools,
            listOf(CoreSections) + capabilities, config, { ctx -> capabilities.mapNotNull { it.surface }.takeIf { it.isNotEmpty() }?.let { Interfaces.attach(ctx, it, stableRefs) } ?: NoSurfaces },
            formerPrefix, renamed, retired, moved,
            dynamicCapabilities = capabilities.filter { it.dynamicAvailability }.map { it.id }.toSet())
    }
}
