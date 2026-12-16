package com.example.shiina.core.cap.video

import com.example.shiina.core.capability.Capability
import com.example.shiina.core.capability.CapabilityKey
import com.example.shiina.core.capability.CapabilityStatus
import com.example.shiina.core.capability.PromptEnv
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ToolContext

/** Video capability: watch videos (metadata + frame extraction) and save videos into the movie library. Not installed without a port. */
const val VIDEO = "video"

internal class VideoCapability(
    val port: VideoPort?,
    val generation: VideoGenerationPort? = null,
    val maxPerTask: Int = 1,
    val defaultDuration: Int = 5,
    val defaultAspect: String = "16:9",
    val defaultResolution: String = "720p",
) : Capability {
    private var used = 0

    @Synchronized fun reserve(): Boolean {
        if (used + 1 > maxPerTask) return false
        used += 1
        return true
    }

    @Synchronized fun refund() { used = (used - 1).coerceAtLeast(0) }
    @Synchronized fun used() = used

    override val id = VIDEO
    override val folds = true

    override fun status(): CapabilityStatus =
        if (port != null) CapabilityStatus.Available else CapabilityStatus.Unavailable("no video support")

    override fun tools(): List<AgentTool> = VideoGroup.tools

    override fun sections(env: PromptEnv): List<String> =
        if (env.isOpen(id) && tools().any { it.name in env.offered }) listOf(env.gate(Prompts.capability(VIDEO))) else emptyList()

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
    }

    companion object {
        val KEY = CapabilityKey<VideoCapability>(VIDEO)
    }
}
