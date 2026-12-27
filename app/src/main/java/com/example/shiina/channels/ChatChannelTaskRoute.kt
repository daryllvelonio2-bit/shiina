package com.example.shiina.channels

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.shiina.chat.ChatState
import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.DeliveryState
import com.example.shiina.core.run.ExportedImage
import com.example.shiina.core.run.RunId
import com.example.shiina.diagnostics.DiagLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * P199 app-side: [ChannelTaskRoute] backed by the live [ChatState]
 * (Shiina `channelTaskGateway` analogue over Shiina's chat):
 * - Each channel threadId maps to its own conversation (persisted in
 *   `filesDir/channels/thread-map.json` via [ThreadConversationMap]);
 *   a new owner message is sent into that conversation IN THE BACKGROUND
 *   ([ChatState.sendInBackground]) — the user's open conversation, draft
 *   and in-flight chat work are never switched or cleared — so channel
 *   tasks are full-parity tasks with the same cards/results as in-app
 *   tasks, persisted to the thread's own conversation.
 * - Answers/confirms go to the waiting ask of the thread's conversation
 *   ([ChatState.channelAnswer] / [ChatState.channelConfirm] with its id)
 *   — reply-1 approvals resume the run without opening anything.
 * - Stop cancels the run / stops the thread's running task.
 *
 * Delivery back to the channel (results, asks, screenshots) rides the
 * [com.example.shiina.core.run.Outbox] in the runtimes: the host calls
 * [deliverResult] when a channel-originated task finishes.
 *
 * Completion delivery (P199): [newTask] queues the originating peer per
 * conversation together with the stored-outcome/card baseline at send
 * time and starts a per-conversation delivery poller (the ShiinaApp idle
 * observer covers the open conversation too). [deliverSettledIfPending]
 * sends the settled reply back through the durable outbox exactly once
 * per stored outcome/card: the last NEW stored outcome covers plain
 * front-desk chats (no task card), guest turns and task results alike; a
 * terminal Failed/Cancelled card with no new outcome falls back to the
 * fixed failure/cancelled line. Process-death pending loss remains the
 * named gap (in-memory queue); screenshots ride only real inbox files
 * (see [deliverResult]).
 *
 * Guest turns (P194): a group non-owner the switches keep off phone tasks
 * gets a chat-only guest turn (RunSpec.guest via ChatState's guest seam)
 * instead of no turn; the pending entry is recorded the same way and its
 * settled bubble is delivered back like any other reply.
 */
class ChatChannelTaskRoute(
    context: Context,
    private val chat: ChatState,
    // IMP-155: the delivery poller runs on Dispatchers.Default — the old
    // Main dispatcher woke the UI thread every 1.5s for up to the whole
    // turn (and, with no deadline, forever for a turn that never settled).
    // Main is still entered explicitly (withContext) around the ChatState
    // calls that require it, inside deliverSettledIfPending.
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : ChannelTaskRoute {

    private val app = context.applicationContext
    private val threads = ThreadConversationMap(app)

    /** conversationId -> queue of originating peers, recorded in [newTask]
     *  (FIFO: several channel messages can queue behind one desk turn) until
     *  delivery ([deliverSettledIfPending]) sends the settled reply.
     *  [baselineAssistantId]/[baselineCardId] are the last stored outcome /
     *  task card already in the conversation before the send, so only a NEW
     *  outcome/card counts as the reply. In-memory only: process death loses
     *  pending entries (named limitation; the durable thread map still
     *  routes follow-ups). */
    private data class PendingResult(
        val peer: ChannelPeer,
        val messageId: String,
        val baselineAssistantId: String?,
        val baselineCardId: String?,
    )
    private val pendingResults = mutableMapOf<String, java.util.ArrayDeque<PendingResult>>()
    private val deliveredRunKeys = mutableSetOf<String>()

    /** Message ids already started here: a replayed journal delivery (crash
     *  between send and ack, or an older stuck journal) must not start the
     *  same channel message twice. */
    private val startedMessages = ChannelMessageDedupe()

    override fun activeAsk(threadId: String): Delivery.Ask? {
        // Asks are per conversation; the thread's own conversation is read
        // directly, whether or not it is the open one.
        val conversationId = threads.conversationOf(threadId) ?: return null
        return chat.channelActiveAsk(conversationId)
    }

    override suspend fun newTask(peer: ChannelPeer, messageId: String, text: String) {
        // P194 guest parity (Shiina TaskRun.guest): a group non-owner the
        // switches keep off phone tasks gets a chat-only guest turn
        // instead of no turn at all — the conversation is marked guest
        // and ChatState.send runs it as a RunSpec.guest run (no phone
        // capability, no owner data; the desk is never reached, and a
        // desk dispatch attempt refuses as guest_chat_only). Identity and
        // policy are the runtime's own checks — isOwnerSender (groups:
        // peerId == bound owner) and allowsPhoneTasks, the same checks
        // the gateway wrapper gates on; no identity logic is invented
        // here. Owner and private turns are unchanged: isOwnerSender is
        // true for both, so they never take the guest branch. A peer on
        // an unregistered channel (runtime null) keeps the previous
        // behaviour (normal send) — nothing here invents a policy for it.
        val runtime = ShiinaChannels.runtimeFor(app, peer.channelId)
        val guest = runtime != null && !runtime.isOwnerSender(peer) && !runtime.allowsPhoneTasks(peer)
        var startedConversationId: String? = null
        withContext(Dispatchers.Main) {
            if (!startedMessages.claim(messageId)) {
                DiagLog.record("channel_duplicate_message_dropped", "${peer.channelId} msg=$messageId")
                return@withContext
            }
            val conversationId = resolveThread(peer)
            if (guest) chat.markGuestConversation(conversationId, peer.peerId)
            // Baselines BEFORE the send, from the stored snapshot (valid
            // whether or not this conversation is open): anything settled
            // after this point (a new stored outcome, or a new terminal
            // card) is the reply.
            val before = chat.channelSnapshot(conversationId)
            val baselineAssistantId = before.assistants.lastOrNull()?.first
            val baselineCardId = before.cards.lastOrNull()?.first
            if (!chat.sendInBackground(text, conversationId, remoteTaskId = null, channelPeer = peer)) return@withContext
            synchronized(pendingResults) {
                pendingResults.getOrPut(conversationId) { java.util.ArrayDeque() }
                    .addLast(PendingResult(peer, messageId, baselineAssistantId, baselineCardId))
            }
            startedConversationId = conversationId
            DiagLog.record(
                if (guest) "channel_guest_task_started" else "channel_task_started",
                "${peer.channelId} msg=$messageId",
            )
        }
        // Delivery no longer waits for this conversation to be opened: a
        // poller delivers each settled reply whenever it lands.
        startedConversationId?.let(::ensureDeliveryPolling)
    }

    override suspend fun answer(threadId: String, askId: String, text: String): Boolean {
        val conversationId = threads.conversationOf(threadId) ?: return false
        return withContext(Dispatchers.Main) {
            chat.channelAnswer(text, askId, conversationId)
        }
    }

    override suspend fun confirm(threadId: String, askId: String, choice: ConfirmChoice): Boolean {
        val conversationId = threads.conversationOf(threadId) ?: return false
        return withContext(Dispatchers.Main) {
            chat.channelConfirm(choice, askId, conversationId)
        }
    }

    override suspend fun stop(runId: RunId) {
        withContext(Dispatchers.Main) { chat.channelStop(runId.value) }
    }

    override suspend fun stopThread(peer: ChannelPeer, messageId: String, text: String): Boolean {
        val (wasRunning, conversationId) = withContext(Dispatchers.Main) {
            val cid = resolveThread(peer)
            val running = chat.channelHasRunningTask(cid)
            if (running) chat.channelStopConversation(cid)
            running to cid
        }
        if (wasRunning) {
            // The "Stopped." reply below is this thread's answer; drop the
            // pending entries so the idle observer does not also deliver a
            // second "Task cancelled." for the same stop.
            synchronized(pendingResults) { pendingResults.remove(conversationId) }
            // Best-effort reply back to the channel thread.
            scope.launch {
                runCatching {
                    val runtime = ShiinaChannels.runtimeFor(app, peer.channelId) ?: return@launch
                    runtime.outbox().deliver(
                        runtime.channel, peer,
                        Delivery.Result("stopped:$messageId", peer.threadId, "Stopped."),
                    )
                }
            }
        }
        return wasRunning
    }

    override suspend fun cancelAsk(threadId: String) {
        val conversationId = threads.conversationOf(threadId) ?: return
        withContext(Dispatchers.Main) {
            chat.channelConfirm(
                ConfirmChoice.Deny,
                chat.channelActiveAsk(conversationId)?.askId.orEmpty(),
                conversationId,
            )
        }
    }

    /** True while [conversationId] has a channel-originated turn awaiting delivery. */
    fun hasPendingResult(conversationId: String?): Boolean =
        conversationId != null && synchronized(pendingResults) {
            pendingResults[conversationId]?.isNotEmpty() == true
        }

    /** Conversations with a delivery poller already running (see [ensureDeliveryPolling]). */
    private val pollingConversations = mutableSetOf<String>()

    /**
     * Deliver [conversationId]'s pending replies as they settle, without the
     * conversation ever needing to be opened: one lightweight poller per
     * conversation tries [deliverSettledIfPending] until the queue drains
     * (a stop clears it, which ends the poller too). Claims inside
     * [deliverSettledIfPending] keep this from ever duplicating the host
     * observer's deliveries for the open conversation.
     */
    private fun ensureDeliveryPolling(conversationId: String) {
        synchronized(pollingConversations) {
            if (!pollingConversations.add(conversationId)) return
        }
        // IMP-155: runs on the scope's Dispatchers.Default (see constructor),
        // polls with ChannelBackoff jitter instead of a fixed 1.5s Main
        // cadence, pauses while offline, and gives up after
        // DELIVERY_POLL_TTL_MS so a turn that never settles cannot hold a
        // poller (and its wakeups) forever. TTL expiry leaves the pending
        // entry queued: the host's idle observer still delivers whenever the
        // conversation next settles/open, and a later channel message in the
        // same thread restarts the poller via newTask.
        // IMP-155 gap-fix: launch on Dispatchers.Default explicitly — the
        // injected scope is the host's rememberCoroutineScope() (Main), so
        // scope.launch would wake the UI thread every poll again. Jittered
        // (default fraction) per the TTL/backoff comment above; Main is
        // still entered explicitly around ChatState calls inside
        // deliverSettledIfPending. Also honour the TTL while offline: cap
        // the sleep at the remaining lifetime so an offline poller exits
        // near its deadline instead of one full cap past it.
        scope.launch(Dispatchers.Default) {
            val backoff = ChannelBackoff(initialMs = DELIVERY_POLL_MS, online = ::isOnline)
            val deadlineMs = System.currentTimeMillis() + DELIVERY_POLL_TTL_MS
            try {
                while (hasPendingResult(conversationId) && System.currentTimeMillis() < deadlineMs) {
                    runCatching { deliverSettledIfPending(conversationId) }
                    if (!hasPendingResult(conversationId)) break
                    val remainingMs = deadlineMs - System.currentTimeMillis()
                    if (remainingMs <= 0L) break
                    delay(minOf(backoff.nextDelayWhileOffline(), remainingMs))
                }
            } finally {
                synchronized(pollingConversations) { pollingConversations.remove(conversationId) }
            }
        }
    }

    /** True when some network reports INTERNET — the offline pause check. Defensive (true on any read failure, same idiom as BuiltinShellManager.wifiConnected). */
    private fun isOnline(): Boolean = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return false
        @Suppress("DEPRECATION")
        cm.allNetworks.any {
            cm.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }
    }.getOrDefault(true)

    /**
     * Delivery entry (the ShiinaApp idle observer for the open conversation,
     * and the per-conversation poller from [ensureDeliveryPolling] for every
     * other): for the oldest pending entry of [conversationId], once that
     * conversation has no live work left, picks the settled reply from its
     * STORED snapshot ([ChatState.channelSnapshot]) via [settledChannelReply]
     * — the last NEW stored outcome (plain desk chats and guest turns have
     * no task card, so a card-only trigger never delivered them), else a new
     * terminal Failed/Cancelled card's fixed line — and sends it through
     * [deliverResult] exactly once (claimed in [deliveredRunKeys] before the
     * send, so repeated emissions and concurrent callers cannot duplicate
     * it). Loops so several queued channel messages each get their reply.
     * Works whether or not [conversationId] is open. Returns true when at
     * least one delivery was made. The outbox outcome is logged honestly: a
     * Failed/Uncertain send is recorded as not-delivered instead of claiming
     * delivery (the outbox keeps the terminal record by delivery id, so the
     * same reply is not resent).
 * Screenshots/files (IMP-182): the settled reply's task media rides
 * along — generated photos from the stored turn and screenshot frames
 * from [com.example.shiina.chat.SourcePixelStore] (live session when
 * the run is still resident, the persisted `source-pixels/` files
 * otherwise) — selected by [TaskResultMedia] and sent as
 * [Delivery.Image] through the durable outbox. The live-media-ids-have-
 * no-file gap is closed: frames are disk-backed once bound.
     */
    suspend fun deliverSettledIfPending(conversationId: String): Boolean {
        var deliveredAny = false
        while (true) {
            val pending = synchronized(pendingResults) {
                pendingResults[conversationId]?.peekFirst()
            } ?: return deliveredAny
            val snapshot = withContext(Dispatchers.Main) { chat.channelSnapshot(conversationId) }
            if (snapshot.working) return deliveredAny
            val delivered = synchronized(deliveredRunKeys) { deliveredRunKeys.toSet() }
            // Rescue first: a succeeded task whose answer never landed as a
            // stored report turn (its desk reporting was dropped by a
            // conversation switch) still has its answer on the session; it
            // must win over the desk's intermediate "checking" outcome,
            // which the snapshot still lists as the last stored reply.
            val rescue = snapshot.answers.entries.lastOrNull { (taskId, answer) ->
                answer.isNotBlank() && taskId != pending.baselineCardId &&
                    "task:$taskId" !in delivered &&
                    snapshot.cards.lastOrNull { it.first == taskId }?.second == "Done"
            }
            val (runKey, text) = if (rescue != null) {
                "task:${rescue.key}" to rescue.value
            } else {
                settledChannelReply(
                    pending.baselineAssistantId, pending.baselineCardId,
                    snapshot.assistants, snapshot.cards, delivered,
                ) ?: return deliveredAny
            }
            // Claim before sending so a concurrent observer cannot send twice.
            if (!synchronized(deliveredRunKeys) { deliveredRunKeys.add(runKey) }) {
                popPending(conversationId, pending)
                continue
            }
            val state = deliverResult(
                pending.peer, runKey, text,
                resultMedia = TaskResultMedia.select(
                    screenshotPaths = snapshot.screenshotPathsFor(runKey, conversationId),
                    photoPaths = snapshot.photoPathsFor(runKey),
                    sizeOf = { rel -> workspaceExportSize(conversationId, rel) },
                ),
            )
            popPending(conversationId, pending)
            deliveredAny = true
            DiagLog.record(
                if (state == DeliveryState.Delivered) "channel_result_delivered"
                else "channel_result_delivery_not_delivered",
                "${pending.peer.channelId} run=$runKey state=$state",
            )
        }
    }

    private fun popPending(conversationId: String, pending: PendingResult) {
        synchronized(pendingResults) {
            val queue = pendingResults[conversationId] ?: return
            if (queue.peekFirst() == pending) queue.pollFirst()
            if (queue.isEmpty()) pendingResults.remove(conversationId)
        }
    }

    /**
     * Host seam (ShiinaApp task-completion observer): deliver a finished
     * channel task's result (+ screenshots/files, IMP-182) back to its
     * originating thread through the durable outbox. Media are the
     * task's exported images ([ExportedImage] from [TaskResultMedia]):
     * screenshot frames and generated photos under the conversation
     * workspace, delivered as [Delivery.Image] only when the channel
     * supports images. The legacy inbox-file form ([screenshotPaths])
     * still works for callers that hand over raw inbox names.
     */
    suspend fun deliverResult(
        peer: ChannelPeer,
        runKey: String,
        text: String,
        screenshotPaths: List<String> = emptyList(),
        resultMedia: List<ExportedImage> = emptyList(),
    ): DeliveryState? {
        val runtime = ShiinaChannels.runtimeFor(app, peer.channelId) ?: return null
        val outbox = runtime.outbox()
        val conversationId = threads.conversationOf(peer.threadId).orEmpty()
        val selected = resultMedia.ifEmpty {
            // Legacy callers: raw inbox file names under the thread inbox.
            TaskResultMedia.select(
                screenshotPaths = screenshotPaths,
                photoPaths = emptyList(),
                sizeOf = { rel ->
                    if (rel.startsWith("inbox/")) {
                        val f = java.io.File(
                            app.filesDir,
                            "workspace/${peer.threadId}/inbox/${rel.removePrefix("inbox/")}",
                        )
                        if (f.isFile) f.length() else 0L
                    } else 0L
                },
            )
        }
        val record = outbox.deliver(
            runtime.channel, peer,
            Delivery.Result(com.example.shiina.core.run.RunDeliveryIds.result(runKey), peer.threadId, text),
        )
        if (runtime.channel.supportsImages) {
            for ((index, image) in selected.withIndex()) {
                outbox.deliver(
                    runtime.channel, peer,
                    Delivery.Image(
                        // One id per image so a retry never re-uploads a
                        // sibling that already landed (core ResultDelivery
                        // uses the same `${result.id}:image:$index` shape).
                        id = "${com.example.shiina.core.run.RunDeliveryIds.result(runKey)}:image:$index",
                        threadId = peer.threadId,
                        uri = image.uri,
                        name = image.name,
                        size = image.size,
                        sha256 = image.sha256,
                    ),
                )
            }
            if (selected.isNotEmpty()) {
                DiagLog.record(
                    "channel_result_media_delivered",
                    "${peer.channelId} run=$runKey images=${selected.size}",
                )
            }
        }
        return record.state
    }

    /**
     * Byte size of a selected workspace-relative export under
     * [conversationId]'s sandbox workspace (`filesDir/workspaces/...`),
     * 0 when the file is missing — the [TaskResultMedia] drop rule.
     * Screen frames live in the pixel store's own dir instead: a
     * `screens/...` path resolves through
     * [com.example.shiina.chat.SourcePixelStore] (memory or its
     * persisted `source-pixels/` files), never the workspace dir.
     */
    private fun workspaceExportSize(conversationId: String, rel: String): Long {
        if (rel.startsWith("screens/")) {
            val name = rel.removePrefix("screens/")
            val mediaId = name.substringBeforeLast('.', "").substringAfterLast('_').toIntOrNull() ?: return 0L
            val runPart = name.substringBeforeLast('.', "").substringBeforeLast('_', "")
            val runId = runPart.takeIf { it.isNotBlank() }
            val bytes = com.example.shiina.chat.SourcePixelStore.get(runId, mediaId) ?: return 0L
            return bytes.size.toLong()
        }
        val dir = com.example.shiina.files.SandboxWorkspaceDirs.dirFor(app, conversationId)
        val f = java.io.File(dir, rel)
        return if (f.isFile) f.length() else 0L
    }

    /**
     * The thread's conversation id, assigning a fresh one when the thread
     * has none yet. Deliberately does NOT open it: channel turns run in the
     * background (see [ChatState.sendInBackground]) so the user's open
     * conversation is never taken over by an incoming channel message.
     */
    private fun resolveThread(peer: ChannelPeer): String =
        threads.conversationOf(peer.threadId)
            ?: threads.assign(peer.threadId, newConversationTitle(peer))

    private fun newConversationTitle(peer: ChannelPeer): String =
        "Channel · ${peer.channelId}"

    private companion object {
        /**
         * How often a conversation's delivery poller re-checks for a settled
         * reply. IMP-155: the poller now runs on Dispatchers.Default with
         * [ChannelBackoff] jitter (this value is the backoff's initial step,
         * doubling to a 30s cap) and a hard TTL — a turn that never settles
         * drops the poller instead of polling Main forever.
         */
        const val DELIVERY_POLL_MS = 1500L

        /** IMP-155: delivery poller lifetime cap (30 min). On expiry the pending entry stays queued for the host idle observer / next message. */
        const val DELIVERY_POLL_TTL_MS = 30L * 60L * 1_000L
    }
}

/**
 * Which settled reply (if any) an idle channel conversation should send
 * back for one pending entry. Pure, so the selection is unit-testable
 * without a live [ChatState].
 *
 * - [assistants] are the conversation's stored assistant outcomes (id to
 *   text) in stored order; the LAST one that is new
 *   ([baselineAssistantId] is the outcome already present before the
 *   channel send), non-blank and not in [deliveredKeys] wins, keyed
 *   `msg:<id>`. This covers plain front-desk chats and guest turns (no
 *   task card at all), task result outcomes and desk follow-up outcomes —
 *   the reply landing last in the thread's own conversation.
 * - Otherwise, the last NEW task card ([baselineCardId]) in a terminal
 *   Failed/Cancelled phase yields its fixed line, keyed by the card id;
 *   a Done card without a new bubble (or a still-running card) yields
 *   null, never a stale card from an earlier turn.
 *
 * [cards] are (card id to phase name) in items order. Returns the
 * delivery runKey to text, or null when nothing has settled yet.
 */
internal fun settledChannelReply(
    baselineAssistantId: String?,
    baselineCardId: String?,
    assistants: List<Pair<String, String>>,
    cards: List<Pair<String, String>>,
    deliveredKeys: Set<String>,
): Pair<String, String>? {
    val assistant = assistants.lastOrNull { (id, text) ->
        id != baselineAssistantId && text.isNotBlank() && "msg:$id" !in deliveredKeys
    }
    if (assistant != null) return "msg:${assistant.first}" to assistant.second
    val card = cards.lastOrNull { (id, _) -> id != baselineCardId && id !in deliveredKeys } ?: return null
    return when (card.second) {
        "Failed" -> card.first to "That task didn't finish. Open Shiina to see what happened."
        "Cancelled" -> card.first to "Task cancelled."
        else -> null
    }
}

/**
 * Bounded set of channel message ids already started by
 * [ChatChannelTaskRoute.newTask]. [claim] returns true only for the first
 * delivery of an id; a replay (journal redelivery after a crash between
 * send and ack, or a stuck pre-fix journal) is dropped instead of starting
 * the same user message again. Pure, so the rule is unit-testable.
 * In-memory only and FIFO-trimmed: the durable journal ack is the primary
 * stop against replay, this is the belt-and-braces layer.
 */
internal class ChannelMessageDedupe(private val capacity: Int = 512) {
    private val seen = LinkedHashSet<String>()

    @Synchronized
    fun claim(messageId: String): Boolean {
        if (!seen.add(messageId)) return false
        while (seen.size > capacity) seen.remove(seen.first())
        return true
    }
}

/**
 * P199: channel threadId -> conversationId map, persisted at
 * `filesDir/channels/thread-map.json`. Deleting the conversation drops
 * its mapping on next assign (stale ids are replaced, never reused
 * blindly — the store's find() gates it).
 */
class ThreadConversationMap(context: Context) {

    private val file = java.io.File(
        java.io.File(context.applicationContext.filesDir, "channels"),
        "thread-map.json",
    )
    private val store = com.example.shiina.chat.ConversationStore.of(context)
    private val lock = Any()
    private val map = LinkedHashMap<String, String>()

    init {
        runCatching {
            if (file.isFile) {
                val o = org.json.JSONObject(file.readText())
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k] = o.optString(k).takeIf { it.isNotBlank() } ?: continue
                }
            }
        }
        // Drop stale mappings whose conversation was deleted.
        val stale = map.entries.filter { store.find(it.value) == null }.map { it.key }
        if (stale.isNotEmpty()) {
            stale.forEach { map.remove(it) }
            persistLocked()
        }
    }

    fun conversationOf(threadId: String): String? = synchronized(lock) { map[threadId] }

    @Synchronized
    fun assign(threadId: String, title: String): String {
        map[threadId]?.let { existing ->
            if (store.find(existing) != null) return existing
            map.remove(threadId)
        }
        val created = store.create(title = title)
        map[threadId] = created.id
        persistLocked()
        return created.id
    }

    private fun persistLocked() {
        runCatching {
            file.parentFile?.mkdirs()
            val o = org.json.JSONObject()
            map.forEach { (k, v) -> o.put(k, v) }
            com.example.shiina.core.workspace.AtomicFiles.write(file, o.toString(), durable = true)
        }
    }
}
