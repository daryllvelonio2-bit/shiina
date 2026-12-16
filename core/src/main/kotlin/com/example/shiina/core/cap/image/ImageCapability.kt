package com.example.shiina.core.cap.image

import com.example.shiina.core.capability.Capability
import com.example.shiina.core.capability.CapabilityKey
import com.example.shiina.core.capability.CapabilityStatus
import com.example.shiina.core.capability.PromptEnv
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ToolContext

/** Image capability: generate, edit, and save to the gallery. With no image model configured, the capability is not installed and no tools reach the model. */
const val IMAGE = "image"

internal class ImageCapability(
    val port: ImagePort?,
    val saveEnabled: Boolean,
    private val askBeforeSave: Boolean,
    val maxPerTask: Int,
) : Capability {
    override val id = IMAGE
    override val folds = true

    private var used = 0

    override fun status(): CapabilityStatus =
        if (port != null) CapabilityStatus.Available else CapabilityStatus.Unavailable("no image model")

    override fun tools(): List<AgentTool> = ImageGroup.forTask(saveEnabled, askBeforeSave)

    override fun sections(env: PromptEnv): List<String> =
        if (env.isOpen(id) && tools().any { it.name in env.offered }) listOf(env.gate(Prompts.capability(IMAGE))) else emptyList()

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
    }

    /** Images already generated / to generate in this task; past the cap the tool refuses outright instead of spending provider money. */
    @Synchronized fun reserve(count: Int): Boolean {
        if (count < 1 || used + count > maxPerTask) return false
        used += count
        return true
    }

    @Synchronized fun refund(count: Int) {
        used = (used - count).coerceAtLeast(0)
    }

    @Synchronized fun used(): Int = used

    companion object {
        val KEY = CapabilityKey<ImageCapability>(IMAGE)
    }
}
