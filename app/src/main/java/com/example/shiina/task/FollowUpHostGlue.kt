package com.example.shiina.task

import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.DeliveryState
import com.example.shiina.core.run.ExportedImage
import com.example.shiina.core.run.FileFollowUpQueueStore
import com.example.shiina.core.run.FollowUpQueue
import com.example.shiina.core.run.Outbox
import com.example.shiina.core.run.QueuedFollowUp
import com.example.shiina.core.run.QueuedSource
import com.example.shiina.core.run.ResultDelivery
import com.example.shiina.core.run.RunInbox
import com.example.shiina.core.run.RunProvenance
import com.example.shiina.core.run.SteerCoordinator
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.UUID

/**
 * P31 host caller for the core follow-up stack (core/run/FollowUpQueue.kt):
 * the persistent same-conversation queue exists in :core with no app caller;
 * this glue is that caller on the Android side.
 *
 * Construction matches the core API exactly: a [FileFollowUpQueueStore]
 * over a filesDir-based file (default `task/follow-ups.json` under the
 * app's filesDir — the same style other host stores use). The ONE
 * [FollowUpQueue] this glue owns must be the instance handed to core
 * `TaskCenter(followUps = glue.queue, ...)`; TaskService does this, and a
 * second queue over the same file would diverge in memory.
 *
 * Result delivery goes through core [ResultDelivery] with the channel
 * resolved by the [TaskResultChannelPort] parameter — never a fake channel:
 * when the port returns null, prepare/send report "nothing delivered"
 * (false / null) instead of claiming success.
 */
class FollowUpHostGlue(
    store: FileFollowUpQueueStore,
    private val outbox: Outbox,
    private val channelPort: TaskResultChannelPort,
) {
    /** filesDir-based convenience: the persistent ledger lives at `task/follow-ups.json`. */
    constructor(filesDir: File, outbox: Outbox, channelPort: TaskResultChannelPort) :
        this(FileFollowUpQueueStore(File(filesDir, RELATIVE_PATH)), outbox, channelPort)

    val queue: FollowUpQueue = FollowUpQueue(store)

    /** UI-visible queue state, straight from the core queue (including claimed items). */
    val changes: StateFlow<List<QueuedFollowUp>> get() = queue.changes

    /**
     * Take the next follow-up(s) whose conversation is free (core
     * `FollowUpQueue.claimNext`): at most one per conversation, claimed in
     * memory only until the run is registered and [remove]d. Returns the
     * claimed items (each still carrying its channel provenance).
     */
    fun claimNext(
        isFree: (String) -> Boolean,
        onlyConversation: String? = null,
        alreadyStarted: (QueuedFollowUp) -> Boolean = { false },
        includeWorkerOwned: Boolean = false,
    ): List<QueuedFollowUp> = queue.claimNext(isFree, onlyConversation, alreadyStarted, includeWorkerOwned)

    /** The run began (or was deduplicated/cancelled while queued): drop the item and persist. */
    fun remove(id: String): Boolean = queue.remove(id)

    /** User-cancel (unclaimed items only, per core semantics). */
    fun cancel(id: String): QueuedFollowUp? = queue.cancel(id)

    /** Pause-all: drop every queued item and persist, returning what was dropped (core semantics). */
    fun clear(): List<QueuedFollowUp> = queue.clear()

    /** Conversation deleted: drop its queued items and persist. */
    fun dropConversation(conversationId: String) = queue.dropConversation(conversationId)

    /** Still-pending (unclaimed) items for one conversation, in order. */
    fun pendingFor(conversationId: String): List<QueuedFollowUp> = queue.pendingFor(conversationId)

    /**
     * Persist "say this as the next task in [conversationId]" (explicit
     * queueing or a steer that missed the current run). Returns false when
     * the durable write failed — callers must not report it queued then.
     */
    fun defer(
        text: String,
        conversationId: String,
        id: String = UUID.randomUUID().toString(),
        source: QueuedSource = QueuedSource.Fallback,
        provenance: RunProvenance = RunProvenance(),
        channelPeer: ChannelPeer? = null,
        channelMessageId: String? = null,
        // Persistent-worker next job: marked so the TaskService drain never
        // claims it (see QueuedFollowUp.workerOwned); the worker router does.
        workerOwned: Boolean = false,
    ): Boolean {
        if (text.isBlank()) return false
        return queue.add(
            QueuedFollowUp(
                id = id,
                conversationId = conversationId,
                text = text,
                createdAt = System.currentTimeMillis(),
                source = source,
                provenance = provenance,
                channelPeer = channelPeer,
                channelMessageId = channelMessageId,
                workerOwned = workerOwned,
            )
        )
    }

    /**
     * The defer callback seam core `SteerCoordinator(deferNext = ...)` expects:
     * `(text, messageId) -> Unit` for unconsumed steers of [conversationId].
     * The host constructs its SteerCoordinator with
     * `deferNext = glue.steerDeferral(conversationId)`; the returned id is
     * the steer message id, so the persisted item keeps the UI's identity.
     */
    fun steerDeferral(conversationId: String): (String, String) -> Unit =
        { text, messageId -> defer(text, conversationId, id = messageId) }

    /**
     * P31: construct the per-run [SteerCoordinator] over its live
     * [RunInbox] (`RunHandle.inbox`), with unconsumed steers deferred into
     * this glue's persistent queue via [steerDeferral]. The caller owns the
     * lifecycle: `steer`/`withdrawSteer` while the run is live, and
     * `handoffUnconsumed(cancelled = ...)` once the run ends so leftovers
     * land here as the next task instead of vanishing with the inbox.
     * [loopState]/[mcpExternalId] stay the caller's real reads (runner state
     * / MCP external id), never invented here.
     */
    fun steerCoordinatorFor(
        inbox: RunInbox,
        conversationId: String,
        stopPressed: () -> Boolean = { false },
        mcpExternalId: () -> String? = { null },
        loopState: () -> TaskState? = { null },
    ): SteerCoordinator = SteerCoordinator(
        inbox = inbox,
        deferNext = steerDeferral(conversationId),
        stopPressed = stopPressed,
        mcpExternalId = mcpExternalId,
        loopState = loopState,
    )

    /**
     * Core ResultDelivery.prepare for [peer]'s channel. False (and nothing
     * prepared) when the channel port has no channel for the peer.
     */
    suspend fun prepareResult(
        peer: ChannelPeer,
        result: Delivery.Result,
        files: List<ExportedImage> = emptyList(),
    ): Boolean {
        val channel = channelPort.channelFor(peer) ?: return false
        ResultDelivery.prepare(outbox, channel, peer, result, files)
        return true
    }

    /**
     * Core ResultDelivery.send for [peer]'s channel. Null (nothing sent)
     * when the channel port has no channel for the peer; otherwise the
     * real DeliveryState from the core outbox round-trip.
     */
    suspend fun sendResult(peer: ChannelPeer, result: Delivery.Result): DeliveryState? {
        val channel = channelPort.channelFor(peer) ?: return null
        return ResultDelivery.send(outbox, channel, peer, result)
    }

    /**
     * P31: prepare + send in one call, true ONLY when the core send reports
     * [DeliveryState.Delivered]. A Failed/Uncertain/Pending state is not
     * delivery (core has already recorded its failure/uncertainty notice
     * for RunRecovery's told-checks), and a missing channel/preparation is
     * not delivery either — callers fall back to the local result
     * notification on false instead of claiming the user got the result.
     */
    suspend fun deliverResult(
        peer: ChannelPeer,
        result: Delivery.Result,
        files: List<ExportedImage> = emptyList(),
    ): Boolean {
        if (!prepareResult(peer, result, files)) return false
        return sendResult(peer, result) == DeliveryState.Delivered
    }

    companion object {
        const val RELATIVE_PATH = "task/follow-ups.json"
    }
}
