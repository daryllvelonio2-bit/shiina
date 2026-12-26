package com.example.shiina.core.general

import com.example.shiina.core.run.ChildResult
import com.example.shiina.core.run.ChildPhase
import com.example.shiina.core.run.ChildRunHost
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.run.WorkerPort
import com.example.shiina.core.screen.visual.Shots
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.AskPort
import com.example.shiina.core.tool.EvidenceLog
import com.example.shiina.core.tool.ToolConfig
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolIndex
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * send_to_worker / create_worker (docs/design-worker-sessions.md):
 * permission first (three choices), no answer = nothing sent, the
 * temporary agent is the default route, "allow until I turn it off"
 * persists, and creation records name + description.
 */
class WorkerToolsTest {

    private class FakeWorkers(vararg seed: WorkerPort.Info) : WorkerPort {
        val items = seed.toMutableList()
        val sent = mutableListOf<Pair<String, String>>()
        val allowCalls = mutableListOf<Pair<String, Boolean>>()
        var sendStatus = "started"

        override fun list() = items.toList()

        override fun create(name: String, description: String): WorkerPort.Info =
            WorkerPort.Info("w${items.size + 1}", name, description, allowAuto = false)
                .also { items += it }

        override fun setAllow(workerId: String, allow: Boolean) {
            allowCalls += workerId to allow
            val idx = items.indexOfFirst { it.id == workerId }
            if (idx >= 0) items[idx] = items[idx].copy(allowAuto = allow)
        }

        override fun send(workerId: String, words: String): String {
            sent += workerId to words
            return sendStatus
        }
    }

    private class FakeAsk(var answer: String?) : AskPort {
        val prompts = mutableListOf<Pair<String, List<String>?>>()
        val timeouts = mutableListOf<Long?>()
        override suspend fun awaitAnswer(prompt: String, options: List<String>?): String? {
            prompts += prompt to options
            timeouts += null
            return answer
        }

        override suspend fun awaitAnswer(prompt: String, options: List<String>?, timeoutMs: Long?): String? {
            prompts += prompt to options
            timeouts += timeoutMs
            return answer
        }
    }

    private class FakeChildHost : ChildRunHost {
        var spawned: RunSpec? = null
        override suspend fun spawn(spec: RunSpec, format: String?): ChildResult {
            spawned = spec
            return ChildResult(spec.id, ChildPhase.Completed, "done by temp")
        }
    }

    private fun ctx(workers: WorkerPort?, ask: AskPort?, childHost: ChildRunHost? = null): ToolContext {
        val parent = RunSpec(RunId("parent"), "parent task", "thread-1")
        val config = ToolConfig(
            skills = null, recordFrames = false, vision = null, inlineScreen = false,
            adaptiveVision = false, memory = null, profile = null, utterances = null,
            conversationId = "thread-1", imageOps = null, scheduleTrigger = null, scheduleAdmin = null,
            runSpec = parent, childHost = childHost, workers = workers,
        )
        return ToolContext(config, EvidenceLog(), ToolIndex(emptyList()), null, Shots()).also { it.ask = ask }
    }

    private fun runSend(ctx: ToolContext, job: String, worker: String? = null) = runBlocking {
        SendWorker.execute(
            Args(SendWorker.def, buildJsonObject {
                put("job", job)
                if (worker != null) put("worker", worker)
            }),
            ctx,
        )
    }

    private fun com.example.shiina.core.tool.ToolExecution.s(k: String) = content[k]!!.jsonPrimitive.content
    private fun com.example.shiina.core.tool.ToolExecution.b(k: String) = content[k]!!.jsonPrimitive.content.toBoolean()

    @Test fun asksAndSendsWhenAllowedThisTime() {
        val workers = FakeWorkers(WorkerPort.Info("w1", "coder", "Use when coding", allowAuto = false))
        val ask = FakeAsk(SendWorker.ALLOW_THIS_TIME)
        val out = runSend(ctx(workers, ask), "fix the bug", "coder")
        assertTrue(out.b("ok"))
        assertEquals("started", out.s("status"))
        assertEquals(listOf("w1" to "fix the bug"), workers.sent)
        assertEquals(SendWorker.WORKER_CHOICES, ask.prompts.single().second)
        assertTrue(workers.allowCalls.isEmpty())
    }

    @Test fun allowUntilTurnsTheFlagOn() {
        val workers = FakeWorkers(WorkerPort.Info("w1", "coder", "", allowAuto = false))
        val ask = FakeAsk(SendWorker.ALLOW_UNTIL)
        val out = runSend(ctx(workers, ask), "fix it", "coder")
        assertTrue(out.b("ok"))
        assertEquals(listOf("w1" to true), workers.allowCalls)
        assertTrue(workers.items.single().allowAuto)
    }

    @Test fun temporaryChoiceRunsTheTemporaryAgent() {
        val workers = FakeWorkers(WorkerPort.Info("w1", "coder", "", allowAuto = false))
        val ask = FakeAsk(SendWorker.USE_TEMPORARY)
        val host = FakeChildHost()
        val out = runSend(ctx(workers, ask, host), "fix it", "coder")
        // Temporary agent goes through the child host: nothing sent to the worker.
        assertTrue(workers.sent.isEmpty())
        assertEquals("temporary agent", out.s("worker"))
        val spawned = host.spawned!!
        assertEquals("fix it", spawned.goal)
    }

    @Test fun noAnswerSendsNothing() {
        val workers = FakeWorkers(WorkerPort.Info("w1", "coder", "", allowAuto = false))
        val ask = FakeAsk(null)
        val out = runSend(ctx(workers, ask), "fix it", "coder")
        assertFalse(out.b("ok"))
        assertEquals("no_answer", out.s("error"))
        assertTrue(workers.sent.isEmpty())
    }

    // IMP-160: a non-English refusal (不要) previously fell through to
    // allow-this-time; now nothing is sent.
    @Test fun chineseRefusalSendsNothing() {
        val workers = FakeWorkers(WorkerPort.Info("w1", "coder", "", allowAuto = false))
        val ask = FakeAsk("不要")
        val out = runSend(ctx(workers, ask), "fix it", "coder")
        assertFalse(out.b("ok"))
        assertEquals("declined", out.s("error"))
        assertTrue(workers.sent.isEmpty())
    }

    // IMP-160: an unclear free-text answer no longer counts as consent.
    @Test fun unclearAnswerSendsNothing() {
        val workers = FakeWorkers(WorkerPort.Info("w1", "coder", "", allowAuto = false))
        val ask = FakeAsk("maybe later")
        val out = runSend(ctx(workers, ask), "fix it", "coder")
        assertFalse(out.b("ok"))
        assertTrue(workers.sent.isEmpty())
    }

    // IMP-160: unnamed-worker prompt is fail-closed too — a refusal or an
    // unclear answer names no worker and is not the temporary-agent choice.
    @Test fun unnamedRefusalSendsNothing() {
        val workers = FakeWorkers(WorkerPort.Info("w1", "coder", "", allowAuto = false))
        val host = FakeChildHost()
        val out = runSend(ctx(workers, FakeAsk("不要"), host), "fix it")
        assertFalse(out.b("ok"))
        assertEquals("declined", out.s("error"))
        assertTrue(workers.sent.isEmpty())
        org.junit.Assert.assertNull(host.spawned)
    }

    @Test fun unnamedUnclearAnswerSendsNothing() {
        val workers = FakeWorkers(WorkerPort.Info("w1", "coder", "", allowAuto = false))
        val host = FakeChildHost()
        val out = runSend(ctx(workers, FakeAsk("whatever"), host), "fix it")
        assertFalse(out.b("ok"))
        assertEquals("no_answer", out.s("error"))
        assertTrue(workers.sent.isEmpty())
        org.junit.Assert.assertNull(host.spawned)
    }

    @Test fun unnamedTemporaryChoiceStillRunsTemporaryAgent() {
        val workers = FakeWorkers(WorkerPort.Info("w1", "coder", "", allowAuto = false))
        val host = FakeChildHost()
        val out = runSend(ctx(workers, FakeAsk(SendWorker.USE_TEMPORARY), host), "fix it")
        assertEquals("temporary agent", out.s("worker"))
        assertEquals("fix it", host.spawned!!.goal)
    }

    @Test fun allowedWorkerSkipsTheAsk() {
        val workers = FakeWorkers(WorkerPort.Info("w1", "coder", "", allowAuto = true))
        val ask = FakeAsk(null)
        val out = runSend(ctx(workers, ask), "fix it", "coder")
        assertTrue(out.b("ok"))
        assertTrue(ask.prompts.isEmpty())
        assertEquals(1, workers.sent.size)
    }

    @Test fun unnamedJobLetsTheUserChoose() {
        val workers = FakeWorkers(WorkerPort.Info("w1", "coder", "", allowAuto = false))
        val ask = FakeAsk("coder")
        val out = runSend(ctx(workers, ask), "fix it")
        assertTrue(out.b("ok"))
        assertEquals(listOf("w1" to "fix it"), workers.sent)
    }

    @Test fun createWorkerRecordsNameAndDescription() = runBlocking {
        val workers = FakeWorkers()
        val out = CreateWorker.execute(
            Args(CreateWorker.def, buildJsonObject {
                put("name", "Shiina app coder")
                put("description", "Use when coding the Shiina Kotlin app")
            }),
            ctx(workers, FakeAsk(CreateWorker.CREATE_YES)),
        )
        assertTrue(out.b("ok"))
        assertEquals("Shiina app coder", out.s("worker"))
        assertEquals("Use when coding the Shiina Kotlin app", workers.items.single().description)
        Unit
    }

    // Creation confirmation: explicit create confirms, anything else
    // (decline, no answer) records nothing.
    @Test fun createConfirmedWithExplicitYes() = runBlocking {
        val workers = FakeWorkers()
        val ask = FakeAsk(CreateWorker.CREATE_YES)
        val out = CreateWorker.execute(
            Args(CreateWorker.def, buildJsonObject {
                put("name", "Coder")
                put("description", "Use when coding")
            }),
            ctx(workers, ask),
        )
        assertTrue(out.b("ok"))
        assertEquals(1, workers.items.size)
        assertEquals(CreateWorker.CREATE_CHOICES, ask.prompts.single().second)
        assertEquals(SendWorker.WORKER_CONFIRM_TIMEOUT_MS, ask.timeouts.single())
        Unit
    }

    @Test fun createDeclinedRecordsNothing() = runBlocking {
        val workers = FakeWorkers()
        val out = CreateWorker.execute(
            Args(CreateWorker.def, buildJsonObject {
                put("name", "Coder")
                put("description", "Use when coding")
            }),
            ctx(workers, FakeAsk("Don't create")),
        )
        assertFalse(out.b("ok"))
        assertEquals("declined", out.s("error"))
        assertTrue(workers.items.isEmpty())
        Unit
    }

    @Test fun createUnansweredRecordsNothing() = runBlocking {
        val workers = FakeWorkers()
        val out = CreateWorker.execute(
            Args(CreateWorker.def, buildJsonObject {
                put("name", "Coder")
                put("description", "Use when coding")
            }),
            ctx(workers, FakeAsk(null)),
        )
        assertFalse(out.b("ok"))
        assertEquals("no_answer", out.s("error"))
        assertTrue(workers.items.isEmpty())
        Unit
    }

    // Timeout plumbing: worker confirmation asks carry the short fuse.
    @Test fun workerAskUsesShortConfirmTimeout() {
        val workers = FakeWorkers(WorkerPort.Info("w1", "coder", "", allowAuto = false))
        val ask = FakeAsk(SendWorker.ALLOW_THIS_TIME)
        runSend(ctx(workers, ask), "fix it", "coder")
        assertEquals(listOf(SendWorker.WORKER_CONFIRM_TIMEOUT_MS), ask.timeouts)
    }

    // Empty registry: the unnamed prompt offers create alongside temporary.
    // Picking create asks for details; a details reply with no separator
    // still creates (name = the whole reply, default description) and sends.
    @Test fun emptyRegistryOffersCreate() = runBlocking {
        val workers = FakeWorkers()
        val host = FakeChildHost()
        val ask = FakeAsk(SendWorker.CREATE_WORKER)
        val out = runSend(ctx(workers, ask, host), "fix it")
        assertEquals(listOf(SendWorker.CREATE_WORKER, SendWorker.USE_TEMPORARY), ask.prompts.first().second)
        assertTrue(out.b("ok"))
        assertEquals(1, workers.items.size)
        assertEquals(listOf(workers.items.single().id to "fix it"), workers.sent)
        org.junit.Assert.assertNull(host.spawned)
        Unit
    }

    @Test fun emptyRegistryCreateThenSend() = runBlocking {
        val workers = FakeWorkers()
        val ask = object : AskPort {
            var calls = 0
            override suspend fun awaitAnswer(prompt: String, options: List<String>?): String? =
                awaitAnswer(prompt, options, null)

            override suspend fun awaitAnswer(prompt: String, options: List<String>?, timeoutMs: Long?): String? {
                calls += 1
                return if (calls == 1) SendWorker.CREATE_WORKER else "Coder — use when coding"
            }
        }
        val out = runSend(ctx(workers, ask), "fix it")
        assertTrue(out.b("ok"))
        assertEquals(1, workers.items.size)
        assertEquals("Coder", workers.items.single().name)
        assertEquals(listOf(workers.items.single().id to "fix it"), workers.sent)
        Unit
    }

    // Spawn concurrency ceiling raised 3 -> 6 (batch children are
    // phone-isolated; the tighter cap only queued work).
    @Test fun spawnConcurrencyCeilingIsSix() {
        assertEquals(6, SpawnAgent.MAX_CONCURRENT)
    }
}
