package com.example.shiina.core.agent

import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.tool.ToolDispatcher
import com.example.shiina.core.safety.verify.AnswerSource
import com.example.shiina.core.safety.verify.AnswerSources
import com.example.shiina.core.safety.verify.Criteria
import com.example.shiina.core.safety.verify.Grounding
import com.example.shiina.core.safety.verify.Verdict
import com.example.shiina.core.safety.verify.Verification
import com.example.shiina.core.safety.verify.Verifier
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Task situation the review looks at before delivering an answer. */
internal data class ReviewFacts(
    /** This task called tools (without tools it is chat or common knowledge, with nothing to check against). */
    val acted: Boolean,
    /** Did something outward or irreversible (approved such an action, or handed payment to the user). */
    val outward: Boolean,
    /** Nothing was re-read after the most recent state-changing action: nobody has seen the result the answer claims. */
    val unreadChange: Boolean,
)

/**
 * Review before delivering the final answer. By risk, without bouncing back and forth:
 * - No tool was called in this task (chat, common knowledge, answerable from conversation): no review, counts as unreviewed.
 * - Literal check ([Grounding.check]): numbers, ids, dates, quotes, and stated calculations (a operator b = c) in the answer must appear verbatim in material read in this task.
 *   If the answer has such facts and all match, it counts as verified; if it has none, there is nothing literal to check and it counts as unreviewed.
 * - If something outward or irreversible was done, nothing was re-read after the last state-changing action, or the literal check mismatches, ask a verifier model ([Verifier]) separately; only its pass counts as verified.
 * When the verdict has mismatches ([Review.gaps], [Review.objections]), the loop sends it back to the model once; if still failing, deliver those parts marked unconfirmed (see AgentLoop).
 * Sources ([Review.sources]) are also found here by code ([AnswerSources]).
 */
internal class AnswerReview(
    private val tools: ToolDispatcher,
    private val verifier: Verifier?,
    private val emit: (RunEvent) -> Unit,
    private val now: () -> Long,
) {
    /** The product path only organises sources and no longer starts another review round for the closing answer. */
    suspend fun sourcesOnly(goal: String, answer: String, media: Map<Int, List<Int>>): List<AnswerSource> =
        AnswerSources.of(tools.evidence(fresh = false).ledger, goal, answer, media)

    /**
     * [gaps] are parts of the answer not found in the material read; [objections] are the verifier model's reasons it was not done; together they are [unconfirmed].
     * [reviewed] false means nothing was checked (nothing to check against, and no verifier model asked); [verified] is true only when checked and everything matched.
     * [note] is why verification failed; [verdict] is the verifier model's conclusion (null when not asked).
     */
    class Review(
        val gaps: List<String> = emptyList(), val objections: List<String> = emptyList(), val sources: List<AnswerSource> = emptyList(),
        val reviewed: Boolean = true, val verified: Boolean = true, val note: String? = null, val verdict: Verdict? = null,
    ) {
        val unconfirmed: List<String> get() = (gaps + objections).distinct()
    }

    /** Review the answer [answer] given at step [step]. [media]: image ids saved at each step; [verifying]: called before asking the verifier model (the UI shows "Verifying"). */
    suspend fun review(
        goal: String, answer: String, step: Int, facts: ReviewFacts, earlierGoals: List<String>, media: Map<Int, List<Int>>, verifying: () -> Unit,
    ): Review {
        if (!facts.acted) return Review(reviewed = false, verified = false)
        val v = verifier
        // The literal check only looks at the ledger (the latest read is already in it) and does not re-read; the current screen is re-read only when asking the verifier model
        val read = tools.evidence(fresh = false)
        val sources = AnswerSources.of(read.ledger, goal, answer, media)
        val g = Grounding.check(goal, answer, read.sources(read.ledger.forAnswer(goal, answer)), read.today)
        val gaps = g.unmatched.map { it.text }.distinct()
        val risky = facts.outward || facts.unreadChange
        emit(RunEvent.AnswerCheck(now(), step, g.claims.size, gaps.map(::detail), risky))
        val literalOk = gaps.isEmpty() && g.claims.isNotEmpty()
        if (!risky && gaps.isEmpty()) return Review(sources = sources, reviewed = literalOk, verified = literalOk)
        if (v == null) return Review(gaps = gaps, sources = sources, reviewed = literalOk || gaps.isNotEmpty(), verified = literalOk)
        verifying()
        val ev = tools.evidence(withImage = v.wantsImage)
        val r = v.verify(goal, Criteria.of(goal, facts.outward), answer, ev, earlierGoals)
        emit(RunEvent.Verifier(now(), r.verdict.wire, RunEvent.clip(Redactor.text(detailOf(r).toString())), step))
        return when (r.verdict) {
            Verdict.Pass -> Review(sources = sources, verdict = r.verdict)
            // The standard is only the user's original words, and an unmet "standard" is those words themselves: what gets spelled out is the reviewer's reason
            Verdict.Fail -> Review(gaps = gaps, objections = listOf(r.reason).filter(String::isNotBlank), sources = sources, verified = false, verdict = r.verdict)
            Verdict.CannotVerify -> (gaps + r.notFound).distinct().let { missing ->
                Review(gaps = missing, sources = sources, verified = false, note = r.reason, verdict = r.verdict)
            }
        }
    }

    private fun detail(s: String) = RunEvent.clip(Redactor.text(s))

    private fun detailOf(v: Verification) = buildJsonObject {
        put("reason", v.reason)
        v.groundedBy?.let { put("groundedBy", it) }
        if (v.notFound.isNotEmpty()) put("notFound", JsonArray(v.notFound.map(::JsonPrimitive)))
        put("checks", JsonArray(v.checks.map { c ->
            buildJsonObject { put("criterion", c.criterion); put("status", c.status); c.quote?.let { put("quote", it) } }
        }))
    }
}
