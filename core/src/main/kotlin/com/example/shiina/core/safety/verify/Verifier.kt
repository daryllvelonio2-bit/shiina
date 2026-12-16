package com.example.shiina.core.safety.verify

import com.example.shiina.core.model.Author
import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.screen.observation.Observation
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelJson
import com.example.shiina.core.model.ModelJson.field
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import com.example.shiina.core.screen.vision.ImageOps
import com.example.shiina.core.screen.vision.ModelImage

/**
 * Criteria to check against: [items] are the facts that should be visible once
 * done; [kind] is read or irreversible (something unrecoverable was done:
 * sending, submitting, ordering, deleting, paying and the like).
 * [fallback] means no criteria were listed separately; [items] is just the
 * user's own words (always the case on the task path; no extra model call is
 * spent listing them).
 */
data class Criteria(val items: List<String>, val kind: String, val fallback: Boolean) {
    companion object {
        /** Criteria for the task path: the user's own words. */
        fun of(goal: String, irreversible: Boolean) = Criteria(listOf(goal), if (irreversible) "irreversible" else "read", fallback = true)
    }
}

enum class Verdict(val wire: String) { Pass("pass"), Fail("fail"), CannotVerify("cannot_verify") }

/** Check result for one criterion; [status] is met / unmet / unknown, [quote] is the supporting screen text. */
data class CriterionCheck(val criterion: String, val status: String, val quote: String?)

/**
 * [groundedBy] "image" means: what the text evidence could not find is only a
 * state visible in the picture (a digit-free quote), passed by a checker that
 * saw the screenshot; run records distinguish it from a text-verified pass.
 * [notFound] holds answer facts the backstop found in no evidence source.
 */
data class Verification(
    val verdict: Verdict,
    val checks: List<CriterionCheck>,
    val reason: String,
    val groundedBy: String? = null,
    val notFound: List<String> = emptyList(),
) {
    /** Unmet criteria; when the checker fails without naming one, its reason stands in. */
    val unmet: List<String>
        get() = checks.filter { it.status == "unmet" }.map { it.criterion }.ifEmpty { if (verdict == Verdict.Fail) listOf(reason) else emptyList() }
}

/**
 * Evidence handed to the checker. [fresh] is one more look after the answer by
 * the most recently used capability
 * ([com.example.shiina.core.capability.Capability.freshLook]: UI state, the
 * start of a web page body, ...); [freshImage] is the picture at the same
 * moment (present only when an image is attached);
 * [ledger] is every observation read during this task (the evidence ledger,
 * see [EvidenceLedger]; relevant entries are picked by the answer at check time),
 * [actions] is a trimmed action list ("step 3 tap(Search) worked").
 * [protected] means the current page is protected against screen capture.
 * [appOpened] false means this task never successfully opened an app.
 */
class Evidence(
    val fresh: List<Observation>,
    val freshImage: ByteArray?,
    val ledger: EvidenceLedger,
    val actions: List<String>,
    val protected: Boolean,
    val appOpened: Boolean = true,
    /** Outcome of every takeover; never trimmed away with the action list (skipped/timed-out means the user did not handle it). */
    val takeovers: List<String> = emptyList(),
    /** Facts given by the user: memory-retrieval results and answers to questions in this task. */
    val userFacts: List<String> = emptyList(),
    /** Runtime clock: the moment and zone at check time. Dates in the answer body right next to "tomorrow"/"Sunday"-style words are converted by it (see [Grounding.check]). */
    val nowMs: Long = System.currentTimeMillis(),
    val zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
) {
    /** The runtime clock's date. */
    val today: java.time.LocalDate get() = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()

    /** Text from the fresh look, one observation per paragraph. */
    val freshText: String get() = fresh.joinToString("\n") { it.text }

    /** No app opened and no UI, web page or command output read: the answer can only rest on conversation or common sense; there is nothing to check against. */
    val nothingRead: Boolean get() = !appOpened && !protected && freshText.isBlank() && ledger.isEmpty && userFacts.isEmpty()

    /** Original text of ledger observations of the given kinds, in read order (tells what the ledger recorded). */
    fun read(vararg kinds: ObsKind): List<String> = ledger.all.filter { it.kind in kinds }.map { it.text }

    /** All text the answer can be checked against, one place per read: the fresh look, the chosen ledger entries [chosen] (in full), and every user fact. */
    fun sources(chosen: List<Observation>): List<String> =
        (listOf(freshText) + chosen.map { it.text } + userFacts).filter { it.isNotBlank() }
}

/**
 * Independent check before the final answer goes out (requested only after
 * irreversible, outward actions, or when literal checking disagrees; see
 * AnswerReview): one fresh model call, no tools, no history of the working
 * model, seeing only goal, criteria, answer and evidence.
 * With a screenshot and a vision model configured, [visionModel] is used with
 * the image attached; otherwise [textModel].
 * Division of labor: the code backstop ([Grounding]) checks only the literal -
 * model-passed but a concrete fact in the answer (a quote, a number with unit,
 * a code, a date) absent from the evidence text means cannot_verify; with a
 * screenshot attached and only an on-screen state unmatched, pass, recorded
 * as image-verified. Whether a value belongs to what the answer claims (which
 * page, which product, which row) is the checker model's call: the ledger
 * entries it gets are excerpts ([EvidenceLedger.excerpt]) with their sources.
 * Errors and unparseable replies mean cannot_verify; timeouts widen with the
 * amount of evidence ([timeoutMs]), on timeout the trimmed evidence is asked
 * once more, and only a second timeout yields cannot_verify.
 * A task that read nothing ([Evidence.nothingRead]) has no material to check
 * against, so this backstop is skipped; the checker is only told nothing was
 * read and judges on-topicness itself.
 */
class Verifier(
    private val textModel: ChatModel,
    private val visionModel: ChatModel?,
    /** Screenshots go out in [ModelImage]'s unified encoding; null sends them as-is. */
    private val ops: ImageOps? = null,
) {
    /** An image is only worth attaching with a vision model. */
    val wantsImage: Boolean get() = visionModel != null

    /**
     * [earlierGoals] are what the user said in earlier turns of this conversation
     * (user words only, nothing from the working model), used to resolve
     * references in follow-ups.
     * Goal, answer, screen reads and the action list are all untrusted
     * material, sent as one JSON object whose newlines cannot forge new paragraphs.
     */
    suspend fun verify(goal: String, criteria: Criteria, answer: String, evidence: Evidence, earlierGoals: List<String> = emptyList()): Verification {
        val chosen = evidence.ledger.forAnswer(goal, answer)
        val reads = evidence.sources(chosen)
        if (evidence.protected && reads.isEmpty()) return cannot("The result page is protected by system screen-capture protection; the screen cannot be seen, so it cannot be verified")
        val image = evidence.freshImage?.takeIf { visionModel != null && !evidence.protected }
        val model = if (image != null) visionModel!! else textModel
        val v = when (val first = ask(model, goal, criteria, answer, evidence, chosen, EvidenceLedger.EXCERPT_CHARS, earlierGoals, image)) {
            is Asked.Done -> first.v
            is Asked.Failed -> return cannot(first.reason)
            // Long tasks with much evidence easily time out: ask once more with trimmed evidence
            Asked.TimedOut -> when (val second = ask(model, goal, criteria, answer, trimmed(evidence), chosen, TRIM_EXCERPT_CHARS, earlierGoals, image)) {
                is Asked.Done -> second.v
                is Asked.Failed -> return cannot(second.reason)
                Asked.TimedOut -> return cannot("Verification timed out")
            }
        }
        return when (v.verdict) {
            Verdict.Pass -> when {
                // A pass that did not check every criterion item does not count
                v.checks.size < criteria.items.size -> v.copy(verdict = Verdict.CannotVerify, reason = NOT_EVERY_CRITERION)
                evidence.nothingRead -> v
                else -> backstop(v, goal, answer, reads, imageSent = image != null, evidence.today)
            }
            // A follow-up continuing the conversation listed no criteria; checking against one context-free user sentence cannot reliably fail it
            Verdict.Fail -> if (criteria.fallback && earlierGoals.isNotEmpty()) v.copy(verdict = Verdict.CannotVerify, reason = FOLLOW_UP_UNCLEAR)
                else if (v.reason.isBlank()) v.copy(reason = FAIL_WITHOUT_REASON) else v
            Verdict.CannotVerify -> v
        }
    }

    private fun cannot(reason: String) = Verification(Verdict.CannotVerify, emptyList(), reason)

    private sealed interface Asked {
        class Done(val v: Verification) : Asked
        class Failed(val reason: String) : Asked
        data object TimedOut : Asked
    }

    private suspend fun ask(
        model: ChatModel, goal: String, criteria: Criteria, answer: String, evidence: Evidence, chosen: List<Observation>, budget: Int,
        earlierGoals: List<String>, image: ByteArray?,
    ): Asked {
        val body = request(goal, criteria, answer, evidence, excerpts(goal, answer, chosen, budget, evidence.today), earlierGoals)
        val parts = listOfNotNull(Part.Text(body), image?.let { ModelImage.part(it, ops) })
        var unparsed = false
        return try {
            withTimeoutOrNull(timeoutMs(body.length, if (image != null) 1 else 0)) {
                // Replies go through tolerant parsing; unreadable ones are asked again, JSON only; still unreadable counts as unparseable
                ModelJson.completeParsed(model, PROMPT, listOf(Message(Role.User, parts, Author.Shiina)), ::parse).also { unparsed = it == null }
            }?.let { Asked.Done(it) } ?: if (unparsed) Asked.Failed("The checker's reply could not be parsed") else Asked.TimedOut
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Asked.Failed("Checker error: ${e.message ?: e::class.simpleName}")
        }
    }

    /** Trimmed evidence for the timeout retry: the current screen and screenshot stay, culled actions keep only the recent ones, every passage is shortened; ledger excerpts get the smaller [TRIM_EXCERPT_CHARS] cap. */
    private fun trimmed(e: Evidence) = Evidence(
        trimmedFresh(e.fresh), e.freshImage, e.ledger,
        e.actions.takeLast(TRIM_ACTIONS), e.protected, e.appOpened, e.takeovers,
        e.userFacts.map { it.take(TRIM_CHARS) }, e.nowMs, e.zone,
    )

    /** The fresh look totals at most [TRIM_FRESH_CHARS] characters (truncated in order). */
    private fun trimmedFresh(fresh: List<Observation>): List<Observation> {
        var room = TRIM_FRESH_CHARS
        return fresh.mapNotNull { o ->
            if (room <= 0) null else o.copy(text = o.text.take(room)).also { room -= it.text.length + 1 }
        }
    }

    private fun request(goal: String, c: Criteria, answer: String, e: Evidence, shown: List<Observation>, earlierGoals: List<String>): String {
        val material = buildJsonObject {
            put("goal", goal)
            if (earlierGoals.isNotEmpty()) put("earlierGoals", JsonArray(earlierGoals.map(::JsonPrimitive)))
            put("criteria", JsonArray(c.items.map(::JsonPrimitive)))
            if (c.fallback) put("criteriaNote", "No separate criteria were listed; criteria is just the user's own words. Check against the user's goal")
            put("kind", c.kind)
            put("answer", answer)
            put("freshLook", if (e.nothingRead) NOTHING_READ else freshShown(goal, answer, e).ifBlank { if (e.protected) "(page protected by screen-capture protection; nothing readable)" else "(no text read)" })
            put("ledger", JsonArray(shown.map { r ->
                buildJsonObject {
                    if (r.step > 0) put("step", r.step)
                    put("kind", r.kind.wire)
                    r.source?.let { put("source", it) }
                    r.where?.let { put("where", it) }
                    r.title?.let { put("title", it) }
                    put("text", r.text)
                }
            }))
            put("actions", JsonArray(e.actions.map(::JsonPrimitive)))
            if (e.takeovers.isNotEmpty()) put("takeovers", JsonArray(e.takeovers.map(::JsonPrimitive)))
            if (e.userFacts.isNotEmpty()) put("userFacts", JsonArray(e.userFacts.map(::JsonPrimitive)))
        }
        return "Material to check (JSON; field descriptions in the system prompt):\n$material"
    }

    companion object {
        /** Checking must not stall the task: base wait; widened by [timeoutMs] with much evidence, at most [MAX_TIMEOUT_MS]. */
        const val TIMEOUT_MS = 60_000L
        const val MAX_TIMEOUT_MS = 150_000L
        private const val PER_IMAGE_MS = 20_000L
        private const val PER_KB_MS = 1_000L
        private const val TRIM_FRESH_CHARS = 6_000
        private const val TRIM_CHARS = 3_000
        private const val TRIM_ACTIONS = 10
        private const val TRIM_EXCERPT_CHARS = EvidenceLedger.EXCERPT_CHARS / 2
        /** A fresh look longer than this is shown only as an excerpt (the head and lines matching answer facts). */
        private const val FRESH_CHARS = 4_000
        const val IMAGE = "image"

        /** Wait scales with what must be read: 60s base, plus per image and per KB of text, capped at 150s. */
        fun timeoutMs(textChars: Int, images: Int): Long =
            minOf(MAX_TIMEOUT_MS, TIMEOUT_MS + images * PER_IMAGE_MS + textChars / 1024 * PER_KB_MS)
        const val NOT_IN_READS = "The answer's basis appears nowhere in the read UI, web pages or command output"
        const val NOT_EVERY_CRITERION = "The checker did not check every criterion item"
        const val FAIL_WITHOUT_REASON = "The checker judged it not done but named no unmet criterion"
        const val FOLLOW_UP_UNCLEAR = "This is a follow-up continuing the conversation; no concrete criteria were listed, so the check cannot judge reliably"
        const val NOTHING_READ = "This task opened no app and read no material"
        const val TRUNCATED = "The answer rests on text truncated on screen (ending in ...); only part was visible and it could not be fully verified"
        private val STATUSES = setOf("met", "unmet", "unknown")

        val PROMPT: String by lazy { Prompts.role("verifier") }

        /**
         * Ledger entries for the checker model: each becomes an excerpt
         * ([EvidenceLedger.excerpt]); lines matching answer facts are always
         * kept and no entry is dropped.
         * Start with [EvidenceLedger.EXCERPT_CONTEXT] lines of context on each
         * side; over [budget], shrink the context, and still over, truncate
         * each entry to an equal share (at least [EvidenceLedger.MIN_EXCERPT] chars).
         */
        internal fun excerpts(goal: String, answer: String, chosen: List<Observation>, budget: Int, today: java.time.LocalDate? = null): List<Observation> {
            val hits = chosen.map { Grounding.hitLines(goal, answer, it.text, today) }
            for (ctx in EvidenceLedger.EXCERPT_CONTEXT downTo 0) {
                val ex = chosen.mapIndexed { i, r -> EvidenceLedger.excerpt(r.text, hits[i], ctx) }
                if (ex.sumOf { it.length } <= budget) return chosen.mapIndexed { i, r -> r.copy(text = ex[i]) }
            }
            val cap = maxOf(EvidenceLedger.MIN_EXCERPT, budget / chosen.size.coerceAtLeast(1))
            return chosen.mapIndexed { i, r -> r.copy(text = EvidenceLedger.excerpt(r.text, hits[i], 0, cap)) }
        }

        /** The fresh look for the checker model: as-is when short; head plus fact-matching lines when long. */
        private fun freshShown(goal: String, answer: String, e: Evidence): String {
            val t = e.freshText
            if (t.length <= FRESH_CHARS) return t
            return EvidenceLedger.excerpt(t, Grounding.hitLines(goal, answer, t, e.today), 1, FRESH_CHARS, withHead = true)
        }

        /**
         * Backstop after a model pass (rules in [Grounding.check]): literal only,
         * never whether a value belongs to what the answer claims. On text
         * mismatch: with a screenshot attached and only on-screen states
         * unmatched (digit-free quotes; quotes additionally require another
         * place in the answer to have matched in text), the image-seen pass
         * counts, recorded as image-verified; numbers and dates can be written
         * as text, so a mismatch vetoes.
         * [today] is the runtime clock's date (relative dates convert by it,
         * see [Grounding.check]). Offline re-scoring of recorded runs uses it too.
         */
        internal fun backstop(v: Verification, goal: String, answer: String, screens: List<String>, imageSent: Boolean, today: java.time.LocalDate? = null): Verification {
            val g = Grounding.check(goal, answer, screens, today)
            val ok = when (g.found) {
                true -> true
                false -> false
                // Nothing checkable in the answer, or only numbers matched with no quote anchor: at least one met quote must really be on screen
                null -> v.checks.any { it.status == "met" && it.quote != null && Grounding.quoteInReads(it.quote, screens) }
            }
            val missing = g.unmatched.map { it.text }
            val result = when {
                ok -> v
                imageSent && g.unmatched.all { it.visualOnly } && (g.anchored || g.unmatched.none { it.kind == Grounding.Kind.Quote }) ->
                    v.copy(groundedBy = IMAGE, notFound = missing)
                else -> v.copy(verdict = Verdict.CannotVerify, reason = NOT_IN_READS, notFound = missing)
            }
            // The basis is screen text truncated (ending in ...): only part was seen; the whole cannot be verified
            return if (result.verdict == Verdict.Pass && Grounding.builtOnTruncated(answer, screens)) result.copy(verdict = Verdict.CannotVerify, reason = TRUNCATED) else result
        }

        /**
         * The first readable JSON object in the reply (see [ModelJson]: tolerates
         * code fences, surrounding prose and key spellings); null when the
         * verdict is missing or unrecognized.
         * When per-item verdicts contradict the overall verdict, the items win.
         */
        internal fun parse(text: String): Verification? {
            val obj = ModelJson.firstObject(text) ?: return null
            val verdict = when ((obj.field("verdict", "result", "conclusion") as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_')) {
                "pass", "passed" -> Verdict.Pass
                "fail", "failed" -> Verdict.Fail
                "cannot_verify", "cannotverify", "unknown" -> Verdict.CannotVerify
                else -> return null
            }
            val checks = (obj.field("checks", "criteria_checks", "results") as? JsonArray).orEmpty().mapNotNull { c ->
                val o = c as? JsonObject ?: return@mapNotNull null
                val criterion = (o.field("criterion", "criteria", "item") as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
                val status = (o.field("status", "state") as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.takeIf { it in STATUSES } ?: "unknown"
                val quote = (o.field("quote", "evidence") as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(String::isNotBlank)
                CriterionCheck(criterion, status, quote)
            }
            val reason = (obj.field("reason", "explanation") as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val effective = when {
                checks.any { it.status == "unmet" } -> Verdict.Fail
                verdict == Verdict.Pass && checks.any { it.status == "unknown" } -> Verdict.CannotVerify
                else -> verdict
            }
            return Verification(effective, checks, reason)
        }
    }
}

