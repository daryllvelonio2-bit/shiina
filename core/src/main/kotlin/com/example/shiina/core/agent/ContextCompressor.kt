package com.example.shiina.core.agent

import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.model.TokenEstimate
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import com.example.shiina.core.tool.ToolIndex
import com.example.shiina.core.tool.Verb

/** [estimate]: rough token estimate of [messages] (uncalibrated), compared with actual usage after sending. [rewritten]: whether this time rewrote the request prefix. */
data class Compressed(
    val messages: List<Message>,
    val foldedSteps: Int,
    val estimate: Int = TokenEstimate.of(messages),
    val rewritten: Boolean = false,
)

/**
 * Requests are partitioned for caching: zone 0 system prompt and tools (fixed within a task) -> zone 1 opening context (written once) -> zone 2 history (append-only) -> zone 3 tail
 * (this step's result, image, runtime state). Providers cache by prefix, so sent messages are normally resent verbatim.
 *
 * Compact only once when the whole request size ([UsageMeter]: latest actual usage + estimates since) crosses the trigger ([ContextLimits.trigger]):
 * first shorten old results and old images before the most recent [keepRecent] tool round trips
 * ([HistoryPruner.prune]); if still over, fold those round trips into one deterministic "previous steps" summary (no model call); task original words, steers, and reference material,
 * together with handover and follow-up round trips, are never folded. Compaction must get below [ContextLimits.target] (or the smallest achievable level),
 * later requests = this compaction's result + messages appended after, append-only, until crossing the trigger again (after compaction it grows by at least one [ContextLimits.margin] before re-triggering).
 * Round trips are deleted whole, keeping call/result pairing always complete.
 * Returns copies only; the caller's full history is unchanged. One instance per task; state tracked separately per context size.
 *
 * Each folded step writes one "action -> outcome" line in the summary, followed by what the model said that step and the key points read (text excerpts from tool results),
 * key points together within a total budget by context size ([noteBudget]), so long tasks like page-by-page collection and price comparison still show what was read after folding.
 * [diffScreens]: action results carry diff screens (inlineScreen).
 */
class ContextCompressor(
    /** Look up the action a tool call performed, by tool name. */
    private val tools: ToolIndex,
    private val keepRecent: Int = 12,
    private val diffScreens: Boolean = false,
    private val triggerOverride: Int? = null,
    /** Round-count trigger: when live tool round trips exceed [keepRecent] + [foldEvery], fold the earliest into the summary (null = size only, as now). */
    private val foldEvery: Int? = null,
    /** Reply cap stated in model capability data ([Capabilities.maxOutputTokens]); context reserves output space by it, see [ContextLimits.of]. */
    private val maxOutput: Int? = null,
) {
    /** "Actual / estimated" ratio: smoothed on every usage report ([TokenEstimate.calibrated]); it only decides when to compact and to which level, never changing sent content. */
    private var observed: Double? = null
    /**
     * Ratio multiplying estimates. Actual usage only raises this conservative floor; later increments are never estimated lower:
     * Ordinary prompts use fewer tokens per character, but punctuation-dense JSON appended later need not share that character/token ratio.
     */
    internal val scale: Double get() = observed?.coerceAtLeast(UNCALIBRATED_SCALE) ?: UNCALIBRATED_SCALE

    /** Last compaction: the full-history prefix it covered [covered], the result [base] (rough estimate [estimate]); [aggressive]: compacted at the model-reported-too-long level. */
    private class View(val covered: List<Message>, val base: List<Message>, val folded: Int, val aggressive: Boolean) {
        val estimate = TokenEstimate.of(base)
    }
    private val views = HashMap<Int, View>()

    /** After a request is sent: [estimated] is this request's rough estimate (including fixed overhead), [actual] is the provider-reported input tokens. */
    fun calibrate(estimated: Int, actual: Int) {
        observed = TokenEstimate.calibrated(observed, estimated, actual)
    }

    /** New task: compaction state cleared (calibration ratio kept, same model). */
    fun forget() = views.clear()

    private fun tokens(ms: List<Message>) = TokenEstimate.of(ms) * scale

    /** Messages that will actually be sent after the last compaction (full history when never compacted); the caller sizes the current context from this. */
    fun current(history: List<Message>, contextTokens: Int): List<Message> =
        sent(valid(views[contextTokens], history), history)

    /**
     * [currentTokens]: whole-request size (including fixed overhead, see [UsageMeter]); when null, estimate [current] plus [fixedOverhead] in full. Compacts only past the trigger.
     * [aggressive]: the model already reported context too long; ignore estimates and compact once keeping only the latest [AGGRESSIVE_KEEP] round trips (append-only afterwards).
     * [fixedOverhead]: estimate of what is sent every time but not in [history] (base prompt, tool definitions), before the ratio;
     * used only when estimating the whole request and how much room messages have; the trigger itself does not subtract it.
     * [maxImages]: images a provider accepts per request at most (sent images normally stay; only past this cap are the earliest replaced by placeholders).
     */
    fun compress(
        history: List<Message>,
        contextTokens: Int,
        currentTokens: Int? = null,
        aggressive: Boolean = false,
        fixedOverhead: Int = 0,
        maxImages: Int = Int.MAX_VALUE,
    ): Compressed {
        val limits = ContextLimits.of(contextTokens, triggerOverride, maxOutput)
        val last = views[contextTokens]
        val view = valid(last, history)
        val sent = sent(view, history)
        val size = currentTokens ?: UsageMeter.of(sent, fixedOverhead, scale)
        // Hysteresis: after compaction it must grow by at least one margin before compacting again, so history that cannot get below the trigger is not compacted every step either; but never past the usable window, past which every step must compact
        val trigger = view?.let {
            maxOf(limits.trigger, UsageMeter.estimate(it.estimate + fixedOverhead, scale) + limits.margin).coerceAtMost(limits.usable)
        } ?: limits.trigger
        val compact = (last != null && view == null) || (aggressive && view?.aggressive != true) || size > trigger
        // Round-count trigger: only to control history length. When size is not over and the model has not reported too-long, fold only the earliest excess round trips into the summary (see [foldEvery]);
        // size/too-long still follow the ladder below. After round-triggered compaction history returns to keepRecent turns, then appends only, folding again once foldEvery more turns accumulate (sawtooth, not every step).
        val roundOver = foldEvery != null && toolRounds(sent) > keepRecent + foldEvery
        if (!compact && !roundOver) return Compressed(HistoryPruner.limitImages(sent, maxImages), view?.folded ?: 0)
        val next = if (compact) compact(history, limits, fixedOverhead, aggressive) else foldToRecent(history, limits)
        views[contextTokens] = next
        return Compressed(HistoryPruner.limitImages(next.base, maxImages), next.folded, rewritten = true)
    }

    /**
     * The model reported context too long: recompress aggressively once from the full history (even if history grew again since the last aggressive compaction).
     * Swap in and return true only when the result is smaller than what was just sent (the caller resends once); same size means it cannot compress further, return false.
     */
    fun overflow(history: List<Message>, contextTokens: Int, fixedOverhead: Int = 0): Boolean {
        val current = sent(valid(views[contextTokens], history), history)
        val next = compact(history, ContextLimits.of(contextTokens, triggerOverride, maxOutput), fixedOverhead, aggressive = true)
        if (next.estimate >= TokenEstimate.of(current)) return false
        views[contextTokens] = next
        return true
    }

    /** Reuse only when the history segment the compaction covered is unchanged; otherwise recompress (never in the normal flow). */
    private fun valid(v: View?, history: List<Message>) = v?.takeIf { it.covered.size <= history.size && history.subList(0, it.covered.size) == it.covered }

    /** Always a copy: the caller's history will still grow afterwards. */
    private fun sent(view: View?, history: List<Message>) =
        if (view == null) history.toList() else view.base + history.subList(view.covered.size, history.size)

    /**
     * One compaction, light to heavy, taking the first level that brings the whole request below [ContextLimits.target] (the heaviest when none does):
     * shorten only old results before the latest [keepRecent] round trips -> fold them into the summary -> keep only the latest round trip verbatim, shorten and fold the rest,
     * verbatim round trips kept in sequence: [keepRecent], [AGGRESSIVE_KEEP], 1. When the model reported too-long, start at [AGGRESSIVE_KEEP].
     * When even the heaviest level leaves the whole request over [ContextLimits.usable] (the latest results themselves are too large), shorten large results newest-first until it fits.
     * Comparison uses message estimates: target and usable window first subtract fixed overhead (same ratio), counted once.
     */
    private fun compact(history: List<Message>, limits: ContextLimits, fixedOverhead: Int, aggressive: Boolean): View {
        val overhead = UsageMeter.estimate(fixedOverhead, scale)
        val target = limits.target - overhead
        val window = limits.usable - overhead
        val notes = noteBudget(limits)
        val ladder = sequence {
            if (!aggressive) {
                val pruned = HistoryPruner.prune(history, tools, HistoryPruner.Cut(keepRecent))
                yield(Compressed(pruned, 0))
                yield(fold(pruned, history, keepRecent, false, notes))
            }
            val last = HistoryPruner.prune(history, tools, HistoryPruner.LAST)
            for (keep in listOfNotNull(keepRecent.takeUnless { aggressive }, AGGRESSIVE_KEEP, 1).distinct()) yield(fold(last, history, keep, aggressive, notes))
        }
        var chosen = Compressed(history, 0)
        for (c in ladder) {
            chosen = c
            if (tokens(c.messages) <= target) break
        }
        if (tokens(chosen.messages) > window) chosen = chosen.copy(messages = HistoryPruner.shrinkOversized(chosen.messages) { tokens(it) <= window })
        // Copy: when nothing was trimmed, chosen may be the caller's still-growing history
        return View(history.toList(), chosen.messages.toList(), chosen.foldedSteps, aggressive)
    }

    /** Round-count control only: size not over, model not reporting too-long - fold the earliest excess round trips into the summary, keeping the latest [keepRecent] verbatim (no target-based whole trimming, no heavier level). */
    private fun foldToRecent(history: List<Message>, limits: ContextLimits): View {
        val pruned = HistoryPruner.prune(history, tools, HistoryPruner.Cut(keepRecent))
        val folded = fold(pruned, history, keepRecent, aggressive = false, noteBudget(limits))
        return View(history.toList(), folded.messages.toList(), folded.foldedSteps, aggressive = false)
    }

    /** Number of model tool-call round trips in a message list (fold summaries have no tool calls and do not count). */
    private fun toolRounds(ms: List<Message>) = ms.count { it.role == Role.Assistant && it.parts.any { p -> p is Part.ToolCall } }

    /** Total character budget for "key points read" in fold summaries: follows the compaction target (only a small part of it, so compaction still works), capped even for large windows. */
    private fun noteBudget(limits: ContextLimits) = (limits.target / NOTE_TARGET_SHARE).coerceIn(0, NOTE_BUDGET_MAX)

    /** [full]: untrimmed full history (parallel to [pruned]); key points come from here. [notes]: total character budget for key points. */
    private fun fold(pruned: List<Message>, full: List<Message>, keep: Int, aggressive: Boolean, notes: Int): Compressed {
        // One round trip = one assistant message plus following messages up to the next assistant message; what precedes is the head (task original words, standards, etc.)
        val starts = pruned.indices.filter { pruned[it].role == Role.Assistant }
        if (starts.isEmpty()) return Compressed(pruned, 0)
        val toolStarts = starts.filter { i -> pruned[i].parts.any { it is Part.ToolCall } }
        if (toolStarts.size <= keep) return Compressed(pruned, 0)
        val cut = toolStarts[toolStarts.size - keep]
        // Action-carried screens: the latest full screen read before the fold boundary is not folded, since kept diffs mostly follow it (diff reads in between were already replaced by placeholders when trimming; aggressive compaction folds them anyway and the dispatcher then sends a full read);
        val rounds = starts.mapIndexed { k, start -> pruned.subList(start, starts.getOrElse(k + 1) { pruned.size }) }
        val screenRounds = rounds.map(::screenKind)
        val before = starts.count { it < cut }
        // when screens in kept round trips are self-contained (see selfContained), the full read before the boundary is not needed
        val anchor = if (aggressive || !diffScreens || selfContained(pruned.subList(cut, pruned.size))) -1
            else (0 until before).lastOrNull { screenRounds[it] == ScreenKind.FULL } ?: -1

        val out = ArrayList<Message>(pruned.subList(0, starts.first()))
        // Split the key-point budget evenly across folded steps; when steps are so many that each gets under [NOTE_STEP_MIN], write key points only for the most recent steps
        val calls = (0 until before).count { rounds[it].first().parts.firstActionCall() != null }
        val perStep = if (calls == 0) 0 else (notes / calls).coerceIn(NOTE_STEP_MIN, NOTE_STEP_MAX)
        val noted = if (calls == 0) 0 else minOf(calls, notes / perStep)
        var ordinal = 0
        // Each run of consecutively folded round trips gets one summary at that run's original position; kept round trips in between separate the runs
        var block: MutableList<String>? = null
        var blockAt = 0
        var folded = 0
        fun closeBlock() {
            block?.takeIf { it.isNotEmpty() }?.let { out.add(blockAt, summary(it)) }
            block = null
        }
        starts.takeWhile { it < cut }.forEachIndexed { k, start ->
            val end = starts.getOrElse(k + 1) { pruned.size }
            val round = pruned.subList(start, end)
            // At most one action executes per turn, but a mis-written task_progress call may sit before it:
            // Judge keeping by the action actually executed, or this turn would be folded together with the user's answer.
            val call = round.first().parts.firstActionCall()
            val withNote = call != null && ordinal++ >= calls - noted
            if (tools.verb(call?.name) in PINNED_VERBS || (anchor >= 0 && k >= anchor && screenRounds[k] != ScreenKind.NONE)) {
                closeBlock()
                out += round
                return@forEachIndexed
            }
            val lines = block ?: mutableListOf<String>().also { block = it; blockAt = out.size }
            out += round.filter { isPinnedContext(it) || it.author == Author.User }.map(ContextBuilder::withoutRuntimeState)
            if (call != null) {
                lines += line(k + 1, call, round)
                if (withNote) lines += note(full.subList(start, end), perStep)
                folded++
            }
        }
        closeBlock()
        out += pruned.subList(cut, pruned.size)
        return Compressed(out, folded)
    }

    private enum class ScreenKind { NONE, FULL, DIFF }

    /** Whether this turn's result has a screen: a full element list from observe/list_elements or screen.full true counts as full; other screens count as diffs. */
    private fun screenKind(round: List<Message>): ScreenKind {
        val verbs = round.flatMap { it.parts }.filterIsInstance<Part.ToolCall>().associate { it.id to tools.verb(it.name) }
        var kind = ScreenKind.NONE
        for (r in round.flatMap { it.parts }.filterIsInstance<Part.ToolResult>()) {
            val obj = (if ("\"elements\":[" in r.content || "\"${ScreenElementTable.KEY}\":[" in r.content || "\"screen\":{" in r.content) parse(r.content) else null) ?: continue
            val screen = obj["screen"] as? JsonObject
            when {
                verbs[r.callId] in OBSERVATIONS && ScreenElementTable.hasRows(obj) -> return ScreenKind.FULL
                screen != null && screen["full"] == JsonPrimitive(true) -> return ScreenKind.FULL
                screen != null -> kind = ScreenKind.DIFF
            }
        }
        return kind
    }

    /**
     * Screens in [kept] are understandable without earlier reads: at least one untrimmed screen exists, and every diff's base (`base`) is among them.
     * Matching bases chain correctly for phone and web separately; placeholder-trimmed screens do not count (the model cannot see their content).
     */
    private fun selfContained(kept: List<Message>): Boolean {
        val ids = HashSet<String>()
        val bases = HashSet<String>()
        for (r in kept.flatMap { it.parts }.filterIsInstance<Part.ToolResult>()) {
            val obj = (if ("\"snapshotId\"" in r.content) parse(r.content) else null) ?: continue
            val screens = listOfNotNull(obj.takeIf(ScreenElementTable::hasRows), obj["screen"] as? JsonObject)
            for (s in screens) {
                (s["snapshotId"] as? JsonPrimitive)?.contentOrNull?.let(ids::add)
                (s["base"] as? JsonPrimitive)?.contentOrNull?.let(bases::add)
            }
        }
        return ids.isNotEmpty() && ids.containsAll(bases)
    }

    private fun summary(lines: List<String>) = notice((listOf(HEADER, SUMMARY_REMINDER) + lines).joinToString("\n"))

    private fun notice(text: String) = Message(Role.User, listOf(Part.Text(ContextBuilder.envelope(ContextKind.Notice, SUMMARY_SOURCE, text))), Author.Shiina)

    /** What the model said this turn. */
    private fun said(round: List<Message>): String? =
        round.first().parts.filterIsInstance<Part.Text>().joinToString(" ") { it.text }.replace('\n', ' ').trim().takeIf { it.isNotEmpty() }

    /**
     * Key points kept for one folded step (at most [budget] characters): what the model said this step, and text read in this step's successful tool results
     * (page bodies, on-screen text, command output...; locating fields like ids and coordinates do not count). Empty when there is none.
     */
    private fun note(round: List<Message>, budget: Int): List<String> {
        val out = ArrayList<String>(2)
        var left = budget
        said(round)?.let { s ->
            val t = cut(s, minOf(SAID_LIMIT, budget / 2))
            out += "  said: $t"
            left -= t.length
        }
        val read = LinkedHashSet<String>()
        for (r in round.flatMap { it.parts }.filterIsInstance<Part.ToolResult>()) {
            if (r.isError) continue
            val obj = parse(r.content)
            if (obj == null) r.content.replace('\n', ' ').trim().takeIf { it.isNotEmpty() }?.let(read::add)
            else if ((obj["ok"] as? JsonPrimitive)?.booleanOrNull != false) collectText(obj, null, read)
        }
        if (read.isNotEmpty() && left > 0) out += "  read: " + cut(read.joinToString(" | "), left)
        return out
    }

    private fun collectText(e: JsonElement, key: String?, out: MutableSet<String>) {
        if (key in NOTE_SKIP_KEYS) return
        when (e) {
            is JsonPrimitive -> if (e.isString) e.content.replace('\n', ' ').trim().takeIf { t -> t.length >= 2 && t.any(Char::isLetterOrDigit) }?.let(out::add)
            is JsonArray -> e.forEach { collectText(it, key, out) }
            is JsonObject -> {
                // Screen element table ([ScreenElementTable]): fields recognised by column name
                val columns = (e["columns"] as? JsonArray)?.map { (it as? JsonPrimitive)?.contentOrNull }
                val rows = e["rows"] as? JsonArray
                if (columns != null && rows != null) rows.forEach { row -> (row as? JsonArray)?.forEachIndexed { i, v -> collectText(v, columns.getOrNull(i), out) } }
                else e.forEach { (k, v) -> collectText(v, k, out) }
            }
        }
    }

    private fun cut(s: String, limit: Int) = if (s.length <= limit) s else s.takeWhole(limit) + "…"

    /** Context kept with round trips when folding (reference material, skills, etc., see [ContextKind.pinned]). */
    private fun isPinnedContext(m: Message) = ContextBuilder.kindOf(m)?.pinned == true


    private fun line(step: Int, call: Part.ToolCall, round: List<Message>): String {
        val target = target(parse(call.argsJson))?.let { "(${clip(it)})" }.orEmpty()
        val result = round.firstNotNullOfOrNull { m ->
            m.parts.firstNotNullOfOrNull { (it as? Part.ToolResult)?.takeIf { r -> r.callId == call.id } }
        }
        // Screen reads leave screenshot ids, still viewable after folding via view_past_screens
        // Screens carried by write results (screen) also have screenshot ids; without a screen, the post-action image id is at the result's top level
        val shot = result?.let { parse(it.content) }?.let { o -> if (tools.verb(call.name) in OBSERVATIONS) o["screenshotId"] else (o["screen"] as? JsonObject)?.get("screenshotId") ?: o["screenshotId"] }
            ?.let { it as? JsonPrimitive }?.contentOrNull?.let { " #$it" }.orEmpty()
        return "Step $step ${clip(call.name)}$target$shot → ${outcome(result)}"
    }

    private fun outcome(r: Part.ToolResult?): String {
        r ?: return NO_RESULT
        val obj = parse(r.content)
        if (obj == null) {
            // Not JSON: on error, write the error code when recognisable
            val code = r.content.trim().takeIf { CODE.matches(it) }
            return if (r.isError) code ?: FAILED else APPLIED
        }
        fun s(k: String) = (obj[k] as? JsonPrimitive)?.contentOrNull
        return when {
            // Only recognise error codes; explanations of any length do not enter summaries
            r.isError || (obj["ok"] as? JsonPrimitive)?.booleanOrNull == false -> (s("error") ?: s("reason"))?.takeIf { CODE.matches(it) } ?: FAILED
            (obj["changed"] as? JsonPrimitive)?.booleanOrNull == false -> UNCHANGED
            else -> APPLIED
        }
    }

    private fun target(args: JsonObject?): String? {
        args ?: return null
        TARGET_KEYS.forEach { k -> (args[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it } }
        val x = (args["x"] as? JsonPrimitive)?.contentOrNull
        val y = (args["y"] as? JsonPrimitive)?.contentOrNull
        return if (x != null && y != null) "$x,$y" else null
    }

    private fun clip(s: String): String {
        val one = s.replace('\n', ' ').trim()
        return if (one.length <= TARGET_LIMIT) one else one.takeWhole(TARGET_LIMIT) + "…"
    }

    private fun parse(json: String): JsonObject? = try {
        Json.parseToJsonElement(json.ifBlank { "{}" }) as? JsonObject
    } catch (e: SerializationException) {
        null
    }

    companion object {
        const val HEADER = "Earlier steps (compressed):"
        const val SUMMARY_REMINDER = "Only the latest user message is the current task, and the tools are still available; earlier user messages are for reference only."
        private const val SUMMARY_SOURCE = "earlier steps"
        const val AGGRESSIVE_KEEP = 6
        /**
         * Ratio multiplying estimates before any actual usage is available to calibrate. Rough estimates often undercount English and JSON (tokenizers split them finer), so compact a little early rather than go too long and then compact hard.
         */
        const val UNCALIBRATED_SCALE = 1.2
        private const val APPLIED = "applied"
        private const val UNCHANGED = "no change"
        private const val FAILED = "failed"
        private const val NO_RESULT = "no result"
        private const val TARGET_LIMIT = 20
        /** Total key-point budget (characters) = compaction target (tokens) divided by it, at most [NOTE_BUDGET_MAX]. */
        private const val NOTE_TARGET_SHARE = 10
        private const val NOTE_BUDGET_MAX = 12_000
        /** Per-step key-point character bounds. */
        private const val NOTE_STEP_MIN = 80
        private const val NOTE_STEP_MAX = 600
        private const val SAID_LIMIT = 200
        /** Locating, id, and outcome fields: not read content, so excluded from key points. */
        private val NOTE_SKIP_KEYS = setOf(
            "ok", "changed", "error", "reason", "recoverable", "exitCode", "snapshotId", "screenshotId", "base", "full",
            "ref", "id", "resourceId", "bounds", "class", "className", "role", "columns", "nextOffset", "imageId",
        )
        private val CODE = Regex("[a-z][a-z0-9_:]{0,63}")
        /** Handover, follow-up, and confirmation results (whether the answer is a tool result or a following user message) are kept whole. */
        private val OBSERVATIONS = setOf(Verb.Observe, Verb.ListElements)
        private val PINNED_VERBS = setOf(Verb.HandToUser, Verb.AskUser, Verb.RequestConfirmation)
        private val TARGET_KEYS = listOf("target", "text", "package", "query", "direction", "key", "name", "ref", "seconds")
    }
}
