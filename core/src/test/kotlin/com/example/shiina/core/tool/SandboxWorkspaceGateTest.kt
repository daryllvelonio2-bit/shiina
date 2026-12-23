package com.example.shiina.core.tool

import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.cap.sandbox.FakeSandbox
import com.example.shiina.core.cap.sandbox.WorkspaceGate
import com.example.shiina.core.cap.sandbox.WorkspaceResolution
import com.example.shiina.core.model.Part
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Cross-workspace branch gate seam (core): the sandbox `workspace` argument
 * resolves through [WorkspaceGate]; a refusal is a recoverable tool error and
 * nothing is read or written in the foreign workspace. Committed branch
 * mutations journal back through the gate.
 */
class SandboxWorkspaceGateTest {

    private class FakeGate(
        override val visitor: String = "conv1",
        /** Audit channel: every resolve call (target wire, mutating). */
        val resolves: MutableList<Pair<String, Boolean>> = mutableListOf(),
        /** Journal channel: every committed branch mutation (target wire, event). */
        val journal: MutableList<Pair<String, String>> = mutableListOf(),
        var decision: (target: String, mutating: Boolean) -> WorkspaceResolution =
            { target, mutating -> WorkspaceResolution.Allowed(if (mutating) "br:$target:conv1" else target) },
    ) : WorkspaceGate {
        override suspend fun resolve(targetWire: String, mutating: Boolean, ask: AskPort?): WorkspaceResolution {
            resolves += targetWire to mutating
            return decision(targetWire, mutating)
        }

        override fun onBranchMutation(targetWire: String, event: String) {
            journal += targetWire to event
        }
    }

    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    private fun dispatcher(
        sb: FakeSandbox,
        gate: WorkspaceGate?,
        ask: AskPort? = null,
    ) = toolDispatcher(
        FakeScreen(),
        sandbox = sb,
        workspace = { "conv1" },
        workspaceGate = gate,
    ).also { it.ctx.ask = ask }

    @Test fun refusedForeignWorkspaceWritesNothing() = runTest {
        val sb = FakeSandbox()
        val gate = FakeGate().apply {
            decision = { _, _ -> WorkspaceResolution.Refused("Access to workspace 'other' was denied.") }
        }
        val d = dispatcher(sb, gate)
        val out = d.execute(Part.ToolCall("c1", "write_file", buildJsonObject {
            put("workspace", "other"); put("path", "x.txt"); put("content", "secret")
        }.toString())).content
        assertEquals("false", out.s("ok"))
        assertEquals("workspace_access_denied", out.s("error"))
        assertTrue(out.s("message").contains("denied"))
        // Nothing landed in any workspace; the gate saw exactly one mutating ask.
        assertTrue(sb.workspaceDir("other").listFiles().isNullOrEmpty())
        assertTrue(sb.workspaceDir("conv1").listFiles().isNullOrEmpty())
        assertEquals(listOf("other" to true), gate.resolves)
    }

    @Test fun grantedBranchWriteJournalsMutation() = runTest {
        val sb = FakeSandbox()
        val gate = FakeGate()
        val d = dispatcher(sb, gate)
        val out = d.execute(Part.ToolCall("c1", "write_file", buildJsonObject {
            put("workspace", "br:other:conv1"); put("path", "x.txt"); put("content", "from branch")
        }.toString())).content
        assertEquals("true", out.s("ok"))
        // The mutation landed in the branch wire's own dir, never the owner dir.
        assertEquals("from branch", File(sb.workspaceDir("br:other:conv1"), "x.txt").readText())
        assertTrue(!File(sb.workspaceDir("other"), "x.txt").exists())
        assertTrue(gate.journal.any { it.first == "other" && it.second.contains("write_file") })
    }

    @Test fun noGateKeepsOwnWorkspaceOnly() = runTest {
        // Null gate = legacy behaviour: a `workspace` arg is ignored and the
        // task works in its own workspace (no foreign access at all).
        val sb = FakeSandbox()
        val d = dispatcher(sb, null)
        val out = d.execute(Part.ToolCall("c1", "write_file", buildJsonObject {
            put("workspace", "other"); put("path", "x.txt"); put("content", "own")
        }.toString())).content
        assertEquals("true", out.s("ok"))
        assertEquals("own", File(sb.workspaceDir("conv1"), "x.txt").readText())
        assertTrue(!File(sb.workspaceDir("other"), "x.txt").exists())
    }
}
