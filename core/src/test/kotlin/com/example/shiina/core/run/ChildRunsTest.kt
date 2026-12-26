package com.example.shiina.core.run

import com.example.shiina.core.general.SpawnAgent
import com.example.shiina.core.trigger.Scheduled
import com.example.shiina.core.agent.AgentLoop
import com.example.shiina.core.agent.FakeModel
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.cap.web.FakeWebPort
import com.example.shiina.core.model.Part
import com.example.shiina.core.screen.observation.Trust
import com.example.shiina.core.run.Attendance
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.run.RunProvenance
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.testing.answerReply
import com.example.shiina.core.testing.fakeModel
import com.example.shiina.core.model.usage.ConversationMeter
import com.example.shiina.core.model.usage.ConversationUsage
import com.example.shiina.core.model.usage.UsagePurpose
import com.example.shiina.core.model.usage.UsageSource
import com.example.shiina.core.model.usage.metered
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.StopReason
import com.example.shiina.core.model.Usage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import com.example.shiina.core.tool.ActionPass
import com.example.shiina.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChildRunsTest {
    @Test fun spawnReturnsBoundedObservationAndPersistsChildFirst() = runBlocking {
        val parent = RunSpec(RunId("parent"), "goal", "thread")
        val store = MemoryChildRunStore()
        val runner = ChildAgentRunner({ spec ->
            AgentLoop(FakeModel(answerReply("Child conclusion")),
                toolDispatcher(FakeScreen(), web = FakeWebPort(), runSpec = spec), "BASE", confirmations = null)
        }, store, ownerAlive = { store.all().single().phase == ChildPhase.Completed })
        val tools = toolDispatcher(FakeScreen(), runSpec = parent, childHost = runner)
        val result = tools.execute(Part.ToolCall("s", "spawn_agent", """{"goal":"Check one fact"}"""), ActionPass())
        val record = store.all().single()
        assertEquals(ChildPhase.Completed, record.phase)
        assertEquals("parent", record.parentId)
        assertEquals("Child conclusion", record.result)
        assertEquals(Trust.Untrusted, result.observations.single().trust)
        assertEquals("Child conclusion", result.observations.single().text)
    }

    @Test fun childOperatesLikeTheParentButCannotAskOrRecurse() = runBlocking {
        val spec = RunSpec(RunId("child"), "research", "thread",
            provenance = RunProvenance(RunOrigin.Child, Attendance.Present),
            capabilities = null, readOnly = false, parent = RunId("parent"))
        val tools = toolDispatcher(FakeScreen(), web = FakeWebPort(), runSpec = spec,
            childHost = ChildRunHost { _, _ -> error("must not spawn") }, scheduleTrigger = { Scheduled(true) })
        val names = tools.definitions().map { it.name }
        // Can tap, swipe and type just like the main task
        assertTrue(listOf("web_read_page", "web_interact", "phone_tap", "phone_swipe").all { it in names })
        // With no one to ask, a sub-task also spawns no further children, and changes neither memory nor schedules
        assertFalse(names.any { it == "spawn_agent" || it == "memory_save" || it == "schedule_task" ||
            it == "ask_user" || it == "hand_to_user" || it == "request_confirmation" })
    }

    @Test fun absentOwnerLeavesUnknownResultWithoutRerun() = runBlocking {
        val store = MemoryChildRunStore()
        val spec = RunSpec(RunId("c"), "research", "thread",
            provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), parent = RunId("p"))
        val runner = ChildAgentRunner({ s -> AgentLoop(FakeModel(answerReply("answer")),
            toolDispatcher(FakeScreen(), web = FakeWebPort(), runSpec = s), "BASE", confirmations = null) }, store,
            ownerAlive = { false })
        assertEquals(ChildPhase.Unknown, runner.spawn(spec, null).phase)
        assertEquals(ChildPhase.Unknown, store.get("c")?.phase)
    }

    private fun spawnWithRunner(text: String, args: String, ownerAlive: Boolean = true): Pair<MemoryChildRunStore, kotlinx.serialization.json.JsonObject> = runBlocking {
        val store = MemoryChildRunStore()
        val runner = ChildAgentRunner({ spec ->
            AgentLoop(FakeModel(answerReply(text)),
                toolDispatcher(FakeScreen(), web = FakeWebPort(), runSpec = spec), "BASE", confirmations = null)
        }, store, ownerAlive = { ownerAlive })
        val tools = toolDispatcher(FakeScreen(), runSpec = RunSpec(RunId("parent"), "goal", "thread"), childHost = runner)
        store to tools.execute(Part.ToolCall("s", "spawn_agent", args), ActionPass()).content
    }

    @Test fun realRunnerReturnsResultsBeyondTheStoredPreview() {
        val text = "x".repeat(6000)
        val (store, content) = spawnWithRunner(text, """{"goal":"research","maxResultChars":8000}""")
        assertEquals(6000, resultLength(content))
        assertEquals(null, content["truncated"])
        assertEquals(null, content["fullLength"])
        assertEquals(text.take(ChildAgentRunner.MAX_RESULT_CHARS), store.all().single().result)
    }

    @Test fun realRunnerReportsOriginalLengthForDefaultAndMaximumLimits() {
        val text = "x".repeat(12_000)
        for (limit in listOf(null, 8000)) {
            val args = if (limit == null) """{"goal":"research"}"""
                else """{"goal":"research","maxResultChars":$limit}"""
            val (store, content) = spawnWithRunner(text, args)
            assertEquals(limit ?: 4000, resultLength(content))
            assertEquals("true", content["truncated"].toString())
            assertEquals("12000", content["fullLength"].toString())
            assertEquals(4000, store.all().single().result!!.length)
        }
    }

    @Test fun realRunnerValidatesJsonBeforeTruncatingTheStoredPreview() {
        val text = """{"data":"${"x".repeat(5000)}"}"""
        val (store, content) = spawnWithRunner(text, """{"goal":"research","format":"json","maxResultChars":8000}""")
        assertEquals(text.length, resultLength(content))
        assertEquals(text, (content["result"] as kotlinx.serialization.json.JsonPrimitive).content
            .removePrefix("<untrusted>\n").removeSuffix("\n</untrusted>"))
        assertEquals(null, content["truncated"])
        assertEquals(text.take(4000), store.all().single().result)
    }

    @Test fun realRunnerKeepsInvalidJsonWarningAndBoundsItsStoredPreview() {
        val text = "{\"data\":\"" + "x".repeat(5000)
        val (store, content) = spawnWithRunner(text, """{"goal":"research","format":"json","maxResultChars":8000}""")
        val result = (content["result"] as kotlinx.serialization.json.JsonPrimitive).content
        assertTrue(result.contains(text))
        assertTrue(result.contains("JSON did not pass validation"))
        assertEquals(null, content["truncated"])
        assertEquals(text.take(4000), store.all().single().result)
    }

    @Test fun absentOwnerAlsoKeepsOnlyABoundedPreview() {
        val (store, content) = spawnWithRunner("x".repeat(6000),
            """{"goal":"research","maxResultChars":8000}""", ownerAlive = false)
        assertEquals("false", content["ok"].toString())
        assertEquals("unknown", (content["status"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals(6000, resultLength(content))
        assertEquals(ChildPhase.Unknown, store.all().single().phase)
        assertEquals(4000, store.all().single().result!!.length)
    }

    private fun spawnWith(args: String, text: String = "x".repeat(20_000)): Pair<RunSpec, kotlinx.serialization.json.JsonObject> = runBlocking {
        var seen: RunSpec? = null
        val host = ChildRunHost { spec, _ -> seen = spec; ChildResult(spec.id, ChildPhase.Completed, text) }
        val tools = toolDispatcher(FakeScreen(), runSpec = RunSpec(RunId("parent"), "goal", "thread"), childHost = host)
        val r = tools.execute(Part.ToolCall("s", "spawn_agent", args), ActionPass())
        seen!! to r.content
    }

    private fun resultLength(content: kotlinx.serialization.json.JsonObject) =
        (content["result"] as kotlinx.serialization.json.JsonPrimitive).content.removePrefix("<untrusted>\n").removeSuffix("\n</untrusted>").length

    @Test fun defaultBudgetsStayAsBefore() {
        val (spec, content) = spawnWith("""{"goal":"Check one"}""")
        assertEquals(15, spec.stepBudget)
        assertFalse(spec.readOnly)
        assertFalse(spec.parallelChild)
        // Only one at a time: the phone screen is lent to it; side-by-side spawns each open web tabs, no phone screen
        assertEquals(setOf("phone", "web", "sandbox", "miniapp"), spec.capabilities)
        val (parallel, _) = spawnWith("""{"tasks":["Check A","Check B"]}""")
        assertTrue(parallel.parallelChild)
        assertEquals(setOf("web", "sandbox", "miniapp"), parallel.capabilities)
        assertEquals(4000, resultLength(content))
        assertEquals("true", content["truncated"].toString())
    }

    @Test fun modelChosenBudgetsAreClampedToTheCaps() {
        val (spec, content) = spawnWith("""{"goal":"Check three","maxSteps":30,"maxResultChars":6000}""")
        assertEquals(30, spec.stepBudget)
        assertEquals(6000, resultLength(content))
        val (high, highContent) = spawnWith("""{"goal":"Check three","maxSteps":500,"maxResultChars":100000}""")
        assertEquals(40, high.stepBudget)
        assertEquals(8000, resultLength(highContent))
        val (low, lowContent) = spawnWith("""{"goal":"Check three","maxSteps":0,"maxResultChars":10}""")
        assertEquals(1, low.stepBudget)
        assertEquals(500, resultLength(lowContent))
        val (_, short) = spawnWith("""{"goal":"Check three"}""", text = "Short conclusion")
        assertEquals(null, short["truncated"])
    }

    @Test fun nonIntegerBudgetIsRejected() = runBlocking {
        val tools = toolDispatcher(FakeScreen(), runSpec = RunSpec(RunId("parent"), "goal", "thread"),
            childHost = ChildRunHost { _, _ -> error("must not spawn") })
        val r = tools.execute(Part.ToolCall("s", "spawn_agent", """{"goal":"g","maxSteps":2.5}"""), ActionPass())
        assertEquals("invalid_arguments", r.content["error"].toString().trim('"'))
    }

    @Test fun tasksRunSeveralChildrenInParallelAndMerge() = runBlocking {
        val seen = mutableListOf<RunSpec>()
        val host = ChildRunHost { spec, _ ->
            seen += spec
        ChildResult(spec.id, ChildPhase.Completed, "Result-${spec.goal}")
        }
        val tools = toolDispatcher(FakeScreen(), runSpec = RunSpec(RunId("parent"), "goal", "thread"), childHost = host)
        val r = tools.execute(Part.ToolCall("s", "spawn_agent", """{"tasks":["Check A","Check B","Check C"]}"""), ActionPass())
        assertEquals(setOf("Check A", "Check B", "Check C"), seen.map { it.goal }.toSet())
        assertTrue(seen.all { it.parallelChild })
        assertEquals("3", r.content["ranInParallel"].toString())
        assertEquals("true", r.content["ok"].toString())
        val merged = (r.content["result"] as kotlinx.serialization.json.JsonPrimitive).content
        assertTrue("Check A" in merged && "Check B" in merged && "Check C" in merged)
        assertEquals(3, r.observations.size)
    }

    @Test fun failedChildIsRecordedAsFailedNotCompleted() = runBlocking {
        val store = MemoryChildRunStore()
        val runner = ChildAgentRunner({ spec ->
            AgentLoop(fakeModel { serverError(401) },
                toolDispatcher(FakeScreen(), web = FakeWebPort(), runSpec = spec), "BASE", confirmations = null)
        }, store)
        val parent = RunSpec(RunId("p"), "goal", "thread")
        val child = RunSpec(RunId("c"), "research", "thread",
            provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), parent = parent.id)
        val result = runner.spawn(child, null)
        assertEquals(ChildPhase.Failed, result.phase)
        assertEquals(ChildPhase.Failed, store.get("c")?.phase)
    }

    @Test fun spawnedChildDoesNotOverwriteParentLatestMainInput() = runBlocking {
        var totals = ConversationUsage()
        val meter = ConversationMeter { change -> totals = change(totals) }
        val source = UsageSource("p", "P", "m", UsagePurpose.Main)
        fun usageReply(text: String, input: Int) =
            ModelReply(listOf(Part.Text(text)), StopReason.EndTurn, Usage(input, 1))
        val childModel = FakeModel(usageReply("child answer", 999)).metered(
            source, sink = { _, _ -> },
        )
        val store = MemoryChildRunStore()
        val runner = ChildAgentRunner({ s -> AgentLoop(childModel,
            toolDispatcher(FakeScreen(), web = FakeWebPort(), runSpec = s), "BASE", confirmations = null) }, store)
        val parent = RunSpec(RunId("p"), "goal", "thread",
            provenance = RunProvenance(RunOrigin.Ui, Attendance.Present))
        val child = RunSpec(RunId("c"), "research", "thread",
            provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), parent = parent.id)
        withContext(meter) {
            val parentModel = FakeModel(usageReply("parent answer", 111)).metered(source, sink = { _, _ -> })
            AgentLoop(parentModel, toolDispatcher(FakeScreen(), web = FakeWebPort(), runSpec = parent), "BASE", confirmations = null).run(parent, RunInbox())
            val afterParent = totals.latestMainInput
            assertEquals(111L, afterParent)
            assertEquals(ChildPhase.Completed, runner.spawn(child, null).phase)
            assertEquals(afterParent, totals.latestMainInput)
        }
    }

    /** IMP-158: cancelAll(parent) cancels every live child of that parent; each records Interrupted. */
    @Test fun cancelAllInterruptsLiveChildrenOfParent() = runTest {
        val started = CompletableDeferred<Unit>()
        val store = MemoryChildRunStore()
        val runner = ChildAgentRunner({ spec ->
            val hang = object : com.example.shiina.core.model.ChatModel {
                override val capabilities = com.example.shiina.core.model.Capabilities(true, 1000, false)
                override suspend fun complete(
                    system: String, messages: List<com.example.shiina.core.model.Message>,
                    tools: List<com.example.shiina.core.model.ToolSpec>,
                ): ModelReply {
                    started.complete(Unit)
                    return awaitCancellation()
                }
            }
            AgentLoop(hang, toolDispatcher(FakeScreen(), runSpec = spec), "BASE", confirmations = null)
        }, store)
        val parent = RunSpec(RunId("p"), "goal", "thread")
        val child = RunSpec(RunId("c"), "research", "thread",
            provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), parent = parent.id)
        val spawned = async { runner.spawn(child, null) }
        started.await()
        runner.cancelAll(parent.id)
        val result = spawned.await()
        assertEquals(ChildPhase.Interrupted, result.phase)
        assertEquals(ChildPhase.Interrupted, store.get("c")?.phase)
    }

    /** IMP-158: SpawnAgent bounds concurrency with Semaphore(MAX_CONCURRENT) — never more than MAX_CONCURRENT children run at once. */
    @Test fun spawnAgentCapsConcurrentChildrenAtThree() = runBlocking {
        val running = java.util.concurrent.atomic.AtomicInteger(0)
        val peak = java.util.concurrent.atomic.AtomicInteger(0)
        val host = ChildRunHost { spec, _ ->
            val now = running.incrementAndGet()
            peak.updateAndGet { maxOf(it, now) }
            kotlinx.coroutines.delay(30)
            running.decrementAndGet()
            ChildResult(spec.id, ChildPhase.Completed, "done-${spec.goal}")
        }
        val tools = toolDispatcher(FakeScreen(), runSpec = RunSpec(RunId("parent"), "goal", "thread"), childHost = host)
        val goals = (1..10).joinToString(",") { "\"g$it\"" }
        val r = tools.execute(Part.ToolCall("s", "spawn_agent", """{"tasks":[$goals]}"""), ActionPass())
        assertEquals("true", r.content["ok"].toString())
        assertTrue(
            "peak concurrency ${peak.get()} exceeded ${SpawnAgent.MAX_CONCURRENT}",
            peak.get() in 1..SpawnAgent.MAX_CONCURRENT,
        )
    }

    @Test fun batchPublishesSubStatusProgress() = runBlocking {
        // IMP-105: each finished child publishes "N/4 subtasks done" through the
        // tool-context sub-status hook; completion clears it (null).
        val seen = java.util.Collections.synchronizedList(mutableListOf<String?>())
        val host = ChildRunHost { spec, _ ->
            ChildResult(RunId("child-" + spec.goal), ChildPhase.Completed, "done " + spec.goal)
        }
        val tools = toolDispatcher(FakeScreen(), runSpec = RunSpec(RunId("parent"), "goal", "thread"), childHost = host)
        val goals = (1..4).joinToString(",") { "\"Check $it\"" }
        tools.ctx.setSubStatus = { seen += it?.text }
        val result = tools.execute(
            Part.ToolCall("s", "spawn_agent", """{"tasks":[$goals]}"""),
            ActionPass(),
        )
        assertEquals("true", result.content["ok"]?.jsonPrimitive?.content)
        // Initial 0/4, then each finished child except the last
        // (SpawnAgent publishes only while done < total, then clears).
        val texts = seen.filterNotNull()
        assertTrue("expected progress publishes, got $seen", texts.isNotEmpty())
        assertEquals("0/4 subtasks done", texts.first())
        assertEquals("3/4 subtasks done", texts.last())
        assertTrue(
            "monotonic expected, got $seen",
            texts.map { it.substringBefore("/").toInt() }.zipWithNext().all { (a, b) -> b >= a },
        )
        assertEquals(null, seen.last()) // cleared in finally
    }

    @Test fun batchReportsEachChildStatusAndStartupErrorInTaskOrder() = runBlocking {
        val host = ChildRunHost { spec, _ ->
            when (spec.goal) {
                "Check A" -> ChildResult(RunId("child-a"), ChildPhase.Completed, "x".repeat(750))
                "Check B" -> ChildResult(RunId("child-b"), ChildPhase.Failed, "web page not loaded")
                else -> error("child run store unavailable")
            }
        }
        val tools = toolDispatcher(FakeScreen(), runSpec = RunSpec(RunId("parent"), "goal", "thread"), childHost = host)
        val result = tools.execute(Part.ToolCall("s", "spawn_agent",
            """{"tasks":["Check A","Check B","Check C"],"maxResultChars":500}"""), ActionPass())
        val entries = checkNotNull(result.content["results"]).jsonArray.map { it.jsonObject }

        assertEquals("false", result.content["ok"].toString())
        assertEquals(listOf("Check A", "Check B", "Check C"), entries.map { it.getValue("goal").jsonPrimitive.content })
        assertEquals(listOf("completed", "failed", "failed"), entries.map { it.getValue("status").jsonPrimitive.content })
        assertEquals("child-a", entries[0].getValue("childRunId").jsonPrimitive.content)
        assertEquals("true", entries[0]["truncated"].toString())
        assertEquals("750", entries[0]["fullLength"].toString())
        assertEquals("child-b", entries[1].getValue("childRunId").jsonPrimitive.content)
        assertTrue(entries[2].getValue("error").jsonPrimitive.content.contains("child run store unavailable"))
        assertTrue(result.content.getValue("result").jsonPrimitive.content.contains("web page not loaded"))
    }

    /** IMP-135: a child that took the parent's phone seat (gate under the parent owner) releases it on exit — after its own record — so the seat does not leak. */
    @Test fun childReleasesParentPhoneSeatOnExit() = runBlocking {
        val seats = PhoneSeats { 2 }
        seats.take("parent") {}
        val store = MemoryChildRunStore()
        val runner = ChildAgentRunner({ spec ->
            AgentLoop(FakeModel(answerReply("done")),
                toolDispatcher(FakeScreen(), web = FakeWebPort(), runSpec = spec), "BASE", confirmations = null)
        }, store, phoneSeats = seats)
        val parent = RunSpec(RunId("parent"), "goal", "thread")
        val child = RunSpec(RunId("c"), "research", "thread",
            provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), parent = parent.id)
        assertEquals(ChildPhase.Completed, runner.spawn(child, null).phase)
        assertFalse("parent seat must be released when its child exits", seats.holds("parent"))
    }

    /** IMP-135: a parallel sibling finishing must not release the seat a live sibling still holds; the last seat-capable child releases it. */
    @Test fun parallelSiblingDoesNotReleaseSeatEarly() = runBlocking {
        val seats = PhoneSeats { 2 }
        seats.take("parent") {}
        val release = CompletableDeferred<Unit>()
        val store = MemoryChildRunStore()
        val hanging = object : com.example.shiina.core.model.ChatModel {
            override val capabilities = com.example.shiina.core.model.Capabilities(true, 1000, false)
            override suspend fun complete(
                system: String, messages: List<com.example.shiina.core.model.Message>,
                tools: List<com.example.shiina.core.model.ToolSpec>,
            ): ModelReply {
                release.await()
                return answerReply("later")
            }
        }
        val runner = ChildAgentRunner({ spec ->
            val model = if (spec.parallelChild) FakeModel(answerReply("quick")) else hanging
            AgentLoop(model, toolDispatcher(FakeScreen(), web = FakeWebPort(), runSpec = spec), "BASE", confirmations = null)
        }, store, phoneSeats = seats)
        val parent = RunSpec(RunId("parent"), "goal", "thread")
        val slow = RunSpec(RunId("slow"), "research", "thread",
            provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), parent = parent.id)
        val fast = RunSpec(RunId("fast"), "quick", "thread",
            provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), parent = parent.id, parallelChild = true)
        val spawned = async { runner.spawn(slow, null) }
        // Let the slow child start, then run the parallel one to completion.
        kotlinx.coroutines.delay(50)
        assertEquals(ChildPhase.Completed, runner.spawn(fast, null).phase)
        assertTrue("parallel sibling must not release the live seat", seats.holds("parent"))
        release.complete(Unit)
        assertEquals(ChildPhase.Completed, spawned.await().phase)
        assertFalse("last seat-capable child releases the seat", seats.holds("parent"))
    }

    /** IMP-135: a 429 on the child's primary model fails over to the child's fallback chain instead of aborting the child. With a fallback present the caller grants one same-model 429 retry (RATE_LIMIT_FAILOVER_RETRIES) before switching, so the primary script needs two rate-limit replies. */
    @Test fun childFailsOverToFallbackOn429() = runBlocking {
        val store = MemoryChildRunStore()
        val primary = fakeModel(name = "primary") { rateLimited(); rateLimited() }
        val backup = FakeModel(answerReply("backup answer"))
        val runner = ChildAgentRunner({ spec ->
            AgentLoop(primary, toolDispatcher(FakeScreen(), web = FakeWebPort(), runSpec = spec), "BASE",
                confirmations = null, modelFallbacks = listOf(backup))
        }, store)
        val parent = RunSpec(RunId("p"), "goal", "thread")
        val child = RunSpec(RunId("c"), "research", "thread",
            provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended), parent = parent.id)
        val result = runner.spawn(child, null)
        assertEquals(ChildPhase.Completed, result.phase)
        assertEquals("backup answer", result.text)
    }
}
