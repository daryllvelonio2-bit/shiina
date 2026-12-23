package com.example.shiina.companion

import android.content.Context
import com.example.shiina.channels.ThreadConversationMap
import com.example.shiina.chat.ChatItem
import com.example.shiina.chat.ChatState
import com.example.shiina.chat.Role
import com.example.shiina.chat.TaskCard
import com.example.shiina.chat.TaskPhase
import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.remote.PendingUploads
import com.example.shiina.core.remote.RemoteHost
import com.example.shiina.core.remote.RemoteSteer
import com.example.shiina.core.remote.RemoteTask
import com.example.shiina.core.remote.RemoteTaskError
import com.example.shiina.core.remote.RemoteTaskFiles
import com.example.shiina.core.remote.RemoteTaskPage
import com.example.shiina.core.remote.RemoteTaskService
import com.example.shiina.core.remote.RemoteTasks
import com.example.shiina.core.remote.StartOutcome
import android.os.Looper
import com.example.shiina.core.agent.GateReason
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.files.SandboxWorkspaceDirs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * P203 — app-side [RemoteTasks] over the live [ChatState] (core
 * `RemoteHost`/`RemoteTaskService` are constructible app-side through
 * this bridge; server start/stop lives in `remoteapp.RemoteHostHolder`,
 * host-mounted from ShiinaApp where the [ChatState] exists).
 *
 * How a remote goal runs: the remote thread (`mcp-<uuid>`, minted by
 * [RemoteTaskService.newConversation] when the caller sends none) maps to
 * its own conversation via the persisted [ThreadConversationMap]; the
 * goal is sent through the real chat path (`fillDraft` + `send`), exactly
 * like a channel-originated task, so cards/approvals behave identically.
 *
 * Named limitations (honest, not hidden):
 * - One conversation is live at a time in Shiina: opening a remote thread
 *   stops the previously active conversation's work ([ChatState] seam).
 *   The P24 task-service stack (`task/TaskService` over core TaskCenter)
 *   exists and runs scheduled/channel work, but service-created runners
 *   carry no ChatState reducer/metering/media seams (see TaskService and
 *   ShiinaApplication's host-port limits), so this bridge still rides the
 *   chat send path until the ChatModels owner routes sends — remote ones
 *   included — through `TaskService.start*` with those seams attached.
 * - State is derived from the live task card while its conversation is
 *   active and from the last-known card state afterwards; the in-memory
 *   registry does not survive process death (thread->conversation does).
 * - `TaskPhase` carries no core `FailKind`/`Succeeded.answer`, so a failed
 *   card maps to `FailKind.Model` with the card's own text, and a done
 *   card's answer is the next assistant bubble after it (empty if none).
 * - Attachments/uploads ride core `PendingUploads` through
 *   [ChatRemoteTaskFiles]: each upload is copied into the conversation
 *   workspace inbox and its `Attachment:` line is appended to the goal text
 *   before dispatch, exactly like a picked chat attachment. Downloads
 *   list only this task's generated media (audio/video paths recorded
 *   on its card/result bubble) and only while its conversation is the
 *   active one — after a conversation switch the files list reads empty
 *   again (same active-only limit as the live card state above).
 * - Records are process-local; owner scoping ([scope]) filters by the
 *   token slot stamped at start, per core `RemoteOwnership`.
 * - `send()` rides the front desk exactly like a channel message: if the
 *   desk answers conversationally instead of dispatching a task, no task
 *   card appears and this remote task stays `starting` (state null) — it
 *   does not invent a run. Card binding on first poll is heuristic (last
 *   live card in the thread's conversation) until a card id is pinned.
 * - NeedsYou honesty: a live Input ask maps to `WaitingInput` with the
 *   runner's real prompt; Confirm/Takeover asks (and NeedsYou cards with
 *   no live ask) map to `Held(needsYou)` i.e. waiting-on-phone with
 *   `answerable=false` — [answer] only serves Input asks. Queued maps to
 *   `Held(queued)`, not a faked running state.
 * - All [ChatState] reads/writes are marshalled to Main via [onMain]
 *   (socket threads block in `runBlocking(Main)`); reads for a
 *   non-active conversation return the last-known state, which may be
 *   stale `starting` if the task died with a conversation switch.
 * - `steer` "joined" means queued into the active conversation's steer
 *   intake; the loop receipt is asynchronous (on rejection the text
 *   falls back to a desk turn in the same conversation), so acceptance
 *   by the running loop itself is not claimed atomically.
 */
class ChatRemoteTasks private constructor(
    private val shared: Shared,
    private val chat: ChatState,
    private val scopedOwner: String?,
) : RemoteTasks {

    constructor(context: Context, chat: ChatState) : this(
        Shared(ThreadConversationMap(context.applicationContext), context.applicationContext),
        chat,
        scopedOwner = null,
    )

    private class Shared(
        val threads: ThreadConversationMap,
        val appContext: Context,
    ) {
        val records = ConcurrentHashMap<String, Record>()
        /** Serializes start's check-then-send so a retried request_id cannot dispatch twice. */
        val startLock = Any()

        /** One upload store per bridge registry; owner scoping wraps it per token slot. */
        val uploads: PendingUploads = PendingUploads(File(appContext.cacheDir, "remote-uploads"))
    }

    /**
     * Uploads/downloads for this bridge (owner-scoped by construction:
     * each scoped instance builds its own files bridge over the shared
     * upload store, and the exported-files provider re-checks visibility
     * against this instance's owner slot).
     */
    override val fileAccess: RemoteTaskFiles by lazy {
        ChatRemoteTaskFiles(shared.appContext, shared.threads, shared.uploads, scopedOwner) { taskId ->
            exportedFiles(taskId)
        }
    }

    private class Record(
        val id: String,
        val thread: String,
        val conversationId: String,
        val goal: String,
        val createdAtMs: Long,
        val owner: String?,
    ) {
        @Volatile var cardId: String? = null
        @Volatile var lastState: TaskState? = null
        val steers = mutableListOf<RemoteSteer>()
    }

    override fun scope(owner: String): RemoteTasks =
        if (owner == scopedOwner) this else ChatRemoteTasks(shared, chat, owner)

    /**
     * Runs [block] on the Main thread (where [ChatState]'s Compose state
     * lives) and returns its result. Socket threads block in
     * `runBlocking(Main)`; a Main-thread caller runs inline via
     * `runBlocking` on its own thread instead of deadlocking against
     * its own looper.
     */
    private fun <T> onMain(block: suspend () -> T): T =
        if (Looper.myLooper() == Looper.getMainLooper()) runBlocking { block() }
        else runBlocking(Dispatchers.Main) { block() }

    override fun start(
        goal: String,
        conversation: String?,
        requestId: String?,
        attachments: List<String>,
    ): StartOutcome {
        val id = requestId?.trim()?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        // Serialized so a retried request_id cannot dispatch the goal twice,
        // cannot consume its uploads twice, and a caller from another owner
        // slot cannot clobber its record.
        synchronized(shared.startLock) {
            shared.records[id]?.let { existing ->
                return if (visible(existing)) {
                    StartOutcome.Started(onMain { toRemoteTask(existing) })
                } else {
                    StartOutcome.Refused("request_id is already in use")
                }
            }
            val thread = conversation?.trim()?.takeIf { it.isNotEmpty() }
                ?: RemoteTaskService.newConversation()
            if (attachments.isEmpty()) {
                val clean = goal.trim()
                if (clean.isEmpty()) return StartOutcome.Refused("goal is required")
                val record = dispatch(thread, id, clean, clean)
                shared.records[id] = record
                return StartOutcome.Started(onMain { toRemoteTask(record) })
            }
            // Attachments: consume is single-use and runs the copy into the
            // workspace inbox synchronously before its cleanup deletes the
            // upload temp files. A retry after success returns the record
            // above without touching the (already consumed) uploads.
            val access = fileAccess
            return try {
                access.uploads.consume(attachments) { uploads ->
                    val task = access.start(thread, goal, uploads) { withLines ->
                        val record = dispatch(thread, id, withLines, goal.trim())
                        shared.records[id] = record
                        onMain { toRemoteTask(record) }
                    }
                    StartOutcome.Started(task)
                }
            } catch (e: RemoteTaskError) {
                StartOutcome.Refused(e.message ?: "attachments are invalid, incomplete or expired")
            }
        }
    }

    /** Opens the thread's conversation and sends [sendText] through the real chat path. */
    private fun dispatch(thread: String, id: String, sendText: String, recordGoal: String): Record = onMain {
        val conversationId = shared.threads.conversationOf(thread)
            ?: shared.threads.assign(thread, "Remote task")
        if (chat.conversationId != conversationId) chat.openConversation(conversationId)
        chat.fillDraft(sendText)
        chat.send()
        Record(
            id = id,
            thread = thread,
            conversationId = chat.conversationId ?: conversationId,
            goal = recordGoal,
            createdAtMs = System.currentTimeMillis(),
            owner = scopedOwner,
        )
    }

    override fun get(id: String): RemoteTask? =
        shared.records[id]?.takeIf(::visible)?.let { record -> onMain { toRemoteTask(record) } }

    override fun list(limit: Int): List<RemoteTask> {
        val selected = visibleRecords().take(limit.coerceAtLeast(0))
        return onMain { selected.map(::toRemoteTask) }
    }

    override fun page(limit: Int, before: String?): RemoteTaskPage {
        val all = visibleRecords()
        val from = if (before.isNullOrBlank()) all else {
            val idx = all.indexOfFirst { cursorOf(it) == before }
            if (idx >= 0) all.drop(idx + 1) else all
        }
        val selected = from.take(limit.coerceAtLeast(0))
        return RemoteTaskPage(
            tasks = onMain { selected.map(::toRemoteTask) },
            nextBefore = if (from.size > selected.size) selected.lastOrNull()?.let(::cursorOf) else null,
        )
    }

    override fun answer(id: String, text: String): Boolean {
        val record = shared.records[id]?.takeIf(::visible) ?: return false
        return onMain {
            openRecord(record)
            val ask = chat.channelActiveAsk() ?: return@onMain false
            // Core answer() serves question asks only; Confirm/Takeover
            // asks are phone-only (waiting_on_phone) and stay unanswered here.
            if (ask.kind != Delivery.Ask.Kind.Input) return@onMain false
            chat.channelAnswer(text, ask.askId)
        }
    }

    override fun steer(id: String, text: String): String? {
        val record = shared.records[id]?.takeIf(::visible) ?: return null
        val clean = text.trim()
        if (clean.isEmpty()) return null
        return onMain {
            openRecord(record)
            if (chat.runningTaskCard() == null) return@onMain null
            chat.queueSteer(clean)
            val messageId = UUID.randomUUID().toString()
            synchronized(record.steers) { record.steers += RemoteSteer(messageId, "joined") }
            messageId
        }
    }

    override fun cancel(id: String): Boolean {
        val record = shared.records[id]?.takeIf(::visible) ?: return false
        return onMain {
            openRecord(record)
            val card = cardOf(record)
            val running = card != null && card.phase in
                setOf(TaskPhase.Running, TaskPhase.Queued, TaskPhase.NeedsYou)
            if (running) {
                chat.stop()
                record.lastState = TaskState.Cancelled
            }
            running
        }
    }

    private fun visible(record: Record): Boolean =
        scopedOwner == null || record.owner == scopedOwner

    private fun visibleRecords(): List<Record> =
        shared.records.values.filter(::visible)
            .sortedWith(compareByDescending<Record> { it.createdAtMs }.thenByDescending { it.id })

    private fun cursorOf(record: Record): String = "${record.createdAtMs}:${record.id}"

    private fun openRecord(record: Record) {
        if (chat.conversationId != record.conversationId) {
            chat.openConversation(record.conversationId)
        }
    }

    /** The live card for [record] while its conversation is the active one. */
    private fun cardOf(record: Record): TaskCard? {
        if (chat.conversationId != record.conversationId) return null
        val cards = chat.tasksInChat()
        // Once pinned, never fall through to another task's card: a missing
        // pinned card means this record's card is gone, so the caller
        // falls back to the record's last-known state instead.
        record.cardId?.let { id -> return cards.firstOrNull { it.id == id } }
        val card = cards.lastOrNull { it.liveRun }
            ?: cards.lastOrNull()
            ?: return null
        record.cardId = card.id
        return card
    }

    private fun stateOf(record: Record): TaskState? {
        val card = cardOf(record) ?: return record.lastState
        val state = when (card.phase) {
            TaskPhase.Running -> TaskState.Running(
                step = card.steps.count { it.state == com.example.shiina.chat.StepState.Done } + 1,
                note = card.steps.lastOrNull()?.label ?: card.title,
            )
            TaskPhase.Queued -> TaskState.Held(
                GateReason.queued(
                    card.needBody?.takeIf { it.isNotBlank() }
                        ?: card.needTitle?.takeIf { it.isNotBlank() }
                        ?: "Queued"
                ),
            )
            TaskPhase.NeedsYou -> {
                // Only a live Input ask is a remotely answerable question.
                // Confirm/Takeover asks have no RemoteTasks answer path, so
                // they stay honestly waiting-on-phone rather than being
                // dressed up as a question the computer could answer.
                val ask = chat.channelActiveAsk()
                if (ask != null && ask.kind == Delivery.Ask.Kind.Input) {
                    TaskState.WaitingInput(
                        prompt = ask.text,
                        options = card.needOptions.ifEmpty { null },
                    )
                } else {
                    TaskState.Held(
                        GateReason(
                            code = "needs_you",
                            why = ask?.text?.takeIf { it.isNotBlank() }
                                ?: card.needBody?.takeIf { it.isNotBlank() }
                                ?: card.needTitle?.takeIf { it.isNotBlank() }
                                ?: "Shiina needs you on the phone.",
                            needsYou = true,
                        ),
                    )
                }
            }
            TaskPhase.Done -> TaskState.Succeeded(answer = answerOf(card))
            TaskPhase.Failed -> TaskState.Failed(
                reason = card.needBody?.takeIf { it.isNotBlank() }
                    ?: card.needTitle?.takeIf { it.isNotBlank() }
                    ?: "Task failed",
                kind = FailKind.Model,
            )
            TaskPhase.Cancelled -> TaskState.Cancelled
        }
        record.lastState = state
        return state
    }

    /** The assistant bubble right after [card] in the active conversation. */
    private fun answerOf(card: TaskCard): String {
        val items = chat.items
        val idx = items.indexOfFirst { it is ChatItem.Task && it.card.id == card.id }
        if (idx < 0) return ""
        return items.drop(idx + 1)
            .filterIsInstance<ChatItem.Msg>()
            .firstOrNull { it.msg.role == Role.Assistant }
            ?.msg?.text.orEmpty()
    }

    private fun toRemoteTask(record: Record): RemoteTask = RemoteTask(
        id = record.id,
        conversation = record.thread,
        goal = record.goal,
        createdAtMs = record.createdAtMs,
        state = stateOf(record),
        steers = synchronized(record.steers) { record.steers.toList() },
        runId = record.cardId,
        files = filesOf(record).map { it.taskFile() },
        owner = record.owner,
    )

    // --- P203 files + export seams (owner-visible records only, see ChatRunExportSource) ---

    /** Same-class scoped view (the [scope] override returns the [RemoteTasks] interface). */
    internal fun scoped(owner: String): ChatRemoteTasks =
        if (owner == scopedOwner) this else ChatRemoteTasks(shared, chat, owner)

    internal fun exportRef(taskId: String): RemoteExportRef? =
        shared.records[taskId]?.takeIf(::visible)?.let { record ->
            RemoteExportRef(
                taskId = record.id,
                thread = record.thread,
                conversationId = record.conversationId,
                goal = record.goal,
                createdAtMs = record.createdAtMs,
                cardId = record.cardId,
            )
        }

    internal fun exportRefs(): List<RemoteExportRef> = visibleRecords().map { record ->
        RemoteExportRef(
            taskId = record.id,
            thread = record.thread,
            conversationId = record.conversationId,
            goal = record.goal,
            createdAtMs = record.createdAtMs,
            cardId = record.cardId,
        )
    }

    /** Live in-memory run events for a card, when its session is still in this process. */
    internal fun liveEvents(cardId: String?): List<RunEvent> =
        if (cardId == null) emptyList() else onMain { chat.runEvents(cardId) }

    /** Downloadable files of one visible task, resolved on Main (active conversation only). */
    private fun exportedFiles(taskId: String): List<ExportedRemoteFile> {
        val record = shared.records[taskId]?.takeIf(::visible) ?: return emptyList()
        return onMain { filesOf(record) }
    }

    /**
     * Generated-media files recorded for this task: audio/video paths on its
     * card plus on every assistant bubble that followed it, and generated
     * photos from the chat session recorded after this card (IMP-153:
     * photos were excluded entirely). Must run on Main (reads live chat
     * state), like [stateOf].
     */
    private fun filesOf(record: Record): List<ExportedRemoteFile> {
        val card = cardOf(record) ?: return emptyList()
        val paths = mutableListOf<String>()
        card.audios.forEach { paths += it.path }
        card.videos.forEach { paths += it.path }
        val idx = chat.items.indexOfFirst { it is ChatItem.Task && it.card.id == card.id }
        if (idx >= 0) {
            // Every following assistant bubble until the next task card
            // (was: first bubble only — multi-bubble reports lost media).
            for (item in chat.items.drop(idx + 1)) {
                if (item is ChatItem.Task) break
                if (item is ChatItem.Msg && item.msg.role == Role.Assistant) {
                    item.msg.audios.forEach { paths += it.path }
                    item.msg.videos.forEach { paths += it.path }
                }
            }
            // IMP-153: restored photos for this run's turn from the
            // conversation store (photos ride the persisted Turn, not the
            // live card). Matched by run id; run-less photo turns in this
            // conversation are included so back-to-back generations stay
            // downloadable.
            runCatching {
                val turns = com.example.shiina.chat.ConversationStore.of(shared.appContext)
                    .turns(record.conversationId)
                turns.filter { it.runId == record.id || (it.runId == null && it.photos.isNotEmpty()) }
                    .forEach { t -> t.photos.forEach { paths += it.path } }
            }
        }
        val root = SandboxWorkspaceDirs.dirFor(shared.appContext, record.conversationId)
        return paths.distinct().mapNotNull { path ->
            workspaceFile(root, path)?.let { ExportedRemoteFile(path, it) }
        }
    }

    /** Resolves a `/workspace/...` path inside [root] only; anything escaping the workspace is refused. */
    private fun workspaceFile(root: File, workspacePath: String): File? {
        val rel = workspacePath.removePrefix("/workspace/")
        if (rel == workspacePath || rel.isBlank()) return null
        if (rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
        val file = File(root, rel)
        if (!file.isFile) return null
        return file.takeIf { it.canonicalPath.startsWith(root.canonicalPath + File.separator) }
    }

    companion object {
        /**
         * Builds a core [RemoteHost] over a fresh bridge (host owns
         * start/stop). `remoteapp.RemoteHostHolder` instead passes its own
         * bridge instance to [RemoteHost] directly so the tasks it exposes
         * and the tasks the socket serves are the same registry.
         */
        fun host(
            context: Context,
            chat: ChatState,
            token: () -> String?,
            port: Int,
            allowAllInterfaces: Boolean,
            serverVersion: String,
            loopbackToken: () -> String? = { null },
        ): RemoteHost = RemoteHost(
            tasks = ChatRemoteTasks(context, chat),
            token = token,
            port = port,
            allowAllInterfaces = allowAllInterfaces,
            serverVersion = serverVersion,
            loopbackToken = loopbackToken,
        )
    }
}
