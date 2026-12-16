package com.example.shiina.core.learn.replay

import com.example.shiina.core.net.jsonObjectOrNull
import com.example.shiina.core.action.ActionExecutor
import com.example.shiina.core.action.ActionOutcome
import com.example.shiina.core.action.Origin
import com.example.shiina.core.model.Part
import com.example.shiina.core.run.ManualControl
import com.example.shiina.core.run.SKIPPED_FOR_NEW_MESSAGE
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import com.example.shiina.core.safety.gate.TargetAppRestoreFailed
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import com.example.shiina.core.screen.uistate.interfaces
import com.example.shiina.core.tool.ToolDispatcher
import com.example.shiina.core.screen.map.ScreenGraph
import com.example.shiina.core.screen.map.ScreenMapRender
import com.example.shiina.core.screen.map.ScreenRecognizer
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.math.hypot
import com.example.shiina.core.tool.Verb

sealed interface ReplayOutcome {
    /** The number of steps completed (or verified). */
    val done: Int

    data class Completed(override val done: Int) : ReplayOutcome
    /**
     * [executed]: step done+1 really executed (the UI may already have changed); rejected before execution (parameters, links, expired ids, app occupied, etc.) is false.
     * [error] is that step's tool-result error code, handed back to the model together with the result.
     */
    data class Diverged(
        override val done: Int, val expected: String, val seen: String, val executed: Boolean = false, val error: String? = null,
        /** Which screen it landed on and where it can go from there (given when a screen graph exists; used for the hand-back wording). */
        val screenMap: String? = null,
        /** This step was not executed, or could not be judged, for environmental reasons (the user is using this app, another task occupies it, the screen cannot be read, the page is still loading before the action, ...): this does not say the route itself mismatches. */
        val blocked: Boolean = false,
    ) : ReplayOutcome
    /** The next step is irreversible (or unclear), so stop before it and hand back to the model for the normal confirmation flow. */
    data class StoppedForConfirmation(override val done: Int) : ReplayOutcome
}

/**
 * Replay a route step by step without calling the model. Each step: lock-screen gate -> read screen -> lightweight check (foreground package, pre-action anchor, unique selector match) ->
 * execute via [ActionExecutor] (stop as soon as the guard warns; irreversible or unclear steps also stop -- replay never assumes the user has agreed) -> verify the change after the action.
 * Stop and hand back to the model at any mismatch. Typed text comes only from fixed text in the route and slot values from this turn's original words.
 */
class Replayer(
    private val tools: ToolDispatcher,
    private val executor: ActionExecutor,
    private val gate: suspend () -> Unit,
    private val sink: RunSink,
    private val clock: () -> Long = System::currentTimeMillis,
    /** This app's screen graph (when present, check against the graph; otherwise fall back to the current state). */
    private val graph: ScreenGraph? = null,
) {
    private var seq = 0

    suspend fun run(choice: RouteChoice): ReplayOutcome {
        val steps = choice.route.steps
        val total = steps.size
        fun event(i: Int, matched: Boolean, detail: String) =
            emit(RunEvent.Replay(clock(), choice.route.id, i + 1, total, matched, Redactor.text(detail)))

        for ((i, step) in steps.withIndex()) {
            fun diverged(why: String, seen: String, executed: Boolean = false, error: String? = null, screenMap: String? = null, blocked: Boolean = false): ReplayOutcome {
                event(i, false, why)
                return ReplayOutcome.Diverged(i, describe(step, choice.slots) + " ($why)", seen, executed, error, screenMap, blocked)
            }
            val verb = tools.index[step.tool]?.takeIf { it.routable }?.verb ?: return diverged("not a replayable action", "")
            // When locked or taken away, wait first; after waiting, read the screen, and both checking and execution use that one screen (the execution entry does not wait a second time)
            try { gate() } catch (_: com.example.shiina.core.safety.gate.ScreenRecoveryRequired) {
                return diverged("screen changed during lock; read the current state before continuing", "", blocked = true)
            } catch (e: TargetAppRestoreFailed) {
                return diverged("could not restore the target app", e.message.orEmpty(), error = TargetAppRestoreFailed.CODE, blocked = true)
            }
            var snap = read() ?: return diverged("the screen could not be read", "", blocked = true)
            // The page was still changing while reading and the check did not match: the anchor or target may simply not have appeared yet -- wait for it to settle, re-read, then check again
            if (snap.changedDuringRead && !fits(snap, step, choice.slots)) {
                tools.settle(SETTLE_MS)
                snap = read() ?: return diverged("the screen could not be read", "", blocked = true)
            }
            if (snap.protected) return diverged("the page is protected", PROTECTED_SEEN)
            val seen = summary(snap)
            // After waiting, this screen is still changing (animation, carousels, live video and the like): a failed check does not show the route is wrong, count it as environmental (too many in a row also stops, see RouteReplay)
            val loading = snap.changedDuringRead
            step.before.packageName?.let { if (snap.packageName != it) return diverged("the foreground app is not $it", seen) }
            if (!anchored(snap, step)) return diverged("the page before the action does not match", seen, blocked = loading)

            val args = build(step, choice.slots) ?: return diverged("the slots in the arguments cannot be filled", seen)
            val target = step.target?.let { sel ->
                find(snap, sel, choice.slots) ?: return diverged("the target element is not unique or not found", seen, blocked = loading)
            }
            if (verb == Verb.Tap && target == null) return diverged("the tap has no target to check", seen)
            // Only open links that still exist in the reference material right now: if the material changed, links recorded in the route are no longer allowed
            if (verb == Verb.OpenLink) {
                fun arg(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull
                if (!tools.linkAllowed(arg("action"), arg("uri"), arg("package"))) return diverged("the link is no longer in the reference material", seen)
            }
            val call = target?.let { JsonObject(args + mapOf("ref" to JsonPrimitive(it.ref), "snapshotId" to JsonPrimitive(snap.snapshotId))) } ?: args

            val id = "replay-${++seq}"
            val out = when (val o = executor.run(Part.ToolCall(id, step.tool, call.toString()), Origin.Replay)) {
                is ActionOutcome.Ran -> o
                is ActionOutcome.Refused -> when (o.code) {
                    "guard_stopped" -> return diverged("the action guard stopped the task", seen)
                    "confirmation_required", "confirmation_mismatch" -> {
                        event(i, false, "irreversible action, handed back to the model for confirmation")
                        return ReplayOutcome.StoppedForConfirmation(i)
                    }
                    "target_unresolved" -> return diverged("cannot tell which element the tap would hit", seen)
                    "own_app" -> return diverged("it acts on Shiina itself", seen)
                    // #217: a non-Ui/unattended source replaying to a payment step has its approval policy auto-rejected -- consent will never arrive this turn,
                    // so this is not "waiting for confirmation"; hand back to the model to explain to the user and finish as incomplete.
                    "approval_unavailable" -> return diverged(
                        "this run cannot get approval for a payment step", seen,
                        error = "approval_unavailable",
                    )
                    // The user took over mid-step and moved the screen: this step did not happen, which says nothing about whether the route is right
                    ManualControl.CHANGED -> return diverged("the user took over the screen", seen, error = o.code, blocked = true)
                    // App-access settings do not allow touching this app (or the foreground cannot be recognised), and other refusals: this step did not happen; hand the error code back to the model
                    else -> return diverged("the action was refused", seen, error = o.code)
                }
                is ActionOutcome.Cancelled -> return diverged("cancelled", seen, blocked = true)
            }
            val exec = out.exec
            // Read only one screen after the action: both the route anchor and "whether the expected text appeared" use it
            val fresh = out.seen ?: tools.interfaces.peek()
            val effective = effectiveWrite(verb, exec.content)
            val now = fresh?.let { if (it.protected) PROTECTED_SEEN else summary(it) } ?: seen
            if (exec.outcome != null || exec.content["ok"] != JsonPrimitive(true)) {
                val error = (exec.content["error"] as? JsonPrimitive)?.contentOrNull
                // Rejected before execution (app occupied and the like): this step did not happen, which says nothing about whether the route is right
                val executed = exec.outcome != null || error !in NOT_EXECUTED
                return diverged("the action failed" + error?.let { ": $it" }.orEmpty(), now, executed = executed, error = error,
                    blocked = !executed && error in BLOCKED_BEFORE)
            }
            val shown = fresh?.elements?.map { it.name.trim() }?.toSet().orEmpty()
            val landed = exec.content["changed"] == JsonPrimitive(true) || exec.content["verification"] == JsonPrimitive("match") ||
                (effective && verb in OPENS) ||
                step.after.texts.any { it in shown }
            if (!landed) return diverged("no expected change after the action", now, executed = true)
            // Screen-graph check: changed=true can still land on the wrong screen; recognise the landing screen and compare it with the expected one; on a wrong landing re-read once (the screen may not have caught up with navigation during a transition), and only hand back if still wrong
            val g = graph
            if (g != null && step.after.texts.isNotEmpty()) {
                val expected = ScreenRecognizer.identify(step.after.texts.toSet(), g.nodes())
                if (expected != null) {
                    var landedId = fresh?.let { ScreenRecognizer.identify(RouteAnchors.texts(it).toSet(), g.nodes())?.id }
                    if (landedId != expected.id) {
                        val retry = tools.interfaces.peek()
                        landedId = retry?.let { ScreenRecognizer.identify(RouteAnchors.texts(it).toSet(), g.nodes())?.id }
                        if (landedId != expected.id) {
                            val pos = ScreenMapRender.renderPosition(g, landedId)
                            return diverged("landed on a different screen", pos.ifEmpty { now }, executed = true, screenMap = ScreenMapRender.renderMap(g, landedId))
                        }
                    }
                }
            }
            event(i, true, describe(step, choice.slots))
        }
        return ReplayOutcome.Completed(total)
    }

    /** Pre-action anchor: at least two segments of the recorded text (or all of them when there are fewer than two) are still present. */
    private fun anchored(s: ScreenSnapshot, step: RouteStep): Boolean {
        val names = s.elements.map { it.name.trim() }.toSet()
        return step.before.texts.count { it in names } >= minOf(2, step.before.texts.size)
    }

    /** This screen matches this step: foreground app, pre-action anchor, and target element (when there is one) all match. */
    private fun fits(s: ScreenSnapshot, step: RouteStep, slots: List<String>): Boolean =
        (step.before.packageName == null || s.packageName == step.before.packageName) && anchored(s, step) &&
            (step.target == null || find(s, step.target, slots) != null)

    private suspend fun read(): ScreenSnapshot? = try {
        // Read the screen that the route is currently on (the screen of the most recent action step)
        val dump = tools.index.nameOf(Verb.ListElements, tools.surface)!!
        val r = tools.executeRead(Part.ToolCall("replay-read-${++seq}", dump, "{}"), 0)
        (r.content["snapshotId"] as? JsonPrimitive)?.contentOrNull?.let { tools.interfaces.snapshotFor(tools.declared(dump), JsonObject(mapOf("snapshotId" to JsonPrimitive(it)))) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** Strip ids; replace every `{n}` in each string parameter with its slot value. A slot number out of range, or a slot in a non-string parameter, is null. */
    private fun build(step: RouteStep, slots: List<String>): JsonObject? {
        val o = Json.jsonObjectOrNull(step.argsJson) ?: return null
        val out = mutableMapOf<String, JsonElement>()
        for ((k, v) in o) {
            if (k == "ref" || k == "snapshotId" || k == "target") continue
            out[k] = when {
                v is JsonPrimitive && v.isString -> JsonPrimitive(fill(v.content, slots) ?: return null)
                SLOT.containsMatchIn(v.toString()) -> return null
                else -> v
            }
        }
        return JsonObject(out)
    }

    /**
     * Find the unique target in the current screen by selector. An empty name does not compare names; `{n}` is replaced with slot values first.
     * Unique when recorded but more than one now: the page is no longer as it was then (e.g. a same-named item was added to a list), so do not accept it.
     * Not unique even when recorded: take the one with the same index, and only accept it if it is within 15% of the screen width of its recorded position.
     */
    private fun find(s: ScreenSnapshot, sel: Selector, slots: List<String>): UiElement? {
        val name = fill(sel.name, slots) ?: return null
        val same = s.elements.filter { it.role == sel.role && it.resourceId == sel.resourceId && (name.isEmpty() || it.name.trim() == name) }
        if (same.size == 1) return same.single()
        if (same.isEmpty() || sel.uniqueAtRecord || sel.bounds.size != 4) return null
        fun near(e: UiElement) = e.bounds.size == 4 && hypot(cx(e.bounds) - cx(sel.bounds), cy(e.bounds) - cy(sel.bounds)) <= NEAR
        val pick = same.getOrNull(sel.ordinal)?.takeIf(::near) ?: return null
        return pick.takeIf { same.count(::near) == 1 }
    }

    private fun cx(b: List<Int>) = (b[0] + b[2]) / 2.0
    private fun cy(b: List<Int>) = (b[1] + b[3]) / 2.0

    private fun summary(s: ScreenSnapshot): String =
        "${s.packageName ?: "unknown app"}: " + s.elements.map { it.name.trim() }.filter { it.isNotEmpty() }.distinct().take(8).joinToString(", ")

    private fun emit(e: RunEvent) {
        try { sink.event(e) } catch (x: CancellationException) { throw x } catch (x: Exception) { /* A recording failure must not affect replay */ }
    }

    companion object {
        /** These errors were rejected before the action executed; the UI was not touched. */
        private val NOT_EXECUTED = setOf(
            "invalid_arguments", "unknown_tool", "invalid_link", "link_unresolved", "ref_expired", "app_in_use_by_other_task",
            "app_wait_would_deadlock", "app_wait_timed_out",
            "app_in_use_by_user", "app_not_found", "no_app_open", "confirmation_required", "batch_stopped",
            SKIPPED_FOR_NEW_MESSAGE,
        )

        /**
         * Of these, the environmental ones that say nothing about the route itself mismatch: the user is on their own screen using this app, another task occupies it (waited but never freed),
         * the user interjected before the action. Unlike "app not installed" or "link will not open", these usually clear after a while or on a new request.
         * A mid-step user takeover (manual_control_changed) comes back as a rejection and is recognised separately at the execution point.
         */
        private val BLOCKED_BEFORE = setOf(
            "app_in_use_by_user", "app_in_use_by_other_task", "app_wait_would_deadlock", "app_wait_timed_out",
            SKIPPED_FOR_NEW_MESSAGE,
        )

        /** The screen is still changing while reading: wait at most this long for it to settle before re-reading. */
        private const val SETTLE_MS = 1_500L

        /** 15% of the screen width (0-999 coordinates). */
        private const val NEAR = 150.0
        private const val PROTECTED_SEEN = "a protected page"
        private val SLOT = Regex("\\{(\\d+)\\}")

        /** Replace `{n}` with the nth slot value; a missing slot number is null. */
        internal fun fill(s: String, slots: List<String>): String? {
            var bad = false
            val out = SLOT.replace(s) { m -> slots.getOrNull(m.groupValues[1].toInt() - 1) ?: run { bad = true; "" } }
            return out.takeUnless { bad }
        }

        /** A one-step explanation for the model. */
        fun describe(step: RouteStep, slots: List<String>): String {
            val o = Json.jsonObjectOrNull(step.argsJson)
            val what = listOfNotNull(
                step.target?.name?.let { fill(it, slots) }?.takeIf { it.isNotEmpty() }?.let { "\"$it\"" },
                (o?.get("text") as? JsonPrimitive)?.contentOrNull?.let { fill(it, slots) }?.let { "type \"$it\"" },
                (o?.get("package") as? JsonPrimitive)?.contentOrNull,
                (o?.get("direction") as? JsonPrimitive)?.contentOrNull,
                (o?.get("key") as? JsonPrimitive)?.contentOrNull,
            ).joinToString(" ")
            return if (what.isEmpty()) step.tool else "${step.tool} $what"
        }
    }
}
