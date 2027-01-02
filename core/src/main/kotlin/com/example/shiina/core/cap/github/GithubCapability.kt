package com.example.shiina.core.cap.github

import com.example.shiina.core.capability.Capability
import com.example.shiina.core.capability.CapabilityKey
import com.example.shiina.core.capability.CapabilityStatus
import com.example.shiina.core.capability.PromptEnv
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ToolContext

/** GitHub capability: chat-invoked device-code sign-in. Always installed so the model can offer login; the tool itself refuses when already signed in. */
const val GITHUB = "github"

internal class GithubCapability(
    val port: GithubLoginPort?,
) : Capability {
    override val id = GITHUB
    override val folds = true

    override fun status(): CapabilityStatus =
        if (port != null) CapabilityStatus.Available else CapabilityStatus.Unavailable("no GitHub login port")

    override fun tools(): List<AgentTool> = GithubGroup.tools

    override fun sections(env: PromptEnv): List<String> =
        if (env.isOpen(id) && tools().any { it.name in env.offered }) listOf(env.gate(Prompts.capability(GITHUB))) else emptyList()

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
    }

    companion object {
        val KEY = CapabilityKey<GithubCapability>(GITHUB)
    }
}
