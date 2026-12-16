package com.example.shiina.core.cap.root

import com.example.shiina.core.capability.Capability
import com.example.shiina.core.capability.CapabilityKey
import com.example.shiina.core.capability.CapabilityStatus
import com.example.shiina.core.capability.PromptEnv
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ToolContext

internal const val ROOT = "root"

/** Port for running commands as root: supplied by the app on rooted phones only when the user enabled "Allow Shiina to run root commands"; otherwise withheld (and no tool registers). */
interface RootPort {
    /** Run [command] as root, at most [timeoutMs]. Blocking; implementations move to an IO thread themselves. */
    suspend fun run(command: String, timeoutMs: Long): RootRun
}

/** Outcome of one root command. */
sealed interface RootRun {
    /**
     * It ran. [stdout]/[stderr] each keep at most 1 MB, excess dropped and counted in [droppedBytes]; [timedOut]: killed at the deadline.
     */
    data class Done(
        val exitCode: Int, val timedOut: Boolean, val stdout: String, val stderr: String, val droppedBytes: Long, val durationMs: Long,
    ) : RootRun

    /** su refused (the user revoked authorization in the root manager). */
    data object Denied : RootRun

    /** su never replied. */
    data object NoAnswer : RootRun

    /** su no longer exists on the phone. */
    data object Unavailable : RootRun
}

/**
 * Root commands: one tool [RootRunCommand]. Installed only when the user enabled it and the app supplied the port; never touches the screen, never collapses (single tool).
 * Mutating commands ask the user when confirmation is requested (the tool declares this per arguments, see [RootRunCommand.approvalRisk]).
 */
internal class RootCapability(val port: RootPort) : Capability {
    override val id = ROOT

    override fun status(): CapabilityStatus = CapabilityStatus.Available

    override fun tools(): List<AgentTool> = RootGroup.tools

    override fun sections(env: PromptEnv): List<String> =
        if (RootGroup.tools.any { it.name in env.offered }) listOf(env.gate(Prompts.capability(ROOT))) else emptyList()

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
    }

    companion object {
        val KEY = CapabilityKey<RootCapability>(ROOT)
    }
}

internal val ToolContext.rootPort: RootPort? get() = this[RootCapability.KEY]?.port
