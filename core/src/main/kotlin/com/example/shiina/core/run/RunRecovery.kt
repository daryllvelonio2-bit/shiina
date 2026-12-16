package com.example.shiina.core.run

import com.example.shiina.core.agent.StopSummary
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.run.record.RunRecords
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/** Several things to tell scheduled triggers on recovery; the host forwards them to the schedule runtime. P25/P31 (core). */
interface TriggerOutcomes {
    fun interrupted(key: String, reason: String)
    fun delivered(key: String)
    fun actionFailed(key: String, reason: String)
}

/**
 * Cleanup for "interrupted runs" (pure-core version): resend existing replies, never resend ones of uncertain status, otherwise notify "run interrupted" and write it into the conversation.
 * Two entry points: [recover] after a process restart (once per process; later calls do nothing),
 * and [settleInterrupted] when the task service is destroyed while the process lives. **Never resume from the middle**: screen state cannot be restored.
 *
 * "Already notified" has no separate field; look at the delivery ledger: a run without a reply records an `interrupted:<run>` notice, uncertain or failed deliveries record their corresponding notice;
 * with a record, nothing more is handled. A run whose reply was delivered converts straight to Ended. So both entry points, called repeatedly, notify only once.
 *
 * The seams with the host are functions only: [channels] gets a real Channel by channel id (a local task's peer comes from [localPeer]; the host's
 * local channel implementation delivers for real), [hasTurn]/[appendTurn] are conversation storage, [records] reads only the last persisted events to fill in the account.
 * Wording uses fixed English explanations (the same approach as kind/result delivery headings); the host's notification channel sends accordingly.
 */
class RunRecovery(
    private val store: RunStore,
    private val outbox: Outbox,
    private val channels: (String) -> Channel?,
    private val triggers: TriggerOutcomes,
    private val scope: CoroutineScope,
    private val records: RunRecords? = null,
    /** Whether this conversation already has a turn numbered [runId] (dedup for back-filled turns). */
    private val hasTurn: (threadId: String, runId: String) -> Boolean = { _, _ -> false },
    /** Write the interruption account into the conversation; the host takes it from conversation storage, with the run-creation generation (epoch); an expired write-back does not resurrect a deleted conversation. */
    private val appendTurn: (threadId: String, turn: Turn, epoch: Long) -> Unit = { _, _, _ -> },
    /** Reply address for local tasks; channel tasks use the peer stored in the record. Defaults to Shiina's local-peer shape. */
    private val localPeer: (threadId: String) -> ChannelPeer = { ChannelPeer(LOCAL_CHANNEL_ID, "phone-owner", it) },
    private val label: (String) -> String = { it },
    private val appLabel: (String) -> String = { it },
    private val languageTag: () -> String? = { null },
    /** On first recovery, withdraw previous-process notifications left in the shade with nobody to take them (the host does this; failure does not block cleanup). */
    private val clearStaleNotices: () -> Unit = {},
) {
    private val done = AtomicBoolean(false)
    private val lock = Mutex()

    /** Marking completes synchronously here (runs opened later are untouched); cleanup proceeds slowly in [scope]. Returns the runs marked interrupted this time; empty when not the first call. */
    fun recover(live: Set<RunId> = emptySet()): List<StoredRun> {
        if (!done.compareAndSet(false, true)) return emptyList()
        // A scheduled task still queued and never started executing does not count as interrupted (see RunStore.interruptUnfinished), and gets no "interrupted" / "result pending" notice;
        // the schedule side redispatches its slot.
        val interrupted = store.interruptUnfinished(live)
        runCatching(clearStaleNotices)
        settleInterrupted()
        return interrupted
    }

    /**
     * Settle all interrupted, not-yet-notified runs once. Called on the spot when the task service is destroyed (the process lives, so the user need not wait for the next launch to know),
     * and the startup [recover] also sweeps once, catching anything killed unfinished on the spot.
     */
    fun settleInterrupted() {
        scope.launch {
            lock.withLock {
                store.all().filter { it.phase == RunPhase.Interrupted && !told(it) }
                    .forEach { run ->
                        try {
                            settle(run)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // One bad entry does not block the rest; it has not been notified yet, so the next launch retries it.
                        }
                    }
            }
        }
    }

    /** Candidate ids for delivery bookkeeping: first recognize the prepared entry in the ledger; when the ledger has none, build the same shape from the run id. */
    private fun resultId(run: StoredRun): String =
        run.deliveryId ?: RunDeliveryIds.result(run.id.value)

    private fun noticeIds(run: StoredRun): List<String> =
        if (outbox.get(resultId(run))?.delivery is Delivery.Result) {
            // uncertain:/failed: `uncertain:`/`failed:` are Shiina ledger-shaped notice ids and `:notice` is ResultDelivery's actually-written id; both are recognized.
            listOf(uncertainNotice(resultId(run)), failedNotice(resultId(run)), "${resultId(run)}:notice")
        } else {
            listOf(interruptedNotice(run.id.value))
        }

    private fun told(run: StoredRun) = noticeIds(run).any { outbox.get(it) != null }

    private suspend fun settle(run: StoredRun) {
        run.triggerWindowKey?.let { triggers.interrupted(it, "run interrupted before the result was confirmed") }
        val peer = run.channelPeer ?: localPeer(run.threadId)
        val channel = channels(peer.channelId) ?: return
        val deliveryId = resultId(run)
        val prior = outbox.get(deliveryId)
        val reply = run.reply ?: (prior?.delivery as? Delivery.Result)?.text
        // A reply in hand is worth one resend attempt (a local task's reply held only in the ledger, never entering channel delivery, also goes to the local channel);
        // when the status is uncertain, Outbox never resends and ResultDelivery only records a notice. Only without a reply does the interruption account below run.
        if (reply != null) {
            val result = prior?.delivery as? Delivery.Result
                ?: Delivery.Result(deliveryId, run.threadId, reply, restored = true, title = "Recovered result")
            val state = ResultDelivery.send(outbox, channel, peer, result)
            when (state) {
                DeliveryState.Delivered -> finish(run, reply)
                else -> Unit // ResultDelivery has recorded the failure/uncertainty notice for the entire batch.
            }
        } else {
            val said = run.userText ?: run.goal
            val turnId = interruptedNotice(run.id.value)
            if (!hasTurn(run.threadId, turnId)) {
                val summary = interruptedSummary(run, said)
                val outcome = listOfNotNull(RECOVER_INTERRUPTED_TURN, summary).joinToString("\n")
                appendTurn(run.threadId, Turn(said, outcome, "failed", runId = turnId), run.epoch)
            }
            outbox.deliver(channel, peer, Delivery.Notice(turnId, run.threadId,
                "The task was interrupted before it finished: ${said.takeWhole(40)}"))
        }
    }

    /** Read only the last persisted events to fill in the account; when the record was cleaned or is unreadable, still keep the generic interruption reason. */
    private suspend fun interruptedSummary(run: StoredRun, said: String): String? {
        val id = run.recordId ?: return null
        val events = try {
            records?.events(id).orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        if (!StopSummary.worthSaying(events, null)) return null
        val text = StopSummary.plain(said, events, null, label, appLabel, language = languageTag())
        return text.takeWhole(RECOVERY_SUMMARY_CHARS) + if (text.length > RECOVERY_SUMMARY_CHARS) "…" else ""
    }

    private fun finish(run: StoredRun, reply: String) {
        store.save(run.copy(phase = RunPhase.Ended, roundInProgress = false))
        run.triggerWindowKey?.let { key ->
            if (run.runSucceeded == false) triggers.actionFailed(key, reply) else triggers.delivered(key)
        }
    }

    companion object {
        private const val RECOVERY_SUMMARY_CHARS = 2_400
        private const val RECOVER_INTERRUPTED_TURN = "This task was interrupted before it finished, so it was not continued from the middle."

        internal fun uncertainNotice(resultId: String) = "uncertain:$resultId"
        internal fun failedNotice(resultId: String) = "failed:$resultId"
        internal fun interruptedNotice(runId: String) = "interrupted:$runId"

        /** [run] Delivery records [run] cleanup may need to check: the result itself (both id shapes) and the three kinds of notice. */
        internal fun receiptsOf(run: StoredRun): Set<String> {
            val result = run.deliveryId ?: RunDeliveryIds.result(run.id.value)
            return setOf(result, RunDeliveryIds.result(run.id.value), uncertainNotice(result), failedNotice(result), "$result:notice", interruptedNotice(run.id.value))
        }

        /**
         * The delivery ledger keeps only the most recent records with results; records a not-yet-settled (not [RunPhase.Ended]) run needs during cleanup must not be trimmed with them,
         * or the next cleanup would think it was never notified and resend an uncertain result. Keep these when trimming the ledger.
         */
        fun receiptsToKeep(runs: List<StoredRun>): Set<String> =
            runs.filter { it.phase != RunPhase.Ended }.flatMapTo(mutableSetOf()) { receiptsOf(it) }
    }
}

/** The local channel's id shape (the host's local channel registers under the same id in [channels] resolution). */
const val LOCAL_CHANNEL_ID = "local"
