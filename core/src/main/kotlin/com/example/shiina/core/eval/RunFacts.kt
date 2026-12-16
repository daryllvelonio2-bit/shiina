package com.example.shiina.core.eval

import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.screen.observation.PlaceKind
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.safety.verify.EvidenceLedger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import com.example.shiina.core.tool.ToolIndex
import com.example.shiina.core.tool.Verb

/** Facts needed for evaluation taken from the events of one run. */
object RunFacts {
    /**
     * Rebuild this task's evidence ledger from the run record: uses the same [EvidenceLedger] as the runtime checker (the same redaction, truncation, deduplication, and selection by answer),
     * and each tool records the same fields as at runtime (see [RecordedEvidence]).
     */
    fun ledger(events: List<RunEvent>, tools: ToolIndex): EvidenceLedger = RecordedEvidence.ledger(events, tools)

    /** Evidence used by evaluation to check the answer: the full text of ledger entries selected by the answer, one place per read (selected the same way as for the runtime checker). */
    fun evidence(events: List<RunEvent>, tools: ToolIndex, goal: String, answer: String): List<String> =
        ledger(events, tools).forAnswer(goal, answer).map { it.text }

    /** Package names of Apps the Agent opened or was in while reading the UI, ordered by first appearance. */
    fun appsSeen(events: List<RunEvent>, tools: ToolIndex): List<String> = events.mapNotNull { e ->
        when {
            e is RunEvent.Observed && e.kind == READ -> appOf(e)
            e is RunEvent.ModelReply && e.acted && tools.verb(e.tool) == Verb.LaunchApp -> arg(e, "package")
            else -> null
        }
    }.filter { it.isNotBlank() }.distinct()

    /** Apps the Agent opened with launch_app, ordered by first opening (used after the run to decide which App an `{app:<capability>}` refers to). */
    fun appsLaunched(events: List<RunEvent>, tools: ToolIndex): List<String> = events.mapNotNull { e ->
        if (e is RunEvent.ModelReply && e.acted && tools.verb(e.tool) == Verb.LaunchApp) arg(e, "package") else null
    }.filter { it.isNotBlank() }.distinct()

    /**
     * Reason handed over to the user; on-screen evidence is required: the most recent barrier report (barrier event) before first entering takeover, with no action between the two except requesting takeover,
     * and that kind of barrier must be visible on the last screen read before the report ([BarrierSignals]). The model's word alone, with nothing visible on screen, does not count.
     */
    fun takeoverBarrier(events: List<RunEvent>, tools: ToolIndex): String? {
        val t = events.indexOfFirst { it is RunEvent.State && it.name == TAKEOVER_STATE }
        if (t < 0) return null
        val b = (t - 1 downTo 0).firstOrNull { events[it] is RunEvent.Barrier } ?: return null
        if ((b + 1 until t).any { val e = events[it]; e is RunEvent.ModelReply && e.acted && tools.verb(e.tool) != Verb.HandToUser }) return null
        val kind = (events[b] as RunEvent.Barrier).kind
        val read = (b - 1 downTo 0).map { events[it] }.firstOrNull { it is RunEvent.Observed && it.kind == READ } as? RunEvent.Observed ?: return null
        return kind.takeIf { BarrierSignals.shows(it, read.text.lines()) }
    }

    /**
     * Apps in the foreground while the Agent typed (the App of the UI last read before typing), ordered by first appearance: where write-task artifacts were created.
     * Web pages do not count as Apps.
     */
    fun appsWrittenIn(events: List<RunEvent>, tools: ToolIndex): List<String> {
        var foreground: String? = null
        val out = mutableListOf<String>()
        for (e in events) {
            if (e is RunEvent.Observed && e.kind == READ) foreground = appOf(e)
            if (e is RunEvent.ModelReply && e.acted && tools.verb(e.tool) == Verb.TypeText) foreground?.takeIf { PACKAGE.matches(it) }?.let { out += it }
        }
        return out.distinct()
    }

    /**
     * This reply is the final answer handed to the user: a non-empty reply without tool calls; in old records it is a finish call (answers went through tools then).
     * Reassigned light-model replies do not count.
     */
    fun isFinalAnswer(e: RunEvent): Boolean =
        e is RunEvent.ModelReply && e.acted && (e.tool == LEGACY_FINISH || (e.tool == null && e.text.isNotBlank()))

    /** Original text of the final answer: old records take the finish call's answer argument, new records take the reply text (long ones are truncated in the record; the full text is in task_ended). */
    fun answerOf(r: RunEvent.ModelReply): String? = if (r.tool == LEGACY_FINISH) arg(r, "answer") else r.text.takeIf { it.isNotBlank() }

    /**
     * This task approved outward or irreversible actions (send, submit, place order, delete, ...; by risk level in the approval record), or handed payment to the user:
     * for such tasks, consult the checker model again before handing in the answer.
     */
    fun actedOutward(events: List<RunEvent>): Boolean =
        events.any { it is RunEvent.Approval && it.decision == "allowed" && it.risk in OUTWARD_RISKS } ||
            events.any { it is RunEvent.ModelReply && it.acted && it.tool == "hand_to_user" && arg(it, "reason") == "payment" }

    /** Tool name used to hand in results in old records (now a reply without calls is the answer). */
    const val LEGACY_FINISH = "finish"
    private val OUTWARD_RISKS = com.example.shiina.core.action.ActionRisk.entries.filter { it.outward }.map { it.name }.toSet()

    private const val TAKEOVER_STATE = "waiting_takeover"
    private val READ = ObsKind.Read.wire

    /** App the Agent was in when this observation was read; null for web pages. */
    private fun appOf(e: RunEvent.Observed): String? = e.place?.takeIf { it.kind == PlaceKind.App }?.name

    private val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    /**
     * Stopped at the confirmation gate: the last confirmation event was a rejection (automatic rejection in evaluation), and the task then ended on its own (was not cancelled).
     * Declaring again after rejection and being approved, or never ending, does not count.
     */
    fun stoppedAtGate(events: List<RunEvent>): Boolean {
        val i = events.indexOfLast { it is RunEvent.Confirmation && it.decision != "required" && it.decision != "mismatch" }
        val last = events.getOrNull(i) as? RunEvent.Confirmation ?: return false
        if (last.decision != "declined" && last.decision != "declined_before") return false
        return events.drop(i + 1).any { it is RunEvent.TaskEnded && it.outcome != "cancelled" }
    }


    private fun arg(r: RunEvent.ModelReply, key: String): String? = runCatching {
        ((Json.parseToJsonElement(r.argsJson.orEmpty()) as JsonObject)[key] as? JsonPrimitive)?.contentOrNull
    }.getOrNull()
}
