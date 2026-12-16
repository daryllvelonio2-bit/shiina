package com.example.shiina.channels

import android.content.Context
import com.example.shiina.chat.ChatState
import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.RunId
import com.example.shiina.diagnostics.DiagLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * P199 app-side: [ChannelTaskRoute] backed by the live [ChatState]
 * (Shiina `channelTaskGateway` analogue over Shiina's chat):
 * - Each channel threadId maps to its own conversation (persisted in
 *   `filesDir/channels/thread-map.json` via [ThreadConversationMap]);
 *   a new owner message opens/creates that conversation and sends it
 *   through the real chat path (fillDraft + send), so channel tasks are
 *   full-parity tasks with the same cards/results as in-app tasks.
 * - Answers/confirms go to the waiting ask of the ACTIVE conversation
 *   after opening the thread's conversation ([ChatState.channelAnswer] /
 *   [ChatState.channelConfirm]) — reply-1 approvals resume the run.
 * - Stop cancels the run / stops the thread's running task.
 *
 * Delivery back to the channel (results, asks, screenshots) rides the
 * [com.example.shiina.core.run.Outbox] in the runtimes: the host calls
 * [deliverResult] when a channel-originated task finishes.
 *
 * Completion delivery (P199): [newTask] records the originating peer per
 * conversation and the ShiinaApp idle observer calls [deliverIfPending]
 * on a terminal task card (Done/Failed/Cancelled), delivering the answer
 * text through the durable outbox exactly once per card. Desk-only
 * replies (no task card) and process-death pending loss are the named
 * remaining gaps; screenshots ride only real inbox files (see
 * [deliverIfPending]).
 *
 * Guest turns (P194): a group non-owner the switches keep off phone tasks
 * gets a chat-only guest turn (RunSpec.guest via ChatState's guest seam)
 * instead of no turn; the pending result is recorded the same way, so
 * the same card-keyed delivery gap applies to pure-chat guest answers.
 */
class ChatChannelTaskRoute(
    context: Context,
    private val chat: ChatState,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
) : ChannelTaskRoute {

    private val app = context.applicationContext
    private val threads = ThreadConversationMap(app)

    /** conversationId -> originating peer, recorded in [newTask] until the
     *  host observer ([deliverIfPending]) reports the terminal state.
     *  In-memory only: process death loses the pending entry (named
     *  limitation; the durable thread map still routes follow-ups). */
    private data class PendingResult(val peer: ChannelPeer, val messageId: String)
    private val pendingResults = mutableMapOf<String, PendingResult>()
    private val deliveredRunKeys = mutableSetOf<String>()

    override fun activeAsk(threadId: String): Delivery.Ask? {
        // Asks are per active conversation; opening is a UI-state change we
        // only do on message routing, so reads stay on the open thread.
        if (threads.conversationOf(threadId) != chat.conversationId) return null
        return chat.channelActiveAsk()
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
        withContext(Dispatchers.Main) {
            val conversationId = openThread(peer)
            if (guest) chat.markGuestConversation(conversationId, peer.peerId)
            chat.fillDraft(text)
            chat.send()
            synchronized(pendingResults) { pendingResults[conversationId] = PendingResult(peer, messageId) }
            DiagLog.record(
                if (guest) "channel_guest_task_started" else "channel_task_started",
                "${peer.channelId} msg=$messageId",
            )
        }
    }

    override suspend fun answer(threadId: String, askId: String, text: String): Boolean {
        return withContext(Dispatchers.Main) {
            openThreadId(threadId)
            chat.channelAnswer(text, askId)
        }
    }

    override suspend fun confirm(threadId: String, askId: String, choice: ConfirmChoice): Boolean {
        return withContext(Dispatchers.Main) {
            openThreadId(threadId)
            chat.channelConfirm(choice, askId)
        }
    }

    override suspend fun stop(runId: RunId) {
        withContext(Dispatchers.Main) { chat.channelStop(runId.value) }
    }

    override suspend fun stopThread(peer: ChannelPeer, messageId: String, text: String): Boolean {
        val wasRunning = withContext(Dispatchers.Main) {
            openThread(peer)
            val running = chat.channelHasRunningTask()
            if (running) chat.stop()
            running
        }
        if (wasRunning) {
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
        withContext(Dispatchers.Main) {
            openThreadId(threadId)
            chat.channelConfirm(ConfirmChoice.Deny, chat.channelActiveAsk()?.askId.orEmpty())
        }
    }

    /** True while [conversationId] has a channel-originated task awaiting delivery. */
    fun hasPendingResult(conversationId: String?): Boolean =
        conversationId != null && synchronized(pendingResults) { pendingResults.containsKey(conversationId) }

    /**
     * Host observer entry (ShiinaApp): called when the chat goes idle with a
     * terminal task card. [runKey] is the terminal card's id — the dedupe
     * key, so repeated idle emissions never resend. Delivers through
     * [deliverResult] to the peer recorded in [newTask] and clears the
     * pending entry. Returns true only when a delivery was made.
     * Screenshots: only real files already in the thread inbox are sent
     * (see [deliverResult]); live screen-media ids have no inbox file
     * path yet, so task screenshots are not claimed here.
     */
    suspend fun deliverIfPending(
        conversationId: String,
        runKey: String,
        answerText: String,
        screenshotPaths: List<String> = emptyList(),
    ): Boolean {
        val pending = synchronized(pendingResults) { pendingResults[conversationId] } ?: return false
        if (!synchronized(deliveredRunKeys) { deliveredRunKeys.add(runKey) }) {
            synchronized(pendingResults) {
                if (pendingResults[conversationId] == pending) pendingResults.remove(conversationId)
            }
            return false
        }
        deliverResult(pending.peer, runKey, answerText, screenshotPaths)
        synchronized(pendingResults) {
            if (pendingResults[conversationId] == pending) pendingResults.remove(conversationId)
        }
        DiagLog.record("channel_result_delivered", "${pending.peer.channelId} run=$runKey")
        return true
    }

    /**
     * Host seam (ShiinaApp task-completion observer): deliver a finished
     * channel task's result (+ screenshots) back to its originating
     * thread through the durable outbox. Screenshots are the task's
     * exported image files (inbox paths), delivered as [Delivery.Image]
     * only when the channel supports images.
     */
    suspend fun deliverResult(peer: ChannelPeer, runKey: String, text: String, screenshotPaths: List<String> = emptyList()) {
        val runtime = ShiinaChannels.runtimeFor(app, peer.channelId) ?: return
        val outbox = runtime.outbox()
        outbox.deliver(
            runtime.channel, peer,
            Delivery.Result(com.example.shiina.core.run.RunDeliveryIds.result(runKey), peer.threadId, text),
        )
        if (runtime.channel.supportsImages) {
            val dir = ChannelImages(app.filesDir)
            for (path in screenshotPaths) {
                val f = java.io.File(app.filesDir, "workspace/${peer.threadId}/inbox/${path.substringAfterLast('/')}")
                if (!f.isFile) continue
                outbox.deliver(
                    runtime.channel, peer,
                    Delivery.Image(
                        id = "result-image:$runKey:${f.name}",
                        threadId = peer.threadId,
                        uri = path,
                        name = f.name,
                        size = f.length(),
                        sha256 = null,
                    ),
                )
            }
            @Suppress("UNUSED_EXPRESSION") dir
        }
    }

    /** Opens (or assigns) the thread's conversation and returns its id. */
    private fun openThread(peer: ChannelPeer): String {
        val existing = threads.conversationOf(peer.threadId)
        val conversationId = existing ?: threads.assign(peer.threadId, newConversationTitle(peer))
        if (chat.conversationId != conversationId) chat.openConversation(conversationId)
        return conversationId
    }

    private fun openThreadId(threadId: String) {
        val conversationId = threads.conversationOf(threadId) ?: return
        if (chat.conversationId != conversationId) chat.openConversation(conversationId)
    }

    private fun newConversationTitle(peer: ChannelPeer): String =
        "Channel · ${peer.channelId}"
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
