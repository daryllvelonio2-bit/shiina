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
import com.example.shiina.core.agent.DeskTurn
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.remote.RemoteRunning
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
 * goal is sent into that conversation WITHOUT opening it
 * ([ChatState.sendInBackground] with this task's id stamped on the
 * persisted turns), exactly like a channel-originated task, so
 * cards/approvals behave identically and the user's open conversation,
 * draft and in-flight desk work are never touched (IMP-153).
 *
 * Named limitations (honest, not hidden):
 * - State is derived from the live task session (open or not) while it
 *   runs, from this run's stored turns once settled, and from the
 *   remembered live state between polls; the in-memory registry does
 *   not survive process death (thread->conversation does).
 * - `TaskPhase` carries no core `FailKind`/`Succeeded.answer`, so a failed
 *   card maps to `FailKind.Model` with the card's own text, and a done
 *   card's answer is the next assistant bubble after it or the stored
 *   report outcome (empty if neither settled yet).
 * - Attachments/uploads ride core `PendingUploads` through
 *   [ChatRemoteTaskFiles]: each upload is copied into the conversation
 *   workspace inbox and its `Attachment:` line is appended to the goal text
 *   before dispatch, exactly like a picked chat attachment. Downloads
 *   list this task's generated media from every source — persisted-turn
 *   media (photos included), live session media, painted bubbles, NEW
 *   workspace out/ files vs the dispatch snapshot on the Record, and
 *   saved screenshot frames — and keep working after a chat switch.
 * - Records are process-local; owner scoping ([scope]) filters by the
 *   token slot stamped at start, per core `RemoteOwnership`.
 * - The send rides the front desk exactly like a channel message: if the
 *   desk answers conversationally instead of dispatching a task, the
 *   remote task settles from that desk turn's stored outcome (IMP-153) —
 *   it does not invent a run. Card binding on first poll is heuristic
 *   (latest live task in the thread's conversation) until a card id is
 *   pinned.
 * - NeedsYou honesty: a live Input ask maps to `WaitingInput` with the
 *   runner's real prompt; Confirm/Takeover asks (and NeedsYou cards with
 *   no live ask) map to `Held(needsYou)` i.e. waiting-on-phone with
 *   `answerable=false` — [answer] only serves Input asks. Queued maps to
 *   `Held(queued)`, not a faked running state. [answer], [steer] and
 *   [cancel] address the record's own conversation/task in the background
 *   and never open a conversation (IMP-153).
 * - All [ChatState] reads/writes are marshalled to Main via [onMain]
 *   (socket threads block in `runBlocking(Main)`).
 * - `steer` "joined" means handed to the record's conversation task;
 *   the loop receipt is asynchronous, so acceptance by the running loop
 *   itself is not claimed atomically.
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
        /** IMP-153: snapshot of the conversation workspace out/ tree at dispatch,
         *  so files written during this run can be attributed to it later —
         *  after a chat switch, process restart aside, downloads still work. */
        @Volatile var outSnapshot: Map<String, Long> = emptyMap()
        /** IMP-153: terminal answer remembered off the live card (stored-turn
         *  outcome / live Succeeded answer), so stateOf never reads the open
         *  conversation to answer a background task. */
        @Volatile var answerText: String? = null
        /** IMP-153: live TaskState remembered while this record's task ran in
         *  the background, so polls after a switch don't regress to starting. */
        @Volatile var liveState: TaskState? = null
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

    /**
     * IMP-153: sends [sendText] into the thread's conversation WITHOUT opening
     * it ([ChatState.sendInBackground] with this task's id stamped on the
     * persisted turns). The open conversation, its draft and its in-flight
     * desk work are never touched — a remote task no longer hijacks the
     * active chat. The workspace out/ tree is snapshotted first so files
     * generated by this run can be attributed to the Record afterwards.
     * Main-thread confined, like the chat send path.
     */
    private fun dispatch(thread: String, id: String, sendText: String, recordGoal: String): Record = onMain {
        val conversationId = shared.threads.conversationOf(thread)
            ?: shared.threads.assign(thread, "Remote task")
        val record = Record(
            id = id,
            thread = thread,
            conversationId = conversationId,
            goal = recordGoal,
            createdAtMs = System.currentTimeMillis(),
            owner = scopedOwner,
        )
        record.outSnapshot = snapshotOut(conversationId)
        val sent = chat.sendInBackground(sendText, conversationId, remoteTaskId = id)
        check(sent) { "remote task dispatch was refused (blank goal)" }
        record
    }

    /** Workspace out/ snapshot: workspace-relative path -> size, files only. */
    private fun snapshotOut(conversationId: String): Map<String, Long> {
        val root = SandboxWorkspaceDirs.dirFor(shared.appContext, conversationId)
        val out = File(root, "out")
        if (!out.isDirectory) return emptyMap()
        val base = root.canonicalPath + File.separator
        val result = LinkedHashMap<String, Long>()
        out.walkTopDown().forEach { f ->
            if (!f.isFile) return@forEach
            val canonical = f.canonicalPath
            if (!canonical.startsWith(base)) return@forEach
            result["/workspace/" + relativeWorkspacePath(root, canonical)] = f.length()
        }
        return result
    }

    private fun relativeWorkspacePath(root: File, canonicalPath: String): String =
        canonicalPath.removePrefix(root.canonicalPath + File.separator).replace(File.separatorChar, '/')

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
            // IMP-153: answer the record's own conversation in the background —
            // never open it. The no-conversation ask forms would read the
            // open chat's task instead.
            val ask = chat.channelActiveAsk(record.conversationId) ?: return@onMain false
            // Core answer() serves question asks only; Confirm/Takeover
            // asks are phone-only (waiting_on_phone) and stay unanswered here.
            if (ask.kind != Delivery.Ask.Kind.Input) return@onMain false
            chat.channelAnswer(text, ask.askId, record.conversationId)
        }
    }

    override fun steer(id: String, text: String): String? {
        val record = shared.records[id]?.takeIf(::visible) ?: return null
        val clean = text.trim()
        if (clean.isEmpty()) return null
        return onMain {
            // IMP-153: steer the record's conversation in the background —
            // never open it, never queue into the open chat's task.
            val messageId = UUID.randomUUID().toString()
            val accepted = chat.remoteSteer(record.conversationId, clean, messageId)
            if (!accepted) return@onMain null
            synchronized(record.steers) { record.steers += RemoteSteer(messageId, "joined") }
            messageId
        }
    }

    override fun cancel(id: String): Boolean {
        val record = shared.records[id]?.takeIf(::visible) ?: return false
        return onMain {
            // IMP-153: stop only this record's task, in its own conversation —
            // never open it, never stop the open chat's work (chat.stop()).
            val taskId = record.cardId ?: return@onMain false
            val live = chat.remoteTaskState(taskId) ?: return@onMain false
            if (live is TaskState.Terminal || live == TaskState.Idle) return@onMain false
            chat.stopTask(taskId)
            record.lastState = TaskState.Cancelled
            record.liveState = TaskState.Cancelled
            true
        }
    }

    private fun visible(record: Record): Boolean =
        scopedOwner == null || record.owner == scopedOwner

    private fun visibleRecords(): List<Record> =
        shared.records.values.filter(::visible)
            .sortedWith(compareByDescending<Record> { it.createdAtMs }.thenByDescending { it.id })

    private fun cursorOf(record: Record): String = "${record.createdAtMs}:${record.id}"

    /**
     * IMP-153: the record's live card, open or not. Reads the live session
     * directly ([ChatState.remoteTaskCard]); when the conversation is open
     * the painted card is preferred (it carries the reducer's freshest
     * steps/media), otherwise the session-built card is used so state and
     * files survive a chat switch. Pins [Record.cardId] on first sight.
     */
    private fun cardOf(record: Record): TaskCard? {
        if (chat.conversationId == record.conversationId) {
            val cards = chat.tasksInChat()
            record.cardId?.let { id ->
                cards.firstOrNull { it.id == id }?.let { return it }
                // Pinned card gone from the open page: fall through to the
                // session (its runner may have finished and painted nothing
                // new) instead of borrowing another task's card.
            }
            val live = cards.lastOrNull { it.liveRun }
            if (live != null) {
                record.cardId = live.id
                return live
            }
            // No painted card yet (background dispatch, card not created):
            // the session card below is the honest live view.
        }
        val card = chat.remoteTaskCard(record.conversationId, record.cardId) ?: return null
        record.cardId = card.id
        return card
    }

    private fun stateOf(record: Record): TaskState? {
        // IMP-153: stored-turn terminal state wins once this run settled —
        // it is durable and needs neither the open conversation nor a live
        // session. Live turns of this record only (remoteTaskId), never a
        // neighbour's outcome.
        storedTerminal(record)?.let { return it }
        val card = cardOf(record)
        if (card == null) {
            // No live card: keep the remembered live state (observed while
            // background polls ran) instead of regressing to starting.
            return record.liveState ?: record.lastState
        }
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
                // IMP-153: read THIS record's conversation, not the open one.
                val ask = chat.channelActiveAsk(record.conversationId)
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
            TaskPhase.Done -> TaskState.Succeeded(answer = answerOf(record, card))
            TaskPhase.Failed -> TaskState.Failed(
                reason = card.needBody?.takeIf { it.isNotBlank() }
                    ?: card.needTitle?.takeIf { it.isNotBlank() }
                    ?: "Task failed",
                kind = FailKind.Model,
            )
            TaskPhase.Cancelled -> TaskState.Cancelled
        }
        record.lastState = state
        if (state !is TaskState.Terminal) record.liveState = state
        else record.answerText = (state as? TaskState.Succeeded)?.answer ?: record.answerText
        return state
    }

    /**
     * IMP-153: terminal state derived from this record's stored turns, or
     * null while the run is still unsettled (desk turn pending, task
     * running, or nothing persisted yet). Pure over the turn list.
     */
    private fun storedTerminal(record: Record): TaskState? {
        val turns = runCatching { store().turns(record.conversationId) }.getOrNull() ?: return null
        return Pure.terminalOfRecord(record.id, record.cardId, turns)?.also { state ->
            record.lastState = state
            if (state is TaskState.Succeeded) record.answerText = state.answer
        }
    }

    /** Conversation store (memory-cached after first load; safe on Main). */
    private fun store(): com.example.shiina.chat.ConversationStore =
        com.example.shiina.chat.ConversationStore.of(shared.appContext)

    /** The assistant bubble right after [card] in the active conversation (open-page fast path). */
    private fun answerOf(record: Record, card: TaskCard): String {
        record.answerText?.takeIf { it.isNotBlank() }?.let { return it }
        if (chat.conversationId == record.conversationId) {
            val items = chat.items
            val idx = items.indexOfFirst { it is ChatItem.Task && it.card.id == card.id }
            if (idx >= 0) {
                val text = items.drop(idx + 1)
                    .filterIsInstance<ChatItem.Msg>()
                    .firstOrNull { it.msg.role == Role.Assistant }
                    ?.msg?.text.orEmpty()
                if (text.isNotBlank()) {
                    record.answerText = text
                    return text
                }
            }
        }
        // Background / restored: the stored report outcome for this task.
        val turns = runCatching { store().turns(record.conversationId) }.getOrNull().orEmpty()
        val outcome = Pure.outcomeOfRecord(record.id, record.cardId, turns).orEmpty()
        if (outcome.isNotBlank()) record.answerText = outcome
        return outcome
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

    /** Downloadable files of one visible task, resolved on Main (any conversation state). */
    private fun exportedFiles(taskId: String): List<ExportedRemoteFile> {
        val record = shared.records[taskId]?.takeIf(::visible) ?: return emptyList()
        return onMain { filesOf(record) }
    }

    /**
     * IMP-153: downloadable files of one visible task, resolved on Main.
     * Works after a chat switch and with no live card: (a) this run's
     * persisted-turn media (photos/audios/videos + report turns naming the
     * pinned task), (b) the live session's accumulated media, (c) painted
     * bubbles after the pinned card when its conversation is open, and
     * (d) NEW workspace out/ files vs the Record's dispatch snapshot.
     * Must run on Main (reads live chat state), like [stateOf].
     */
    private fun filesOf(record: Record): List<ExportedRemoteFile> {
        val paths = LinkedHashSet<String>()
        // (a) Persisted turns — the durable, switch-proof source. Photos
        // ride the report Turn (matched by remoteTaskId / pinned task id),
        // never a neighbour's turn.
        runCatching { store().turns(record.conversationId) }.getOrNull().orEmpty().let { turns ->
            Pure.recordTurnPaths(record.id, record.cardId, turns).forEach { paths += it }
        }
        // (b) Live session media (this process, still running or just done).
        record.cardId?.let { taskId ->
            val (audios, photos, videos) = chat.remoteSessionMedia(taskId)
            audios.forEach { paths += it.path }
            photos.forEach { paths += it.path }
            videos.forEach { paths += it.path }
        }
        // (c) Painted bubbles after the pinned card (open conversation only).
        val card = cardOf(record)
        if (card != null && chat.conversationId == record.conversationId) {
            card.audios.forEach { paths += it.path }
            card.videos.forEach { paths += it.path }
            val idx = chat.items.indexOfFirst { it is ChatItem.Task && it.card.id == card.id }
            if (idx >= 0) {
                // Every following assistant bubble until the next task card.
                for (item in chat.items.drop(idx + 1)) {
                    if (item is ChatItem.Task) break
                    if (item is ChatItem.Msg && item.msg.role == Role.Assistant) {
                        item.msg.audios.forEach { paths += it.path }
                        item.msg.videos.forEach { paths += it.path }
                    }
                }
            }
        }
        // (d) New workspace out/ files vs the dispatch snapshot (IMP-153:
        // "track all generated output files on Record"). New = absent at
        // dispatch or size-changed since; deleted files simply don't resolve.
        val root = SandboxWorkspaceDirs.dirFor(shared.appContext, record.conversationId)
        val current = snapshotOut(record.conversationId)
        Pure.newOutPaths(record.outSnapshot, current).forEach { paths += it }
        return paths.distinct()
            .mapNotNull { path -> workspaceFile(root, path)?.let { ExportedRemoteFile(path, it) } }
            .plus(screenExports(record))
            .distinctBy { it.workspacePath }
    }

    /**
     * IMP-153: saved screenshot frames of this run (runs/<runId>/screens/)
     * exported under the synthetic workspace path screens/<mediaId>.jpg —
     * the ChatRemoteTaskFiles id is name-stable over the workspace path, so
     * a poll before/after a switch resolves the same id. Frames with no
     * saved file are never invented.
     */
    private fun screenExports(record: Record): List<ExportedRemoteFile> {
        val runId = record.cardId?.let { chat.remoteRunId(it) } ?: return emptyList()
        val mediaIds = record.cardId?.let { chat.remoteScreenshotIds(it) }.orEmpty()
        return mediaIds.distinct().mapNotNull { mediaId ->
            val file = com.example.shiina.runrecords.RunEventsStore.screenFile(shared.appContext, runId, mediaId)
                ?: return@mapNotNull null
            ExportedRemoteFile("screens/$mediaId.jpg", file)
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
         *
         * IMP-153: history + companion are wired here too — this factory
         * previously built a bare host whose /history/… answered 404
         * ("History is not supported by this phone") and whose console
         * conversation paths were absent. The holder path passes its own
         * endpoints with the same two seams (see RemoteHostHolder.start).
         */
        fun host(
            context: Context,
            chat: ChatState,
            token: () -> String?,
            port: Int,
            allowAllInterfaces: Boolean,
            serverVersion: String,
            loopbackToken: () -> String? = { null },
            // IMP-154: explicit Tailscale opt-in for CGNAT peers on the cleartext
            // listener. Off by default (CGNAT blocked) — this factory is a second
            // RemoteHost construction site, so it must accept the pref too, or the
            // opt-in silently does nothing here. The holder path reads it directly.
            allowCgnat: Boolean = false,
        ): RemoteHost {
            val app = context.applicationContext
            val bridge = ChatRemoteTasks(context, chat)
            val endpoints = com.example.shiina.core.remote.RemoteEndpoints(
                tasks = bridge,
                serverVersion = serverVersion,
                history = PhoneHistory(
                    app,
                    com.example.shiina.chat.ConversationStore.of(app),
                    traces = com.example.shiina.core.run.trace.TraceStore(
                        com.example.shiina.runrecords.OtlpExport.traceDirectory(app)
                    ),
                    enabledPref = { CompanionPrefs.load(app).historyEnabled },
                ),
                companion = RemoteConversationReader(
                    com.example.shiina.chat.ConversationStore.of(app),
                    runningNow = { bridge.remoteRunning() },
                ),
            )
            return RemoteHost(
                tasks = bridge,
                token = token,
                port = port,
                allowAllInterfaces = allowAllInterfaces,
                // IMP-154: CGNAT peers reach this cleartext listener only under the
                // explicit Tailscale opt-in (default false = carrier CGNAT blocked).
                allowCgnat = allowCgnat,
                serverVersion = serverVersion,
                loopbackToken = loopbackToken,
                endpoints = endpoints,
                // IMP-149: second RemoteHost construction site; without an oauth
                // door its RemoteAccess would still 401 an already-verified OAuth
                // token (double-auth). Null keeps the old token-only behavior.
                oauth = null,
            )
        }
    }

    /**
     * IMP-153: live tasks of THIS bridge's records for the console's
     * running list — per conversation, open or not, without opening
     * anything. Terminal tasks are excluded; goals are the records' own.
     * Must run on Main (reads live chat state), like [stateOf].
     */
    internal fun remoteRunning(): List<RemoteRunning> = onMain {
        val result = mutableListOf<RemoteRunning>()
        for (record in visibleRecords()) {
            if (result.size >= com.example.shiina.core.remote.RemoteCompanion.MAX_RUNNING) break
            // Pin lazily so a background task names its session too.
            if (record.cardId == null) cardOf(record)
            val taskId = record.cardId ?: continue
            val live = chat.remoteTaskState(taskId) ?: continue
            if (live is TaskState.Terminal || live == TaskState.Idle) continue
            val state = stateOf(record) ?: live
            if (state is TaskState.Terminal) continue
            result += com.example.shiina.core.remote.RemoteRunningView.of(
                conversationId = record.conversationId,
                goal = record.goal,
                state = state,
                runId = chat.remoteRunId(taskId),
            )
        }
        result
    }

    /**
     * IMP-153 pure seams (unit-tested): which workspace paths belong to a
     * record, and its terminal state, derived from stored turns alone.
     */
    internal object Pure {
        /** Terminal state for [recordId] from [turns], or null while unsettled. */
        fun terminalOfRecord(recordId: String, taskId: String?, turns: List<Turn>): TaskState? {
            // Desk turn settled without dispatching (plain talk / failure):
            // the completion turn carries the outcome the caller waits on.
            val desk = turns.lastOrNull { it.remoteTaskId == recordId && it.status == DeskTurn.STATUS }
            val dispatched = desk?.deskTasks.orEmpty()
            if (dispatched.isEmpty()) {
                if (desk == null) return null
                val text = desk.outcome.trim()
                return if (desk.note != null || text.startsWith("Not finished")) {
                    TaskState.Failed(
                        reason = text.ifBlank { desk.note ?: "Task failed" },
                        kind = FailKind.Model,
                    )
                } else {
                    TaskState.Succeeded(answer = text)
                }
            }
            // A task was dispatched: its terminal state rides the report
            // turn naming it (or the task turn itself for worker jobs).
            val reports = turns.filter {
                it.status == DeskTurn.REPORT_STATUS &&
                    it.deskTasks.any { id -> id == taskId || id in dispatched }
            }
            val report = reports.lastOrNull()
            if (report != null) {
                return when {
                    report.outcomeSystemType == "failed" ->
                        TaskState.Failed(
                            reason = report.outcome.ifBlank { "Task failed" },
                            kind = FailKind.Model,
                        )
                    report.outcomeSystemType == "cancelled" -> TaskState.Cancelled
                    report.outcome.isNotBlank() -> TaskState.Succeeded(answer = report.outcome)
                    else -> null
                }
            }
            val taskTurn = turns.lastOrNull {
                it.status in setOf("succeeded", "failed", "cancelled", "unverified") &&
                    it.deskTasks.any { id -> id == taskId || id in dispatched }
            } ?: return null
            return when (taskTurn.status) {
                "failed" -> TaskState.Failed(
                    reason = taskTurn.outcome.ifBlank { "Task failed" },
                    kind = FailKind.Model,
                )
                "cancelled" -> TaskState.Cancelled
                else -> if (taskTurn.outcome.isNotBlank()) {
                    TaskState.Succeeded(answer = taskTurn.outcome)
                } else null
            }
        }

        /** Stored outcome text for [recordId]'s run, or null when none settled. */
        fun outcomeOfRecord(recordId: String, taskId: String?, turns: List<Turn>): String? =
            when (val s = terminalOfRecord(recordId, taskId, turns)) {
                is TaskState.Succeeded -> s.answer
                is TaskState.Failed -> null
                else -> null
            }

        /** Media paths belonging to [recordId]'s run in [turns] (deduped, stored order). */
        fun recordTurnPaths(recordId: String, taskId: String?, turns: List<Turn>): List<String> {
            val paths = LinkedHashSet<String>()
            // The desk turn names the dispatched tasks; collect its media
            // (a desk-generated photo today) plus every later report/task
            // turn naming one of those tasks — and nothing else.
            val deskTasks = turns.filter { it.remoteTaskId == recordId }
                .flatMap { it.deskTasks }.toSet()
            val mine = recordId to taskId
            for (t in turns) {
                val isMine = t.remoteTaskId == mine.first ||
                    (mine.second != null && t.deskTasks.contains(mine.second)) ||
                    (deskTasks.isNotEmpty() && t.deskTasks.any { it in deskTasks })
                if (!isMine) continue
                t.photos.forEach { paths += it.path }
                t.audios.forEach { paths += it.path }
                t.videos.forEach { paths += it.path }
            }
            return paths.toList()
        }

        /** Paths new/changed in [current] vs the [before] dispatch snapshot. Pure. */
        fun newOutPaths(before: Map<String, Long>, current: Map<String, Long>): List<String> =
            current.entries.filter { (path, size) -> before[path] != size }
                .map { it.key }.sorted()
    }
}
