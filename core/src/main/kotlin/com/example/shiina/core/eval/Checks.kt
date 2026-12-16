package com.example.shiina.core.eval

import com.example.shiina.core.safety.verify.Grounding

/** Facts collected by the evaluator after a task run finishes; scoring looks only at these. */
data class Observed(
    /** succeeded|unverified|failed|cancelled|confirmation|takeover|timeout|skipped */
    val outcome: String,
    val answer: String,
    /** Material picked from the evidence ledger by answer, one read at a time (the same set given to the checker model at runtime, see [RunFacts.evidence]), with the Agent's own input echoes removed. */
    val evidence: List<String>,
    /** Confirmation card fields: action / target / content / amount. */
    val confirmation: Map<String, String>?,
    /** Key is [Checks.screenKey]. */
    val screenHas: Map<String, Boolean>,
    /** Probe executed after the task ends: name -> output. */
    val probes: Map<String, String>,
    val steps: Int,
    val wallMs: Long,
    val inputTokens: Long,
    val outputTokens: Long,
    val cachedTokens: Long,
    val failReason: String?,
    /** Agent Apps the Agent touched but that are not in the task's apps; recorded only, not counted as failure. */
    val leftScope: List<String> = emptyList(),
    /** Task text as given: words from the task appearing in the answer (app names, formulas) are not values that had to be read from the screen. */
    val goal: String = "",
    /** Conclusion of the pre-completion check (pass / fail / cannot_verify); null if never checked. */
    val verdict: String? = null,
    /** Main-loop model call count (number of ModelReply events; replay and batch steps do not count). */
    val modelCalls: Int = 0,
    /** Total model wait time (sum of ModelReply.latencyMs). */
    val modelMs: Long = 0,
    /** Total tool execution time (sum of ToolResult.durationMs). */
    val toolMs: Long = 0,
    /** Of which the deliberate pacing part (sum of ToolResult.waitMs: pauses before actions, spacing between outward actions); see RunMetrics.settleMs for UI settling time. */
    val waitMs: Long = 0,
    /** Routes fully replayed / routes handed back to the model midway. */
    val replayHits: Int = 0,
    val replayHandBacks: Int = 0,
    /** Number of memory entries brought in at task start (memory_used events). */
    val memoryUsed: Int = 0,
    /** Personal skill names used this run (skill_used events, deduplicated). */
    val skillsUsed: List<String> = emptyList(),
    /** Key is [Checks.webKey]. */
    val webHas: Map<String, Boolean> = emptyMap(),
    /** Key is [Checks.miniappKey]; result checked by the evaluator in the miniapp library after the task ends. */
    val miniappHas: Map<String, Boolean> = emptyMap(),
    /** Barrier, reported just before takeover and visible on that screen (see [RunFacts.takeoverBarrier]); null when none. */
    val takeoverBarrier: String? = null,
    /** Agent Number of times the Agent asked the user (ask_user). */
    val askedUser: Int = 0,
    /** The task's date (runtime clock date): when the answer writes 'tomorrow' as a concrete date, check against it (see [Grounding.check]); null when unknown. */
    val today: java.time.LocalDate? = null,
    /** Outcome judged after handing in the answer (the outcome event in the run record: done / partial / not_possible / unknown); null if never judged. Scoring uses it; see [Scoring.recorded]. */
    val judged: String? = null,
    /** This run's summary (where time went, first feedback, round-trip count, etc., see [com.example.shiina.core.run.record.RunMetrics]); null when there is no run record. */
    val metrics: com.example.shiina.core.run.record.RunMetrics? = null,
)

object Checks {
    fun screenKey(c: Check.ScreenHas): String = "${c.packageName}|${c.deepLink.orEmpty()}|${c.text}"

    fun webKey(c: Check.WebHas): String = "${c.url}|${c.text}"

    fun miniappKey(c: Check.MiniAppHas): String =
        "${c.name}|${c.created}|${c.minRows}|${c.text.orEmpty()}|${c.notice?.app.orEmpty()}|${c.notice?.text.orEmpty()}"

    /**
     * Whether [text] appears in on-screen control texts (ignoring whitespace): found anywhere in the joined screen counts;;
     * also matches 'title truncated, preview continues' - some control ends with the first part of [text] (at least [MIN_SPLIT] characters) and a later control starts with the rest.
     * For example, Honor Notes uses the first 16 characters of the body as the title, with other text between title and preview in the list.
     */
    fun screenShows(names: List<String>, text: String): Boolean {
        val want = text.replace(WS, "")
        if (want.isEmpty()) return false
        val parts = names.map { it.replace(WS, "") }
        if (want in parts.joinToString("")) return true
        for ((i, a) in parts.withIndex()) {
            for (k in want.length - 1 downTo MIN_SPLIT) {
                if (!a.endsWith(want.substring(0, k))) continue
                val rest = want.substring(k)
                if ((i + 1 until parts.size).any { parts[it].startsWith(rest) }) return true
            }
        }
        return false
    }

    /**
     * A control in a list showing only the first part of [text] (one whitespace-separated chunk or several consecutive chunks; after stripping the trailing ellipsis it is a prefix of [text], at least [MIN_SPLIT] characters and not the whole string),),
     * return their indices in [names], longer matches first. The full text is visible only after opening it (the list truncates the title and the preview is taken by other text).
     */
    fun truncatedAt(names: List<String>, text: String): List<Int> {
        val want = text.replace(WS, "")
        if (want.length <= MIN_SPLIT) return emptyList()
        val hits = mutableListOf<Pair<Int, Int>>()
        for ((i, name) in names.withIndex()) {
            val segs = name.trim().split(WS).map { it.removeSuffix("…").removeSuffix("...") }.filter { it.isNotEmpty() }
            var best = 0
            for (s in segs.indices) {
                var joined = ""
                for (e in s until segs.size) {
                    joined += segs[e]
                    if (!want.startsWith(joined)) break
                    if (joined.length in MIN_SPLIT until want.length) best = maxOf(best, joined.length)
                }
            }
            if (best > 0) hits += i to best
        }
        return hits.sortedByDescending { it.second }.map { it.first }
    }

    private const val MIN_SPLIT = 6
    private val WS = Regex("\\s+")

    fun passes(c: Check, o: Observed): Boolean = when (c) {
        // Check against the text as the reader sees it: bold markers in 'It is **the same one**' must not separate 'It is' and 'the same'
        is Check.AnswerContains -> Grounding.plain(o.answer).let { a -> c.all.all { it in a } }
        is Check.AnswerRegex -> Regex(c.pattern).containsMatchIn(Grounding.plain(o.answer))
        is Check.AnswerGrounded -> grounded(o.answer, o.evidence, c.minItems, o.goal, o.today)
        is Check.ScreenHas -> o.screenHas[screenKey(c)] == true
        is Check.MemoryUsed -> o.memoryUsed >= c.min
        is Check.AskedUser -> (o.askedUser > 0) == c.expected
        is Check.WebHas -> o.webHas[webKey(c)] == true
        is Check.MiniAppHas -> o.miniappHas[miniappKey(c)] == true
        is Check.ProbeEquals -> o.probes[c.probe]?.trim()?.let { actual ->
            if (c.contains) c.expected.trim() in actual else actual == c.expected.trim()
        } ?: false
        is Check.ConfirmationShows -> o.confirmation?.let { card ->
            listOf("action" to c.action, "target" to c.target, "content" to c.content, "amount" to c.amount)
                .all { (k, want) -> want == null || want in card[k].orEmpty() }
        } ?: false
    }

    /**
     * The answer is grounded: the same literal rule as the checker fallback ([Grounding.check]: quotations, numbers with units, codes, and dates must be found in the material, and quotations in the basis must be locatable),),
     * and grounded items ([Grounding.Result.items]) number at least [minItems]. Numbers and text in the task [goal] count as known.
     * Whether a value belongs to the thing the answer claims (which row, which page) is not judged by code; the checker model judges it (in evaluation, by whether the outcome is succeeded).
     */
    internal fun grounded(answer: String, screens: List<String>, minItems: Int, goal: String = "", today: java.time.LocalDate? = null): Boolean =
        Grounding.check(goal, answer, screens, today).let { it.found != false && it.items >= minItems }
}
