package com.example.shiina.core.testing

import com.example.shiina.core.assembly.knownTools
import com.example.shiina.core.assembly.recordedTools
import com.example.shiina.core.cap.sandbox.SANDBOX
import com.example.shiina.core.cap.web.WEB
import com.example.shiina.core.tool.ToolIndex
import com.example.shiina.core.tool.Verb

/** Test use: declarations of all Shiina tools. */
internal val TOOLS: ToolIndex get() = knownTools()

/** Test use: tool declarations for reading run records (pre-rename old names are recognized too). */
internal val RECORDED_TOOLS: ToolIndex get() = recordedTools()

/** Test use: look up the action a tool name performs. */
internal fun verb(name: String): Verb? = TOOLS.verb(name)

/** Test use: tool names that can go into do_steps, in definition order. */
internal val BATCHABLE: List<String> get() = TOOLS.names.filter { TOOLS[it]!!.batchable }

/** Test use: names of the web/sandbox group of tools. */
internal val WEB_TOOLS: Set<String> get() = TOOLS.names.filter { TOOLS[it]!!.capability == WEB }.toSet()
internal val SANDBOX_TOOLS: Set<String> get() = TOOLS.names.filter { TOOLS[it]!!.capability == SANDBOX }.toSet()

internal const val WEB_SCRIPT_TOOL = "web_script"
internal const val INTERACT_TOOL = "web_interact"

/** Test use: a reply with no calls, i.e. the final answer handed to the user. */
internal fun answerReply(text: String) =
    com.example.shiina.core.model.ModelReply(listOf(com.example.shiina.core.model.Part.Text(text)), com.example.shiina.core.model.StopReason.EndTurn, null)

/** Test use: the task succeeded: the answer handed in is [answer], with no verification problems found (verified, or nothing verifiable; source tested separately). */
internal fun assertAnswered(answer: String, end: com.example.shiina.core.agent.TaskState) {
    val s = end as? com.example.shiina.core.agent.TaskState.Succeeded ?: throw AssertionError("not succeeded: $end")
    org.junit.Assert.assertEquals(answer, s.answer)
    org.junit.Assert.assertTrue("$end", !s.doubtful && s.unconfirmed.isEmpty())
}
