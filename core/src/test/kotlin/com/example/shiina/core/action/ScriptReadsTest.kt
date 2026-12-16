package com.example.shiina.core.action

import com.example.shiina.core.safety.gate.ConfirmationGate
import com.example.shiina.core.safety.guard.GuardCode
import com.example.shiina.core.safety.guard.OperationGuards
import com.example.shiina.core.model.Part
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.screen.uistate.UiElement
import com.example.shiina.core.tool.FakeScreen
import com.example.shiina.core.cap.web.SCRIPT_MAX_READS
import com.example.shiina.core.tool.ScriptWebPort
import com.example.shiina.core.tool.execute
import com.example.shiina.core.cap.web.FakeWebPort
import com.example.shiina.core.cap.web.ScriptRun
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.shiina.core.testing.WEB_SCRIPT_TOOL
import com.example.shiina.core.assembly.toolDispatcher

/** A page script polling an unchanged page: reads are counted only within this script call, reminding at most, without stopping the task or carrying over to the model's later reads. */
class ScriptReadsTest {
    @Test fun pollingAnUnchangedPageNeitherStopsTheTaskNorLeaks() = runTest {
        val web = FakeWebPort().apply { elements = listOf(UiElement("@e1", "button", "Search", 540, 120, listOf(0, 0, 999, 100), "#go", true, false, false)) }
        val port = ScriptWebPort(web) { b ->
            repeat(SCRIPT_MAX_READS) { b.call("snapshot", JsonObject(emptyMap())) }
            ScriptRun.Done("\"done\"")
        }
        val tools = toolDispatcher(FakeScreen(), web = port)
        tools.execute(Part.ToolCall("n", "web_navigate", """{"url":"https://shop.example.com/"}"""))
        val guards = OperationGuards()
        val executor = ActionExecutor(tools, guards, ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))

        val script = executor.run(Part.ToolCall("s", WEB_SCRIPT_TOOL, """{"code":"poll"}"""), Origin.Model(1))
        assertTrue("$script", script is ActionOutcome.Ran)
        assertNull(guards.stop)
        val reads = (script as ActionOutcome.Ran).after.filter { it.code == GuardCode.ReadLoop }
        assertTrue("re-reads inside a script must remind", reads.isNotEmpty())
        // Repeated reads (read_loop, repeating_action) only remind
        assertTrue(script.verdicts.all { it.severity == com.example.shiina.core.safety.guard.Severity.Warn })

        // Afterwards the model reads the same page itself: counted from scratch by the task's counter, the first few do not remind
        val later = (2..5).map { executor.run(Part.ToolCall("m$it", "phone_list_elements", "{}"), Origin.Model(it)) as ActionOutcome.Ran }
        assertEquals(emptyList<GuardCode>(), later.flatMap { o -> o.verdicts.map { it.code } }.filter { it == GuardCode.ReadLoop })
        assertNull(guards.stop)
    }
}
