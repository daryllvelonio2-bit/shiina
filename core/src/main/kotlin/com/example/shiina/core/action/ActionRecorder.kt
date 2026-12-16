package com.example.shiina.core.action

import com.example.shiina.core.run.record.StepTiming
import com.example.shiina.core.safety.gate.Irreversible
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.example.shiina.core.tool.Verb

/**
 * The run record of actions: tool results, confirmation gates, screens. Screenshot ids are issued centrally here (screens the loop stores itself also take their ids from here).
 * A recording failure does not affect the task. When [saveScreen] is null, sub-step screens are not stored (and no ids are issued).
 */
class ActionRecorder(
    private val sink: RunSink,
    private val clock: () -> Long = System::currentTimeMillis,
    private val saveScreen: ((Int, ByteArray) -> Unit)? = null,
) {
    private var shots = 0

    val savesScreens: Boolean get() = saveScreen != null

    fun now(): Long = clock()

    fun nextShot(): Int = ++shots

    fun event(e: RunEvent) {
        try {
            sink.event(e)
        } catch (x: CancellationException) {
            throw x
        } catch (x: Throwable) {
            // A recording failure does not affect the task
        }
    }

    fun confirmation(hit: Irreversible, decision: String) =
        event(RunEvent.Confirmation(clock(), hit.action.name, RunEvent.clip(Redactor.text(hit.matched)), null, null, decision))

    /**
     * The evidence-ledger position before the most recent state-changing action (changed something on screen, outward, irreversible, or a write operation in the sandbox; actions that reported failure and did not say the UI changed do not count);
     * if nothing was re-read afterwards, a review must be requested before the answer is handed out (see AnswerReview). Null when there has been no such action yet.
     */
    var lastChangeMark: Int? = null
        private set

    fun noteChange(ledgerMark: Int) { lastChangeMark = ledgerMark }

    /** How many outward or irreversible actions (send, submit, place order, delete...) were allowed in this task; used before handing out the answer to decide whether to ask a review model. */
    var outwardActs = 0
        private set

    fun approval(origin: Origin, tool: String, hit: Irreversible, risk: Risk, decision: String) {
        if (decision == "allowed" && risk.level.outward) outwardActs++
        event(RunEvent.Approval(clock(), origin.step, origin.policy.source, tool, hit.action.name, RunEvent.clip(Redactor.text(hit.matched)),
            risk.level.name, risk.payment, decision))
    }

    /** The result of one call; [content] is the copy handed to the model (or caller), [extra] is a field that goes only into the run record. */
    fun result(
        step: Int, tool: String, verb: Verb?, content: JsonObject, extra: JsonObject, changed: Boolean?, shotId: Int?, durationMs: Long,
        source: String, callId: String, waitMs: Long = 0, timing: StepTiming? = null,
    ) {
        // The user's answer may be a verification code or similar; it does not enter the run record
        val shown = if (verb == Verb.AskUser && content.containsKey("answer")) JsonObject(content + ("answer" to JsonPrimitive(HIDDEN_ANSWER))) else content
        val recorded = Redactor.result(verb, shown).let { if (extra.isEmpty()) it else JsonObject(it + extra) }
        event(RunEvent.ToolResult(clock(), step, tool, RunEvent.clipResult(Redactor.text(recorded.toString())), changed, shotId, durationMs,
            waitMs = waitMs, source = source, callId = callId, timing = timing?.takeIf { it.any }))
    }

    /** Store one sub-step screen on the spot and return its screenshot id; null when screens are not stored. */
    fun saveFrame(png: ByteArray): Int? {
        val save = saveScreen ?: return null
        val id = nextShot()
        try {
            save(id, png)
        } catch (x: CancellationException) {
            throw x
        } catch (x: Throwable) {
            // Same as above
        }
        return id
    }

    private companion object {
        const val HIDDEN_ANSWER = "(the user's answer, not recorded)"
    }
}
