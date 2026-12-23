package com.example.shiina.core.tool

import com.example.shiina.core.model.takeLastWhole
import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.screen.observation.ObsForm
import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.screen.observation.Observation
import com.example.shiina.core.safety.verify.EvidenceLedger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal const val RECENT_READS = 3
internal const val MAX_READ_CHARS = EvidenceLedger.READ_CHARS
private const val MAX_ACTION_LOG = 30
private const val MAX_TAKEOVERS = 30
/** Facts the user gave: the latest few, each truncated head and tail. */
private const val USER_FACTS = 6
private const val USER_FACT_CHARS = EvidenceLedger.OUTPUT_CHARS

/**
 * The material handed to the verifier before finishing. Everything read is an observation ([Observation]: the screens and pages read,
 * sandbox output and files read, the facts in tool results), supplied by capabilities in their tool results and recorded by the dispatcher
 * through [observe] into the evidence ledger [ledger], with the step number and time; what the user said ([ObsKind.UserSaid]: memory
 * search results, answers to questions) goes into [userFacts] instead. Plus the action log and the outcome of each takeover.
 * Each tool decides what it read ([AgentTool.observations]) and what the action log says ([AgentTool.logTarget]).
 */
internal class EvidenceLog(private val clock: () -> Long = System::currentTimeMillis) {
    val ledger = EvidenceLedger()
    /** The current step number (set by the dispatcher before each tool run); recorded as the ledger's origin. */
    var step: Int = 0
    /** Text of the last few screen states read (used to drop repeated screen reads). */
    val recentReads = ArrayDeque<String>()
    val actionLog = ArrayDeque<String>()
    /** Facts the user gave: memory search results and answers to ask_user in this task. */
    val userFacts = ArrayDeque<String>()
    /** App names list_apps has given; carried in launch_app's facts. */
    val appLabels = mutableMapOf<String, String>()
    /**
     * Outcome of each takeover. IMP-032: bounded like the action log —
     * a long task with many hand-backs must not grow this without limit;
     * the newest [MAX_TAKEOVERS] are kept (verifier trimming also applies).
     */
    val takeovers = ArrayDeque<String>()
    /** Files the assistant wrote with write_file: a later read_file returns the assistant's own text, so it cannot back an answer. */
    val writtenPaths = mutableSetOf<String>()

    /**
     * Records one observation: what the user said goes into [userFacts] (truncated head and tail), the rest into the ledger (redacted,
     * truncated, echoes removed; see [EvidenceLedger.add]). Returns the entry recorded in the ledger; null when nothing was recorded
     * (user-said text, or text that is empty after truncation).
     */
    fun observe(o: Observation): Observation? {
        if (o.kind == ObsKind.UserSaid) {
            noteUserFact(o.text)
            return null
        }
        if (o.form == ObsForm.Interface) {
            recentReads.addLast(o.text)
            while (recentReads.size > RECENT_READS) recentReads.removeFirst()
        }
        return ledger.add(o, step, clock())
    }

    /** What the assistant typed into an input field (not a password field): an echo in the field cannot back an answer. */
    fun noteTyped(text: String) = ledger.noteTyped(text)

    private fun noteUserFact(text: String) {
        userFacts.addLast(if (text.length <= USER_FACT_CHARS) text else text.takeWhole(USER_FACT_CHARS * 3 / 4) + "\n…(middle omitted)…\n" + text.takeLastWhole(USER_FACT_CHARS / 4))
        while (userFacts.size > USER_FACTS) userFacts.removeFirst()
    }

    fun noteTakeover(line: String) {
        ledger.noteTakeover()
        takeovers.addLast(line)
        while (takeovers.size > MAX_TAKEOVERS) takeovers.removeFirst()
        actionLog.addLast(line)
        while (actionLog.size > MAX_ACTION_LOG) actionLog.removeFirst()
    }

    /**
     * One action log line: [label] is "step N", [target] is the object of the action and [typed] the text typed (both from the tool);
     * with [wide] the target is kept longer (URLs, commands, paths).
     */
    fun logAction(label: String, name: String, target: String?, typed: String?, r: ToolExecution, wide: Boolean) {
        val effect = when {
            r.content["ok"] != JsonPrimitive(true) -> (r.content["error"] as? JsonPrimitive)?.content
                ?: (r.content["exitCode"] as? JsonPrimitive)?.let { "exit code ${it.content}" } ?: "failed"
            r.changed == false -> "no screen change"
            else -> "took effect"
        }
        val what = listOfNotNull(target?.take(if (wide) 120 else 40), typed).joinToString(" ")
        actionLog.addLast("$label $name($what) $effect")
        while (actionLog.size > MAX_ACTION_LOG) actionLog.removeFirst()
    }
}

internal fun JsonObject.argStr(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
