package com.example.shiina.core.agent

import com.example.shiina.core.safety.guard.OperationGuards
import com.example.shiina.core.safety.guard.GuardVerdict
import com.example.shiina.core.screen.observation.Place
import com.example.shiina.core.screen.observation.tag
import com.example.shiina.core.action.ActionExecutor
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

// Agent loop: execution of a batch of tool calls and result events
/**
 * Execute one do_steps: the whole batch counts as one step toward the step cap, and each sub-step counts as one action for the guard and the run record (recorded by [BatchRunner]).
 * When the batch stops, the next step goes back to the main model. A non-null return means the task ends here.
 */
internal suspend fun AgentLoop.batch(
    first: Part.ToolCall, calls: ReplyCalls, history: MutableList<Message>, specs: List<ToolSpec>, guards: OperationGuards,
    executor: ActionExecutor, track: StepTrack, eachLoop: EachLoopDetector, step: Int, note: String, tool: String?, reason: String?, narration: String?,
    recordReply: (String?) -> Unit, app: (Place) -> Unit, steerWaiting: () -> Boolean,
    noteVerdicts: (BatchStep, ToolExecution?, List<GuardVerdict>) -> String?,
): TaskState? {
    // A batch breaks a streak of one-by-one work (exactly the direction the reminder wants): reset the consecutive count and start over
    eachLoop.reset()
    // Tools from a folded group can also go into a batch (executed as usual like single steps, expanding their group)
    val (parsed, problem) = BatchRunner.parse(first.argsJson, tools.definitions().map { it.name }.toSet(), tools.batchable())
    // A batch runs on one display only: a batch mixing two displays is not run
    val mixed = parsed?.let { BatchRunner.mixedSurface(it, tools::surfaceOf) }
    val steps = parsed.takeIf { mixed == null }
    val running = TaskState.Running(step, note, tool, steps?.let { RunProgress.Batch(it.size) }, reason, narration,
        subStatus = (_state.value as? TaskState.Running)?.takeIf { it.step == step }?.subStatus)
    if (steps != null) _state.value = running
    val started = now()
    var runner: BatchRunner? = null
    val exec = if (steps == null) ToolExecution(buildJsonObject {
        put("ok", false); put("error", if (mixed != null) "mixed_surface" else "invalid_arguments"); put("message", mixed ?: problem); put("recoverable", true)
    }) else {
        gateState = running
        runner = BatchRunner(tools, guards, executor, noteVerdicts = noteVerdicts, steerWaiting = steerWaiting)
        runner.run(steps, first.id, step)
    }
    val durationMs = now() - started
    val isError = exec.content["ok"] != JsonPrimitive(true)
    history += calls.results(Part.ToolResult(first.id, ScreenElementTable.text(exec.content, flags.tablesAtBirth && !isError), isError, exec.observations.map { it.tag }))
    // After the batch finishes (or stops), give the model a current element list; attach an image only when element information is insufficient.
    if (steps != null && ranAnyStep(exec.content)) {
        tools.lookNow()?.let { v ->
            history += Message(Role.User, listOfNotNull(Part.Text(batchViewNote(ScreenElementTable.text(v.content, flags.tablesAtBirth))), v.image?.let { tools.modelImage(it, v.imageId) }), Author.Shiina)
        }
    }
    recordReply(BatchRunner.redactArgs(first.argsJson))
    val picture = exec.frame
    val shotId = picture?.let { executor.recorder.nextShot() }
    // Time spent waiting for the UI after a sub-step goes into a separate tally, counted as waiting in the summary
    emit(RunEvent.ToolResult(now(), step, first.name, RunEvent.clipResult(Redactor.text(exec.content.toString())), exec.changed, shotId, durationMs,
        waitMs = runner?.waitedMs ?: 0, callId = first.id))
    val currentPlace = exec.place
    currentPlace?.let(app)
    // Needing confirmation is not a failure (like a blocked single step, it does not enter failure circuit-breaking), but likewise goes to the main model
    // A batch stopped for a new steer likewise does not count as failure
    val confirm = exec.content["error"] == JsonPrimitive("confirmation_required") || exec.content["reason"] == JsonPrimitive(BatchRunner.NEW_MESSAGE)
    track.after(tools.verb(first.name), !isError || confirm, runner?.verdicts?.isNotEmpty() == true || exec.content["advice"] != null, exec.changed, false, currentPlace?.name)
    // Batch stopped (review failed, confirmation needed): the next step goes to the main model
    if (isError) track.markRecovery()
    if (picture != null && shotId != null) {
        record { sink.media(activeRunId, shotId, picture) }
        media.getOrPut(step) { mutableListOf() } += shotId
        emit(RunEvent.Media(now(), shotId, step, RunEvent.placeLabel(currentPlace)))
    }
    return guards.stop?.let(StopRules::guard)
}

internal fun AgentLoop.previewFor(step: Int): ((String) -> Unit)? = if (!streamReplies) null else { raw ->
    val preview = CompletionPlanBlock.visible(raw)
    val current = _state.value as? TaskState.Running
    // After withdrawal the network thread may still deliver a segment: do not show it, lest the screen show more than history has
    if (current?.step == step && interruptedStep != step) _state.value = current.copy(preview = preview.takeIf(String::isNotEmpty))
}

/** At least one sub-step in the do_steps result actually executed (unexecuted stop items are marked executed=false). */
internal fun AgentLoop.ranAnyStep(content: JsonObject): Boolean =
    (content["steps"] as? JsonArray)?.any { (it as? JsonObject)?.get("executed") != JsonPrimitive(false) } == true

/** Things recorded separately in the run record from results: reported barriers (for evaluation attribution by barrier class; bad-parameter rejections do not count), personal skills viewed, and memories saved. */
internal fun AgentLoop.noteResultEvents(verb: Verb?, content: JsonObject) {
    if (verb == Verb.HandleObstacle && content["ok"] == JsonPrimitive(true)) {
        (content["kind"] as? JsonPrimitive)?.contentOrNull?.let { emit(RunEvent.Barrier(now(), it)) }
    }
    GuideRecommender.viewedPersonal(verb, content)?.let { emit(RunEvent.SkillUsed(now(), it, "viewed")) }
    if (verb == Verb.MemorySave && content["ok"] == JsonPrimitive(true)) emit(RunEvent.MemorySaved(now(),
        content["id"]?.jsonPrimitive?.content ?: "", content["kind"]?.jsonPrimitive?.content ?: "", content["status"]?.jsonPrimitive?.content ?: ""))
}

/** While an MCP call is in progress, tag Running with the connector name, and clear it at the end (including failure and cancellation); the caller invokes the returned closure in finally. */
internal fun AgentLoop.showMcpCall(connector: String): () -> Unit {
    val before = _state.value
    if (before !is TaskState.Running) return {}
    val calling = before.copy(mcpConnector = connector)
    _state.compareAndSet(before, calling)
    return { _state.compareAndSet(calling, before) }
}
