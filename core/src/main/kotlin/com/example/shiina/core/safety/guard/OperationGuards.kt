package com.example.shiina.core.safety.guard

import com.example.shiina.core.prompt.Feedback
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.floor

enum class Severity(val wire: String) { Warn("warn"), Stop("stop") }

/**
 * The guard's codes: the emitter, the stop explanations, the stuck advice and the timeline labels all recognise them.
 * [wire] is the name written into tool results and run records; it does not change.
 */
enum class GuardCode(val wire: String) {
    /** The action had no effect (the UI is unchanged after acting). */
    NoProgress("no_progress"),
    /** Returned to the same screen state. */
    SameState("same_state"),
    /** Circling between two or three screen states. */
    StateCycle("state_cycle"),
    /** Several actions in a row never reached a new state (warns only, never stops). */
    NoNewState("no_new_state"),
    /** Reading again and again while the page is unchanged. */
    ReadLoop("read_loop"),
    /** Tools failing consecutively. */
    TooManyFailures("too_many_failures"),
    /** The same sandbox command repeated verbatim still fails (see SandboxGuard). */
    SandboxLoop("sandbox_loop");

    companion object {
        /** Recognises by [wire]; null for a name written by an older or newer version. */
        fun of(wire: String?): GuardCode? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * One guard verdict. A warning ([Severity.Warn]) carries a [nudge]: a passage saying where it is stuck and offering ways out (sent to the model); a stop carries none.
 */
data class GuardVerdict(val code: GuardCode, val severity: Severity, val evidence: JsonObject, val nudge: String? = null) {
    fun toJson(): JsonObject = buildJsonObject {
        put("code", code.wire); put("severity", severity.wire); put("evidence", evidence)
        nudge?.let { put("nudge", it) }
    }
}

/** Stable serialization with sorted keys, so argument order does not affect the signature. */
private fun stable(e: JsonElement): String = when (e) {
    is JsonObject -> e.keys.sorted().joinToString(",", "{", "}") { "${JsonPrimitive(it)}:${stable(e[it]!!)}" }
    is JsonArray -> e.joinToString(",", "[", "]") { stable(it) }
    else -> e.toString()
}

private fun num(e: JsonElement?): Double? = (e as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

private val SWIPE_KEYS = listOf("startX", "startY", "endX", "endY")

/** Action signature: ignores reason, coordinates rounded to 50, swipes record only direction. */
fun actionSignature(tool: String, args: JsonObject): String {
    val n = args.toMutableMap()
    n.remove("reason")
    val x = num(n["x"]); val y = num(n["y"])
    if (x != null && y != null) {
        n["x"] = JsonPrimitive(floor(x / 50).toLong())
        n["y"] = JsonPrimitive(floor(y / 50).toLong())
    }
    val s = SWIPE_KEYS.map { num(n[it]) }
    if (s.all { it != null }) {
        val dx = s[2]!! - s[0]!!; val dy = s[3]!! - s[1]!!
        val vertical = abs(dy) >= abs(dx)
        n["swipeDirection"] = JsonPrimitive("${if (vertical) "V" else "H"}${if ((if (vertical) dy else dx) < 0) "-" else "+"}")
        SWIPE_KEYS.forEach { n.remove(it) }
    }
    return "$tool|${stable(JsonObject(n))}"
}

/**
 * Per-task operation guard. It warns and finally stops only when actions truly have no effect, repeated reads bring nothing new, or tools fail consecutively.
 * Identical taps/scrolls and already-seen screen fingerprints do not by themselves mean stagnation; a new page or new read content clears the no-progress counts.
 */
class OperationGuards(private val stepBudget: Int? = null) {

    private var frameId: String? = null
    private var frameHash: Long? = null
    private var acted = false
    /** The previous action already recorded its "had an effect" verdict from its reported effect: the following screen is not counted again by fingerprint. */
    private var effectNoted = false

    /** Consecutive actions with no effect. */
    private var unchanged = 0
    private var unchangedWarnedAt = 0
    /** Within one no-effect run, how many of them were taps made when the tree exposed no operable position; scrolling alone to the bottom does not borrow this evidence to stop early. */
    private var treeBlindActions = 0

    /** Every screen state reached (element-table fingerprints). */
    private val seenStates = HashSet<Long>()
    /** Since the last new state, return counts per state and the thresholds already warned to. */
    private val visits = HashMap<Long, Int>()
    private val visitsWarnedAt = HashMap<Long, Int>()
    /** States seen in sequence (adjacent ones differ), the most recent few. */
    private val trail = ArrayDeque<Long>()
    private var cycleWarnedAt = 0
    /** Actions done since the last new state was reached. */
    private var sinceNewState = 0
    private var sinceNewWarnedAt = 0

    /** Task counts; [epoch] increases on every screen change, voiding all read counts from before it. */
    private val reads = GuardScope(canStop = true)
    /** Content read across pages is remembered; returning to a page does not count old content as new progress. */
    private val taskReads = HashSet<Long>()
    private var epoch = 0

    private var consecutiveFailures = 0
    private var unrecoverableFailures = 0
    /** Failures per tool since that tool last succeeded: a success of an unrelated tool (e.g. re-reading a skill between two failed saves) must not reset the failing tool's count, or an alternating fail/read loop never trips the breaker. */
    private val failuresByTool = HashMap<String, Int>()
    private val recentFailures = ArrayDeque<JsonObject>()

    var stop: GuardVerdict? = null
        private set
    val unchangedFrames: Int get() = unchanged
    var progressVersion: Long = 0
        private set

    /** Warnings attach where it is stuck (the guard.<code> entry, filled with [count]) and the ways out; stops attach none. */
    private fun verdict(code: GuardCode, severity: Severity, evidence: JsonObject, count: Int, waysOut: Boolean = true, period: Int? = null): List<GuardVerdict> {
        val nudge = if (severity == Severity.Warn) listOfNotNull(
            if (period != null) Feedback.format(LEADS.getValue(code), "count" to count, "states" to period) else Feedback.format(LEADS.getValue(code), "count" to count),
            Feedback["guard.ways_out"].takeIf { waysOut },
        ).joinToString(" ") else null
        val v = GuardVerdict(code, severity, evidence, nudge)
        if (severity == Severity.Stop) stop = v
        return listOf(v)
    }

    private fun <T> ArrayDeque<T>.pushCapped(v: T, cap: Int = 10) { addLast(v); if (size > cap) removeFirst() }

    /** An action that will change the UI is about to run. */
    fun noteAction() {
        acted = true
        effectNoted = false
        sinceNewState += 1
    }

    /**
     * The reported actual effect (effect kind, see core.uistate.EffectKind): no_effect counts one "no effect";
     * an obvious change, an app switch or a page change restarts the count; even small local changes restart it.
     * Within one no-effect run, two [treeBlind] taps warn first, and the third in total stops: with not even a visible change on screen,
     * hidden state can be neither checked through the control tree nor probed by endlessly trying coordinates. A single empty-tree evidence still follows the ordinary ladder,
     * and does not treat earlier unrelated effects like scrolling to the bottom as proof of "injection unresponsive".
     */
    fun effect(kind: String, treeBlind: Boolean = false): List<GuardVerdict> {
        effectNoted = true
        when (kind) {
            NO_EFFECT -> {
                unchanged += 1
                if (treeBlind) treeBlindActions += 1
            }
            else -> { resetNoEffect(); return emptyList() }
        }
        return noProgress()
    }

    private fun resetNoEffect() {
        unchanged = 0
        unchangedWarnedAt = 0
        treeBlindActions = 0
    }

    private fun noProgress(): List<GuardVerdict> {
        if (treeBlindActions >= 2) {
            return verdict(GuardCode.NoProgress, if (unchanged >= 3) Severity.Stop else Severity.Warn, buildJsonObject {
                put("unchanged", unchanged); put("treeBlind", true); put("treeBlindActions", treeBlindActions)
            }, unchanged)
        }
        val rung = GuardRules.climb(unchanged, GuardRules.NO_EFFECT_LADDER, unchangedWarnedAt, canStop = true) ?: return emptyList()
        unchangedWarnedAt = rung.threshold
        return verdict(GuardCode.NoProgress, rung.severity, buildJsonObject { put("unchanged", unchanged) }, unchanged)
    }

    /**
     * The model received a screen (a screen read, or one carried in an action result); [hash] is its fingerprint. Only "after acting, the screen is still the same" counts as no effect
     * ( * (actions that already reported an effect are not counted twice); merely looking repeatedly does not count. Which state the action reached also feeds the same-state, loop and never-new-state rules.
     */
    fun frame(id: String, hash: Long): List<GuardVerdict> {
        if (frameId == id) return emptyList()
        val same = frameHash == hash
        val didAct = acted
        val noted = effectNoted
        acted = false
        effectNoted = false
        frameId = id
        frameHash = hash
        val out = mutableListOf<GuardVerdict>()
        if (!same) {
            pageChanged()
            if (trail.lastOrNull() != hash) {
                trail.addLast(hash)
                while (trail.size > TRAIL_KEEP) trail.removeFirst()
            }
            if (seenStates.add(hash)) progress() else out += arrived(hash)
            out += cycle()
        }
        if (didAct && !noted) {
            if (same) { unchanged += 1; out += noProgress() } else resetNoEffect()
        }
        // // The old screen alone cannot prove failure; only warn the model to judge whether there is new content or to change route.
        if (didAct) out += noNewState()
        return out
    }

    /** After acting, it returned to a state already reached. While looping, [cycle] speaks instead; not repeated here. */
    private fun arrived(hash: Long): List<GuardVerdict> {
        val n = (visits[hash] ?: 1) + 1
        visits[hash] = n
        if (GuardRules.cycle(trail.toList()) != null) return emptyList()
        val rung = GuardRules.climb(n, GuardRules.sameStateLadder(stepBudget), visitsWarnedAt[hash] ?: 0, canStop = true) ?: return emptyList()
        visitsWarnedAt[hash] = rung.threshold
        return verdict(GuardCode.SameState, rung.severity, buildJsonObject { put("visits", n) }, n)
    }

    private fun cycle(): List<GuardVerdict> {
        val c = GuardRules.cycle(trail.toList())
        if (c == null) { cycleWarnedAt = 0; return emptyList() }
        val rung = GuardRules.climb(c.rounds, GuardRules.cycleLadder(stepBudget), cycleWarnedAt, canStop = true) ?: return emptyList()
        cycleWarnedAt = rung.threshold
        return verdict(GuardCode.StateCycle, rung.severity, buildJsonObject { put("states", c.period); put("rounds", c.rounds) }, c.rounds, period = c.period)
    }

    private fun noNewState(): List<GuardVerdict> {
        val rung = GuardRules.climb(sinceNewState, GuardRules.noNewStateLadder(stepBudget), sinceNewWarnedAt, canStop = false) ?: return emptyList()
        sinceNewWarnedAt = rung.threshold
        return verdict(GuardCode.NoNewState, rung.severity, buildJsonObject { put("actions", sinceNewState) }, sinceNewState)
    }

    /**
     * One screen read / web read / page script: repeated reads while the screen is unchanged and no effective action was done read nothing new (what is sought is not on this page).
     * [fresh]  * [fresh] true means this read got content not read before (e.g. reading the whole page from a new starting point); not a re-read.
     * Switching tools or scripts to read still counts: the page is unchanged, so the answer is what the page already shows.
     * [window]  * When [window] is given, count separately inside it (reads within one page-script call) without touching the task counts.
     */
    fun read(tool: String, fresh: Boolean, window: GuardScope = reads, fingerprint: Long? = null): List<GuardVerdict> {
        if (fresh) {
            if (fingerprint == null || taskReads.add(fingerprint)) progress()
            return emptyList()
        }
        window.sync(epoch)
        window.rereads += 1
        val n = window.rereads
        val rung = GuardRules.climb(n, GuardRules.REREAD_LADDER, window.warnedAt, window.canStop) ?: return emptyList()
        window.warnedAt = rung.threshold
        return verdict(GuardCode.ReadLoop, rung.severity, buildJsonObject {
            put("tool", tool); put("rereadsOfUnchangedPage", n)
        }, n)
    }

    /** Whether this read is the first read of its result since the screen last changed. */
    fun firstSeen(fingerprint: Long, window: GuardScope = reads): Boolean {
        window.sync(epoch)
        return window.seen.add(fingerprint)
    }

    /** The screen changed (or an effective action was done): what was read before no longer counts (all read counts void together). */
    fun pageChanged() {
        epoch += 1
    }

    private fun progress() {
        progressVersion += 1
        resetNoEffect()
        sinceNewState = 0
        sinceNewWarnedAt = 0
        if (stop?.code == GuardCode.NoProgress || stop?.code == GuardCode.ReadLoop) stop = null
    }

    fun result(tool: String, content: JsonObject, neutral: Boolean = false): List<GuardVerdict> {
        val ok = (content["ok"] as? JsonPrimitive)?.booleanOrNull
        val countsAsFailure = (content["counts_as_failure"] as? JsonPrimitive)?.booleanOrNull
        if (neutral || countsAsFailure == false) {
            // Bookkeeping results that explicitly do not count as failures reset all failure accounting (legacy semantics).
            consecutiveFailures = 0
            unrecoverableFailures = 0
            failuresByTool.clear()
            return emptyList()
        }
        if (ok != false) {
            // A success ends the consecutive run and clears only its own tool's count; other tools' failure counts survive.
            consecutiveFailures = 0
            unrecoverableFailures = 0
            failuresByTool.remove(tool)
            return emptyList()
        }
        val recoverable = (content["recoverable"] as? JsonPrimitive)?.booleanOrNull != false
        consecutiveFailures += 1
        val toolFailures = (failuresByTool[tool] ?: 0) + 1
        failuresByTool[tool] = toolFailures
        if (!recoverable) unrecoverableFailures += 1
        recentFailures.pushCapped(buildJsonObject {
            put("tool", tool); put("recoverable", recoverable)
            (content["error"] as? JsonPrimitive)?.takeIf { it.isString }?.let { put("error", it.content) }
        })
        // The ladder climbs on whichever is worse: failures in a row overall, or this tool's failures since its last success.
        val effective = maxOf(consecutiveFailures, toolFailures)
        val severity = GuardRules.failures(effective, unrecoverableFailures) ?: return emptyList()
        return verdict(GuardCode.TooManyFailures, severity, buildJsonObject {
            put("consecutive", effective)
            put("tool", tool)
            put("toolFailures", toolFailures)
            put("unrecoverable", unrecoverableFailures)
            put("recent", JsonArray(recentFailures.toList().takeLast(5)))
        }, effective, waysOut = effective >= GuardRules.FAILURE_WAYS_OUT || unrecoverableFailures > 0)
    }

    private companion object {
        const val NO_EFFECT = "no_effect"
        /** How many recent states to remember (enough to spot the longest loop safety net). */
        const val TRAIL_KEEP = 64

        /** The opening clause of each warning saying where it is stuck (prompts/feedback/tools.md). */
        val LEADS = mapOf(
            GuardCode.NoProgress to "guard.no_progress", GuardCode.SameState to "guard.same_state",
            GuardCode.StateCycle to "guard.state_cycle", GuardCode.NoNewState to "guard.no_new_state",
            GuardCode.ReadLoop to "guard.read_loop", GuardCode.TooManyFailures to "guard.too_many_failures",
            GuardCode.SandboxLoop to "guard.sandbox_loop",
        )
    }
}

/**
 * One counting segment: recent action signatures (repeated operations), fingerprints of results read, and counts of unchanged pages re-read.
 * [canStop]  * With [canStop] false it warns at most, never stops the task. Read counts void and recount when the screen changes ([OperationGuards.pageChanged]).
 */
class GuardScope(val canStop: Boolean) {
    internal val seen = HashSet<Long>()
    internal var rereads = 0
    internal var warnedAt = 0
    private var epoch = 0

    internal fun sync(now: Int) {
        if (now == epoch) return
        epoch = now
        seen.clear(); rereads = 0; warnedAt = 0
    }
}
