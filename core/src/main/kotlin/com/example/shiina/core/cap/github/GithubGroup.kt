package com.example.shiina.core.cap.github

import com.example.shiina.core.tool.AgentTool

/** GitHub group: the chat-invoked device-code sign-in tool. */
internal object GithubGroup {
    val tools: List<AgentTool> = listOf(GithubLogin)
}
