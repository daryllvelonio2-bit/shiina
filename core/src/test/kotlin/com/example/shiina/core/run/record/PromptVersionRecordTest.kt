package com.example.shiina.core.run.record

import com.example.shiina.core.agent.AgentLoop
import com.example.shiina.core.agent.SystemPrompt
import com.example.shiina.core.prompt.PromptVersion
import com.example.shiina.core.testing.fakeModel
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.tool.ToolDispatcher
import com.example.shiina.core.cap.web.FakeWebPort
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import com.example.shiina.core.assembly.toolDispatcher

/**
 * The run record notes this task prompt's version: the digest of the system prompt plus tool definitions sent to the model when every group is expanded,
 * regardless of which groups actually expanded this time (with only the phone, what is seen after the phone group expands).
 */
class PromptVersionRecordTest {
    private suspend fun run(tools: ToolDispatcher): Pair<String, String> {
        val events = mutableListOf<RunEvent>()
        val m = fakeModel("main") { call("phone_observe"); answer("Done") }
        AgentLoop(m, tools, SystemPrompt.identity(), sink = object : RunSink {
            override fun event(e: RunEvent) { events += e }
        }).run("t")
        val r = m.requests.last()
        return events.filterIsInstance<RunEvent.PromptVersion>().single().hash to PromptVersion.of(r.system, r.tools)
    }

    @Test fun recordsHashOfWhatTheModelSaw() = runTest {
        val (phone, expected) = run(toolDispatcher(FakeScreen()))
        assertEquals(expected, phone)
        val (web, _) = run(toolDispatcher(FakeScreen(), web = FakeWebPort()))
        assertNotEquals(phone, web)
    }
}
