package com.example.shiina.core.general

import com.example.shiina.core.run.ChildPhase
import com.example.shiina.core.run.ChildRunHost
import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.screen.observation.Observation
import com.example.shiina.core.screen.observation.Trust
import com.example.shiina.core.screen.observation.Untrusted
import com.example.shiina.core.miniapp.MINIAPP
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.Attendance
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.run.RunProvenance
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.agent.SubStatus
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.int
import com.example.shiina.core.tool.str
import com.example.shiina.core.tool.strArray
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object SpawnAgent : AgentTool {
    /** Default steps for a subtask, and the step cap. */
    const val DEFAULT_STEPS = 15
    const val MAX_STEPS = 40
    /** Characters kept from a subtask result by default, the maximum, and the minimum. */
    const val DEFAULT_RESULT_CHARS = 4_000
    const val MAX_RESULT_CHARS = 8_000
    const val MIN_RESULT_CHARS = 500
    /** How many can be dispatched side by side at once. Split further calls to avoid one round's token budget being spent all at once. */
    const val MAX_BATCH = 20
    /** IMP-158: at most this many children actually run at once; the rest wait for a permit. Raised 3->6: batch children are phone-isolated (parallelChild) and model-bound, so the tighter cap only queued work without protecting the shared screen. */
    const val MAX_CONCURRENT = 6

    override val verb = Verb.SpawnAgent
    override val risk = Risk.Write
    override val offScreen = true
    /** A subtask runs the full task loop itself, with a step cap and a time limit per action step. */
    override val boundedInside = true
    override val def = ToolDef("spawn_agent", Prompts.tool("spawn_agent",
        "steps" to DEFAULT_STEPS, "maxSteps" to MAX_STEPS, "chars" to DEFAULT_RESULT_CHARS, "maxChars" to MAX_RESULT_CHARS), mapOf(
        "goal" to str("One bounded research question, for a single child agent. Use tasks instead to run several at once."),
        "tasks" to strArray("Run several child agents at the same time, one goal per item. They all run in parallel and this call returns when every one is done; use it whenever the answers do not depend on each other. Up to $MAX_BATCH items.", MAX_BATCH),
        "format" to str("Optional output format.", listOf("text", "json")),
        "maxSteps" to int("Optional step budget for the child, 1-$MAX_STEPS (default $DEFAULT_STEPS); larger values are lowered to $MAX_STEPS.", 1),
        "maxResultChars" to int("Optional length limit of the returned result in characters, $MIN_RESULT_CHARS-$MAX_RESULT_CHARS (default $DEFAULT_RESULT_CHARS); values outside are moved into range.", 1),
    ), listOf())

    override fun available(ctx: ToolContext) = ctx.config.childHost != null && ctx.config.runSpec != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val parent = ctx.config.runSpec ?: error("no parent RunSpec")
        val host = ctx.config.childHost ?: error("no child host")
        val format = a.str("format")
        // Only validate that it is an integer; out-of-range values are clamped into range instead of being an error (the subtask can still be dispatched)
        val steps = (a.int("maxSteps", Int.MIN_VALUE, Int.MAX_VALUE) ?: DEFAULT_STEPS).coerceIn(1, MAX_STEPS)
        val limit = (a.int("maxResultChars", Int.MIN_VALUE, Int.MAX_VALUE) ?: DEFAULT_RESULT_CHARS).coerceIn(MIN_RESULT_CHARS, MAX_RESULT_CHARS)
        val goals = a.strList("tasks", min = 1, max = MAX_BATCH, itemMax = 4000)
            ?: listOfNotNull(a.str("goal", max = 4000)).takeIf { it.isNotEmpty() }
            ?: return failure("Give a goal, or dispatch several at once with tasks")
        if (goals.size == 1) return runOne(goals[0], parent, host, format, steps, limit)
        // Multiple: start all at once, wait for all to finish before replying; any one failing does not affect the others, and each result is reported separately
        // IMP-158: a Semaphore(MAX_CONCURRENT) bounds concurrent children — up to MAX_BATCH
        // goals may be queued, but only MAX_CONCURRENT run at once; the rest
        // wait for a permit (released in order as children finish).
        // IMP-105: publish "$done/$total subtasks done" onto the parent's live
        // Running while the batch drains (done = finished, success or failure);
        // cleared in the finally so the outer step never freezes on "spawn_agent".
        val total = goals.size
        val finished = java.util.concurrent.atomic.AtomicInteger(0)
        val permits = Semaphore(MAX_CONCURRENT)
        try {
            ctx.publishSubStatus(SubStatus.SubtasksDone(0, total))
            val results = coroutineScope {
                goals.map { goal ->
                    async {
                        goal to try {
                            permits.withPermit {
                                runOne(goal, parent, host, format, steps, limit, parallelChild = true)
                            }
                        }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            val message = Redactor.text("Subtask failed to start: ${e.message ?: e::class.simpleName}").take(limit)
                            ToolExecution(buildJsonObject {
                                put("ok", false)
                                put("goal", goal.take(200))
                                put("status", "failed")
                                put("error", Untrusted.wrap(message))
                            })
                        } finally {
                            val done = finished.incrementAndGet()
                            if (done < total) ctx.publishSubStatus(SubStatus.SubtasksDone(done, total))
                        }
                    }
                }.awaitAll()
            }
            return merge(results)
        } finally {
            ctx.publishSubStatus(null)
        }
    }

    private suspend fun runOne(goal: String, parent: RunSpec, host: ChildRunHost,
                               format: String?, steps: Int, limit: Int, parallelChild: Boolean = false): ToolExecution {
        val child = RunSpec(RunId(UUID.randomUUID().toString()), goal, parent.threadId,
            provenance = RunProvenance(RunOrigin.Child, Attendance.Unattended,
                groupChat = parent.provenance.groupChat, ownerParent = parent.provenance.ownerTask),
            // It can operate like the main task (tap, swipe, type, run commands), with confirmation following the main task's rules. When only one is dispatched the main task waits for it, so the phone screen is lent to it;
            // several dispatched side by side each get a web tab instead, since there is only one phone screen. Subtasks from a data-source Run can also only see that one small app (design doc section 10.1)
            capabilities = if (parallelChild) setOf("web", "sandbox", MINIAPP) else setOf("phone", "web", "sandbox", MINIAPP),
            parent = parent.id, stepBudget = steps,
            parallelChild = parallelChild, miniappScope = parent.miniappScope)
        val result = host.spawn(child, format)
        val text = result.text.take(limit)
        return ToolExecution(buildJsonObject {
            put("ok", result.phase == ChildPhase.Completed)
            put("goal", goal.take(200))
            put("childRunId", result.id.value)
            put("status", result.phase.name.lowercase())
            put("maxSteps", steps)
            put("result", Untrusted.wrap(text))
            if (result.text.length > limit) {
                put("truncated", true)
                put("fullLength", result.text.length)
            }
        }, observations = listOf(Observation(ObsKind.Reply, text, source = "child", trust = Trust.Untrusted)))
    }

    /** Merge the bodies, and return each item's status and other metadata in the same order. */
    private fun merge(results: List<Pair<String, ToolExecution>>): ToolExecution {
        val okAll = results.all { (_, r) -> r.content["ok"] == JsonPrimitive(true) }
        val text = results.joinToString("\n\n") { (goal, r) ->
            "### ${goal.take(200)}\n${r.observations.firstOrNull()?.text.orEmpty()}"
        }
        return ToolExecution(buildJsonObject {
            put("ok", okAll)
            put("ranInParallel", results.size)
            put("result", Untrusted.wrap(text))
            put("results", JsonArray(results.map { (_, r) -> JsonObject(r.content - "result") }))
        }, observations = results.mapNotNull { it.second.observations.firstOrNull() })
    }

    private fun failure(message: String) = ToolExecution(buildJsonObject {
        put("ok", false)
        put("error", message)
    })
}
