package com.example.shiina.task

import android.content.Context
import com.example.shiina.chat.ChatLoopRunner
import com.example.shiina.core.agent.GeneratedAudio
import com.example.shiina.core.agent.GeneratedPhoto
import com.example.shiina.core.agent.GeneratedVideo
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.usage.ConversationMeter
import com.example.shiina.core.run.Channel
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.Outbox
import com.example.shiina.files.SandboxPortImpl
import kotlinx.coroutines.CompletableDeferred

/**
 * P24/P31 host seam: the one place [TaskService] gets everything it cannot
 * build itself (the system instantiates a Service with no constructor).
 *
 * The host (ChatModels/ShiinaApp — see the adoption lines in TaskService's
 * KDoc) registers one implementation in [TaskService.hostPort] before it
 * calls [TaskService.start]. Every method returns null/empty honestly when
 * the host has no real thing to give — the service then refuses to start
 * the run instead of faking one. No implementation ships in this package.
 */
interface TaskHostPort {
    /** A fresh [ChatLoopRunner] for [conversationId], or null if the host cannot build one now. */
    fun createRunner(context: Context, conversationId: String): ChatLoopRunner?

    /** The configured chat model for a new run, or null when no provider/model is configured. */
    fun modelFor(context: Context): ChatModel?

    /** Prior turns of [conversationId] for the run's context; empty when the host has none. */
    fun priorTurnsFor(conversationId: String): List<Turn>

    /** The real core [Channel] for [peer], or null when no such channel is installed/alive. */
    fun channelFor(peer: ChannelPeer): Channel?

    /** The host's one durable outbox (ResultDelivery's ledger). */
    val outbox: Outbox

    /**
     * P24 chat-send seam: hand the host a chat-originated run's full spec
     * (metered model, exact prior turns, media callbacks, guest flag,
     * ChatState sandbox, runner-created bridge) BEFORE calling
     * [TaskService.start]. The default stores it in [PendingChatRuns];
     * the registered implementation claims it inside [createRunner] (see
     * [claimChatRun]). An implementation that never claims simply declines
     * chat routing — ChatState's watchdog then falls back to its direct
     * runner, exactly as a refused [TaskService.start] does.
     */
    fun registerChatRun(spec: ChatRunSpec) {
        PendingChatRuns.register(spec)
    }

    /** Withdraw a spec that will not be claimed (service start refused/dropped). No-op once claimed. */
    fun withdrawChatRun(spec: ChatRunSpec) {
        PendingChatRuns.withdraw(spec)
    }

    /**
     * Claim the oldest pending chat spec for [conversationId] — [goal] when
     * the caller knows the goal of the run being begun (the registered
     * implementation reads it from the service snapshot, so a scheduled
     * run for the same conversation never steals a chat spec FIFO).
     *
     * Ordering contract the registered implementation relies on:
     * TaskRunControl.begin calls [createRunner], then [modelFor], then
     * [priorTurnsFor], synchronously on one thread — so an implementation
     * may stash the claimed spec in createRunner and serve it from the
     * next two calls (ShiinaApplication does; priorTurnsFor clears it).
     */
    fun claimChatRun(conversationId: String, goal: String? = null): ChatRunSpec? =
        PendingChatRuns.claim(conversationId, goal)
}

/**
 * P24 — one chat send's complete runner spec, registered by ChatState
 * immediately before `TaskService.start(...)` and claimed by the host port
 * when the service begins that run. Carrying the spec (instead of letting
 * the service re-resolve from persisted settings) is what keeps a
 * service-created chat run identical to the old direct run: the metered,
 * effort-resolved model, the exact prior turns, the session's generated-
 * media callbacks, the guest flag/member and ChatState's own sandbox.
 *
 * Scheduled/channel runs register no spec and keep the host port's
 * previous behaviour (persisted main pick, shared sandbox).
 */
class ChatRunSpec(
    val conversationId: String,
    val goal: String,
    /** ChatState's metered, effort-resolved model for this send — never the raw provider model. */
    val meteredModel: ChatModel,
    val priorTurns: List<Turn>,
    /** ChatState's sandbox instance (may be null = sandbox tools off, as direct). */
    val sandbox: SandboxPortImpl?,
    /** ChatState's per-conversation meter for the real conversation-context reading; null = none. */
    val conversationMeter: ConversationMeter? = null,
    /** Persistent workers for send_to_worker/create_worker (main UI tasks only; null elsewhere). */
    val workers: com.example.shiina.core.run.WorkerPort? = null,
    val guest: Boolean = false,
    val guestMemberId: String? = null,
    /** Attendance at dispatch; default Present keeps scheduled/service claims unchanged. */
    val attendance: com.example.shiina.core.run.Attendance = com.example.shiina.core.run.Attendance.Present,
    /**
     * P32: originating channel peer for channel-dispatched tasks, or null
     * for local runs. Travels with the spec so the service-claimed runner
     * (built in ShiinaApplication.createRunner) carries Channel provenance
     * and the same unlock producer the direct runner gets.
     */
    val channelPeer: com.example.shiina.core.run.ChannelPeer? = null,
    /**
     * IMP-182: asks producer for channel-origin runs (a core
     * ChannelInteraction over the origin channel's outbox), or null for
     * local runs. Travels with the spec so the service-claimed runner
     * publishes Needs-You asks (Allow/Refuse buttons) to the origin
     * channel exactly like the direct runner.
     */
    val channelInteraction: com.example.shiina.core.run.Interaction? = null,
    /** P32: per-channel unlock verdict producer (see ChatLoopRunner.channelUnlock). */
    val channelUnlock: (String) -> ((com.example.shiina.core.run.ChannelPeer) -> Boolean)? = { null },
    /** P32: fired when this run's gate performed a real task-driven unlock, so the
     *  service arms the relock obligation ([com.example.shiina.keepalive.TaskRelockHost.onUnlocked]). */
    val onTaskUnlocked: () -> Unit = {},
    /** Inbox copies of this send's image attachments, sent to the model as real images (see ChatLoopRunner). */
    val goalImageFiles: List<java.io.File> = emptyList(),
    /** P117 media stamping onto the originating chat session, as the direct path wires them. */
    val onGeneratedAudio: (GeneratedAudio) -> Unit = {},
    val onGeneratedPhoto: (GeneratedPhoto) -> Unit = {},
    val onGeneratedVideo: (GeneratedVideo) -> Unit = {},
    /** IMP-188: checkpoint this chat run resumes from (null = fresh run). */
    val resumeFrom: com.example.shiina.core.agent.AgentCheckpoint? = null,
    /**
     * Fired once, synchronously inside the host's createRunner, with the
     * service-created runner — ChatState attaches its session there (the
     * service's own start callbacks carry state/activity to its
     * notifications only, so the bridge re-publishes the runner's
     * state/event streams to the session).
     */
    val onRunnerCreated: (ChatLoopRunner) -> Unit = {},
) {
    /** Completed exactly once by [markClaimed]; ChatState's watchdog falls back while this stays incomplete. */
    val claimed = CompletableDeferred<ChatLoopRunner>()

    /**
     * IMP-134: monotonic run token minted by [PendingChatRuns.register]
     * (0 = never registered). A late service begin checks the token
     * against the withdrawn-tombstone set before building or claiming a
     * runner, so a goal whose claim the watchdog gave up on (and the
     * direct runner already owns) is never executed a second time.
     */
    @Volatile var runToken: Long = 0L
        internal set

    fun markClaimed(runner: ChatLoopRunner) {
        if (claimed.complete(runner)) onRunnerCreated(runner)
    }
}

/**
 * P24 — FIFO pending chat specs, keyed by conversation. ChatState registers
 * a spec right before its start intent; the host port claims the oldest
 * spec for the conversation being begun. The service enforces at most one
 * live run per conversation, and intents/promotions claim in the order
 * sends were made. Lock-held map; claim/withdraw are identity-based.
 */
object PendingChatRuns {
    private val lock = Any()
    private val byConversation = LinkedHashMap<String, ArrayDeque<ChatRunSpec>>()

    // IMP-134: withdrawn-tombstone set. awaitServiceClaim withdraws a spec
    // when its 3s grace expires and falls back to a direct runner; without
    // a tombstone a late service begin (cold start > grace) could still
    // claim the withdrawn spec and run the same goal a second time. A
    // tombstoned spec is never claimable again, and markClaimed on it is
    // refused by the caller checking [isWithdrawn].
    private val withdrawn = mutableSetOf<ChatRunSpec>()

    // IMP-134: monotonic run token minted at register. The token travels
    // with the spec so a claim can tell "this send, still live" from a
    // withdrawn tombstone even after the deque entry is long gone; tokens
    // are never reused within a process.
    @Volatile private var nextRunToken: Long = 0L

    fun register(spec: ChatRunSpec) {
        spec.runToken = ++nextRunToken
        synchronized(lock) {
            byConversation.getOrPut(spec.conversationId) { ArrayDeque() }.addLast(spec)
        }
    }

    fun withdraw(spec: ChatRunSpec) {
        synchronized(lock) {
            withdrawn += spec
            val queue = byConversation[spec.conversationId] ?: return
            queue.remove(spec)
            if (queue.isEmpty()) byConversation.remove(spec.conversationId)
        }
    }

    /** IMP-134: true once [spec] was withdrawn (watchdog gave up claiming it). */
    fun isWithdrawn(spec: ChatRunSpec): Boolean = synchronized(lock) { spec in withdrawn }

    /**
     * IMP-134: true when [spec]'s token was withdrawn — the checked form of
     * the tombstone a late begin consults before it builds a runner, so a
     * goal the watchdog already handed to the direct runner never runs twice.
     */
    fun isWithdrawnToken(spec: ChatRunSpec): Boolean =
        spec.runToken != 0L && synchronized(lock) { spec in withdrawn }

    fun claim(conversationId: String, goal: String? = null): ChatRunSpec? {
        synchronized(lock) {
            val queue = byConversation[conversationId] ?: return null
            val next = queue.firstOrNull() ?: return null
            if (next in withdrawn) {
                // Defensive: drop tombstoned heads so a withdrawn spec can
                // never be claimed even if a withdraw raced the deque.
                queue.remove(next)
                if (queue.isEmpty()) byConversation.remove(conversationId)
                return null
            }
            if (goal != null && next.goal != goal) return null
            queue.removeFirst()
            if (queue.isEmpty()) byConversation.remove(conversationId)
            return next
        }
    }
}

/**
 * P31 channel port for [FollowUpHostGlue]'s ResultDelivery calls: resolves a
 * peer to its real core [Channel], or null. Returning null means "not
 * delivered anywhere" — the glue reports that instead of pretending a send.
 */
fun interface TaskResultChannelPort {
    fun channelFor(peer: ChannelPeer): Channel?
}
