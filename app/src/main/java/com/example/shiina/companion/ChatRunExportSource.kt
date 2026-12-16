package com.example.shiina.companion

import android.content.Context
import com.example.shiina.core.remote.RunExportLookup
import com.example.shiina.core.remote.RunExportRecord
import com.example.shiina.core.remote.RunExportSource
import com.example.shiina.core.remote.RunRecordExport
import com.example.shiina.core.run.record.Redactor
import com.example.shiina.runrecords.RunEventsStore
import com.example.shiina.runrecords.RunRecordStore
import kotlin.math.abs

/**
 * P203 — the fields the export source needs from one remote-task record.
 * Supplied by [ChatRemoteTasks] (owner-visible records only); the card id
 * is the chat session id, *not* the persisted run id (see resolver note).
 */
internal data class RemoteExportRef(
    val taskId: String,
    val thread: String,
    val conversationId: String,
    val goal: String,
    val createdAtMs: Long,
    val cardId: String?,
)

/** One persisted run record as the resolver sees it (pure matching input). */
internal data class RunCandidate(val runId: String, val redactedGoal: String, val startedAtMs: Long)

/**
 * P203 — app-side [RunExportSource] over the persisted per-run files
 * (`runs/<runId>/run.json` + `events.jsonl` via [RunEventsStore]) for
 * `shiina_export_task`, scoped per token owner like the tasks themselves:
 * only runs behind this owner's remote tasks export; phone-initiated runs
 * in other conversations are invisible here (core contract).
 *
 * Run-id resolution limitation (documented, with the exact fix for the
 * chat owner in the slice report): the chat session's persisted run id
 * (`ChatLoopRunner`'s `shiina-<uuid>`, stored on the private TaskSession)
 * has no public accessor, and a remote record's card id is the *session*
 * id, not the run id. So resolution joins on (conversation, redacted
 * goal, start time) against [RunRecordStore] and only succeeds when
 * exactly one candidate matches — ambiguity or a goal altered by
 * redaction falls back to a partial record (live in-memory events when
 * the session is reachable, else an empty partial), never a guessed
 * neighbour's record. Direct run_id lookups get the same owner/goal
 * verification before anything is served.
 */
class ChatRunExportSource(
    context: Context,
    private val tasks: ChatRemoteTasks,
    private val owner: String? = null,
) : RunExportSource {

    private val app = context.applicationContext

    override fun scope(owner: String): RunExportSource =
        ChatRunExportSource(app, tasks.scoped(owner), owner)

    override fun load(id: String): RunExportLookup {
        val clean = id.trim()
        tasks.exportRef(clean)?.let { ref -> return loadFor(ref) }
        // Direct run_id: serve only when it verifiably belongs to a visible remote task.
        if (RunRecordExport.RUN_ID.matches(clean)) {
            val stored = RunRecordStore.load(app).firstOrNull { it.id == clean } ?: return RunExportLookup.Missing
            val ref = tasks.exportRefs()
                .filter { it.conversationId == stored.conversationId }
                .singleOrNull { candidateMatches(it, stored) }
                ?: return RunExportLookup.Missing
            return loadFor(ref, knownRunId = clean)
        }
        return RunExportLookup.Missing
    }

    private fun loadFor(ref: RemoteExportRef, knownRunId: String? = null): RunExportLookup {
        val runId = knownRunId ?: resolveRunId(ref)
        if (runId == null) {
            // Handed to the task service but no persisted run resolvable (yet):
            // partial record from live session events when reachable.
            return RunExportLookup.Found(
                RunExportRecord(
                    taskId = ref.taskId,
                    conversationId = ref.thread,
                    runId = null,
                    summary = null,
                    events = tasks.liveEvents(ref.cardId),
                ),
            )
        }
        val summary = RunEventsStore.loadSummary(app, runId)
        if (summary == null) {
            val live = tasks.liveEvents(ref.cardId)
            if (live.isNotEmpty()) {
                return RunExportLookup.Found(
                    RunExportRecord(ref.taskId, ref.thread, null, null, live),
                )
            }
            return RunExportLookup.Gone(ref.taskId, runId)
        }
        return RunExportLookup.Found(
            RunExportRecord(
                taskId = ref.taskId,
                conversationId = ref.thread,
                runId = runId,
                summary = summary,
                events = RunEventsStore.loadEvents(app, runId),
            ),
        )
    }

    private fun resolveRunId(ref: RemoteExportRef): String? {
        val candidates = RunRecordStore.load(app)
            .filter { it.conversationId == ref.conversationId }
            .mapNotNull { stored ->
                val summary = RunEventsStore.loadSummary(app, stored.id) ?: return@mapNotNull null
                RunCandidate(stored.id, summary.goal, stored.startedAtMs)
            }
        return resolveUniqueRunId(candidates, Redactor.text(ref.goal), ref.createdAtMs)
    }

    private fun candidateMatches(ref: RemoteExportRef, stored: com.example.shiina.runrecords.RunRecord): Boolean {
        val summary = RunEventsStore.loadSummary(app, stored.id) ?: return false
        return summary.goal == Redactor.text(ref.goal) &&
            abs(stored.startedAtMs - ref.createdAtMs) <= MATCH_WINDOW_MS
    }

    companion object {
        /** Start-time join window between the remote record and the persisted run row. */
        const val MATCH_WINDOW_MS = 120_000L

        /**
         * Pure resolver: the run id iff exactly one candidate has the
         * redacted goal and started inside the window around [createdAtMs].
         * Zero or several matches resolve to null (partial fallback), never
         * a guess. Unit-tested.
         */
        internal fun resolveUniqueRunId(
            candidates: List<RunCandidate>,
            redactedGoal: String,
            createdAtMs: Long,
        ): String? {
            val matches = candidates.filter {
                it.redactedGoal == redactedGoal && abs(it.startedAtMs - createdAtMs) <= MATCH_WINDOW_MS
            }
            return matches.singleOrNull()?.runId
        }
    }
}
