package com.example.shiina.task

import com.example.shiina.diagnostics.DiagLog

import android.app.ActivityManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.shiina.a11y.ScreenAccessibility
import com.example.shiina.channels.ShiinaChannels
import com.example.shiina.chat.ConversationStore
import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.agent.DeskTurn
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.DeliveryState
import com.example.shiina.core.run.FileRunStateStore
import com.example.shiina.core.run.FollowUpQueue
import com.example.shiina.core.run.LOCAL_CHANNEL_ID
import com.example.shiina.core.run.ParallelCapability
import com.example.shiina.core.run.ParallelLimit
import com.example.shiina.core.run.RunDeliveryIds
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunRecovery
import com.example.shiina.core.run.StartResult
import com.example.shiina.core.run.TaskCapacity
import com.example.shiina.core.run.TaskCenter
import com.example.shiina.core.run.TaskRelock
import com.example.shiina.core.run.TriggerOutcomes
import com.example.shiina.core.trigger.TriggerWindowState
import com.example.shiina.keepalive.TaskRelockHost
import com.example.shiina.keepalive.TriggerRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * P24 — foreground task service (Shiina's TaskService shape, reduced to
 * Shiina's public ChatLoopRunner API): owns the core
 * `TaskCenter<TaskRun>` (capacity queue/promotion/dedup in
 * core/run/TaskRegistry.kt), a handlers registry keyed by run key, the
 * per-run notifications ([TaskNotifications]), and the P31 follow-up glue
 * ([FollowUpHostGlue]) whose queue is the very instance the TaskCenter uses.
 *
 * P25: the staged-pipeline order this service participates in (registration
 * here, prep/assembly/agent/learning/teardown in the runner + core loop,
 * recovery in onCreate/onDestroy below) is declared once in core
 * `StagedPipeline` (core/run/StagedPipeline.kt); this service does not
 * re-declare it.
 *
 * Host adoption status:
 * 1. DONE (host wiring): `ShiinaApplication.onCreate` registers the one
 *    [TaskHostPort] (Application scope + shared SandboxPortImpl runner,
 *    `ProviderModelFactory.resolve` main pick unmetered,
 *    `ConversationStore.turns(...).takeLast(10)`,
 *    `ShiinaChannels.channelFor`, `ShiinaChannelsOutbox.of`), and
 *    `ShiinaApp` drains follow-ups on every ON_RESUME. Notification
 *    actions (cancel/answer/confirm) and follow-up drains are live.
 *    Honest limits of that registration: service runs are unmetered and
 *    their generated media does not stamp onto chat cards (both seams
 *    are ChatState-private; see ShiinaApplication).
 * 2. PENDING (ChatModels owner): the chat send path still calls its
 *    direct `runner.start(...)` (`startTaskRunner`); routing sends
 *    through [start] instead (so foreground-service promotion covers
 *    chat-originated runs too) and tool/steer paths through
 *    [answer]/[confirm]/[cancel] is that file's follow-up.
 * 3. DONE (P31 SteerCoordinator lifecycle): [TaskRunControl.begin]
 *    publishes one per run via `followUpGlue.steerCoordinatorFor` over the
 *    runner handle's inbox once the handle appears, and
 *    [TaskRunControl.finish] hands unconsumed steers off into the queue
 *    before the finished callback. [steer]/ACTION_STEER feeds it from
 *    outside the chat path (chat steers go through ChatState's runner.send);
 *    handoff-on-finish is correct regardless of who fed the inbox.
 *
 * Honest platform restriction (API 31+): `startForegroundService` from the
 * background throws ForegroundServiceStartNotAllowedException unless an
 * exemption applies (visible activity, exact alarm, etc.). [start] catches
 * that, logs, and returns false — the goal is NOT queued by the service in
 * that case. Hosts that must accept work from the background persist it
 * first with `FollowUpHostGlue.defer(...)` and call [drainFollowUps] when
 * the app next comes forward (Shiina's enqueueFollowUp pattern).
 *
 * RunStore: core's file ledger (`filesDir/runs-v3.json`, ShiinaApp parity),
 * so StoredRun records survive process death. On service create,
 * [RunRecovery.recover] settles runs a dead process left interrupted
 * (once per recovery instance; the told-checks in the durable outbox
 * keep repeat sweeps from re-noticing), and on destroy
 * [RunRecovery.settleInterrupted] does the same while the process lives.
 * Honest gap: there is no app LocalChannel yet, so recovery's local-peer
 * default resolves to no channel and local interrupted runs settle
 * nothing (channel runs settle through their real channel); records
 * stay the core default (null), so the interrupted summary is the
 * generic core text.
 */
class TaskService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var notifications: TaskNotifications? = null
    private var followUpGlue: FollowUpHostGlue? = null

    /** P32 relock host (see [evaluateRelockAfterFinish]); created on first finish that reaches it. */
    private val relockHost: TaskRelockHost by lazy { TaskRelockHost.create(applicationContext) }

    /** Serializes concurrent finish-path relock evaluations (Shiina relockMutex analogue). */
    private val relockMutex = Mutex()

    private val lowRam: Boolean by lazy {
        (getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
    }

    /** Live handlers keyed by run key (TaskRun.control is each run's TaskRunControl). */
    private val handlers = ConcurrentHashMap<String, TaskRun>()

    // IMP-134: channel deliveries still in flight. stopSelf is deferred
    // until this drains to zero (a bare stopSelf() right after launching
    // deliverChannelResult destroyed the service/scope mid-delivery).
    private val pendingDeliveries = java.util.concurrent.atomic.AtomicInteger(0)

    // IMP-134: latest onStartCommand startId seen; stopSelfResult only
    // stops when no newer start arrived since (a newer intent must not be
    // killed by an older finish's stop).
    @Volatile private var lastStartId: Int = 0

    private fun maybeStopSelf() {
        if (handlers.isEmpty() && pendingDeliveries.get() == 0) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(lastStartId)
        }
    }

    private val slotLock = Any()
    private val usedSlots = mutableSetOf<Int>()

    @Volatile private var foregroundKey: String? = null

    internal val center: TaskCenter<TaskRun> by lazy { buildCenter() }

    /**
     * Recovery scope: deliberately NOT [serviceScope] (cancelled in
     * onDestroy) — ShiinaApp's app scope survives service teardown so a
     * settle launched from onDestroy still runs. Process death is the
     * only bound, same as the app scope's.
     */
    private val recoveryScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Core interrupted-run settlement, built over this center's file
     * store + the host's durable outbox (ShiinaApp.runRecovery shape):
     * - channels: real channel by id; the local peer resolves to null
     *   (no app LocalChannel yet — see class KDoc), localPeer keeps
     *   core's default.
     * - triggers: TriggerRuntime.mark (Unknown/Delivered/Failed) with
     *   Shiina's retire/rearm follow-through on delivered/failed.
     * - hasTurn/appendTurn: the shared ConversationStore. Its
     *   appendTurn already refuses a missing (deleted) conversation, so
     *   the epoch only guards reuse of an id this store never reuses;
     *   the epoch argument is accepted and not otherwise consulted.
     * - records/labels/language: core defaults (no reader wired — see
     *   class KDoc).
     */
    private val recovery: RunRecovery by lazy {
        val appContext = applicationContext
        RunRecovery(
            store = center.store,
            outbox = hostPort?.outbox ?: com.example.shiina.core.run.Outbox(),
            channels = { id ->
                if (id == LOCAL_CHANNEL_ID) null else ShiinaChannels.channelFor(appContext, id)
            },
            triggers = object : TriggerOutcomes {
                override fun interrupted(key: String, reason: String) {
                    TriggerRuntime.mark(appContext, key, TriggerWindowState.Unknown, reason)
                }

                override fun delivered(key: String) {
                    TriggerRuntime.mark(appContext, key, TriggerWindowState.Delivered)
                    TriggerRuntime.retireDeliveredOneShots(appContext)
                    TriggerRuntime.rearm(appContext)
                }

                override fun actionFailed(key: String, reason: String) {
                    TriggerRuntime.mark(appContext, key, TriggerWindowState.Failed, reason.take(160))
                    TriggerRuntime.rearm(appContext)
                }
            },
            scope = recoveryScope,
            hasTurn = { threadId, runId ->
                ConversationStore.of(appContext).turns(threadId).any { it.runId == runId }
            },
            appendTurn = { threadId, turn, _ ->
                ConversationStore.of(appContext).appendTurn(threadId, turn)
            },
        )
    }

    private fun buildCenter(): TaskCenter<TaskRun> {
        val host = hostPort
        val glue = host?.let {
            FollowUpHostGlue(filesDir, it.outbox, TaskResultChannelPort { peer -> it.channelFor(peer) })
        } ?: run {
            DiagLog.warn(TAG, "TaskHostPort not registered; follow-ups use a memory queue and runs cannot begin")
            null
        }
        followUpGlue = glue
        liveGlue = glue
        val built = TaskCenter(
            limit = { ParallelLimit(TaskCapacity.max(lowRam), null) },
            conversationOf = { it.conversationId },
            keyOf = { it.key },
            // File ledger (ShiinaApp.runStore: filesDir/runs-v3.json): the
            // same file every service instance reopens, so StoredRuns —
            // and therefore RunRecovery's interrupted sweep — see runs a
            // previous process started.
            store = FileRunStateStore(java.io.File(filesDir, "runs-v3.json")),
            followUps = glue?.queue ?: FollowUpQueue(),
            seatCount = {
                ParallelCapability.detect(Build.VERSION.SDK_INT, lowRam, ParallelCapability.DEFAULT_MAX).max
            },
            create = { conversationId, goal -> newRun(conversationId, goal) },
        )
        liveCenter = built
        return built
    }

    private fun newRun(conversationId: String, goal: String): TaskRun {
        val run = TaskRun(conversationId, goal, slot = acquireSlot())
        val control = TaskRunControl(
            run = run,
            center = { center },
            onStateChanged = { r, state -> onRunState(r, state) },
            onFinished = { r, state -> onRunFinished(r, state) },
            // P31: TaskRunControl.begin publishes this run's
            // SteerCoordinator (over the runner handle's inbox, deferring
            // unconsumed steers into followUpGlue) and hands unconsumed
            // steers off in finish(). Read at begin time via the lambda,
            // after buildCenter has assigned followUpGlue.
            scope = serviceScope,
            followUpGlue = { followUpGlue },
        )
        run.control = control
        handlers[run.key] = run
        return run
    }

    private fun acquireSlot(): Int = synchronized(slotLock) {
        var slot = 0
        while (slot in usedSlots) slot++
        usedSlots += slot
        slot
    }

    private fun releaseSlot(slot: Int) {
        synchronized(slotLock) { usedSlots -= slot }
    }

    fun snapshotState(): TaskCenterState = TaskCenterState.snapshot(center)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications = TaskNotifications(applicationContext).also { it.ensureChannels() }
        onTaskUnlocked = { relockHost.onUnlocked() }
        // Process-start recovery (Shiina TaskService.onCreate): runs a dead
        // process left unfinished in the file ledger are marked
        // interrupted and settled once; runs this process already drives
        // (none at service create) are passed live so they are untouched.
        runCatching { recovery.recover(center.runs().map { RunId(it.key) }.toSet()) }
            .onFailure { DiagLog.warn(TAG, "run recovery on create failed", it) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // IMP-134: remember the newest start so finish-path stops use
        // stopSelfResult(lastStartId) and never kill a newer command.
        lastStartId = startId
        when (intent?.action) {
            ACTION_START -> {
                if (!enterForeground()) return START_NOT_STICKY
                beginFromIntent(intent, channel = false)
            }
            ACTION_START_CHANNEL -> {
                if (!enterForeground()) return START_NOT_STICKY
                beginFromIntent(intent, channel = true)
            }
            ACTION_CANCEL -> cancelRunByKey(intent.getStringExtra(EXTRA_RUN))
            ACTION_ANSWER -> {
                val text = android.app.RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(KEY_REPLY)?.toString()
                    ?: intent.getStringExtra(EXTRA_ANSWER)
                val trimmed = text?.trim().orEmpty()
                val run = handlerFor(intent.getStringExtra(EXTRA_RUN))
                // IMP-129 stale-reply guard: a reply stamped for a superseded
                // ask (EXTRA_ASK_ID != live askId) answers nothing.
                val expectedAskId = intent.getStringExtra(ConfirmationNotifier.EXTRA_ASK_ID)
                if (trimmed.isNotBlank()) {
                    if (run != null) {
                        serviceScope.launch { run.control?.answer(trimmed, expectedAskId) }
                    } else {
                        // IMP-191: no live run (finished run's result banner, or
                        // the service was stopped) — persist the quick-reply
                        // into the run's conversation + follow-up queue so
                        // the text is not lost; drained as a new task/chat
                        // turn on next foreground. Never a fake answer.
                        persistOrphanReply(
                            conversationId = intent.getStringExtra(EXTRA_CONVERSATION),
                            runKey = intent.getStringExtra(EXTRA_RUN),
                            text = trimmed,
                        )
                    }
                }
            }
            ACTION_STEER -> {
                // P31: external steers feed the run's SteerCoordinator (or
                // its inbox before publication); blank text is ignored.
                val text = intent.getStringExtra(EXTRA_STEER_TEXT)
                val run = handlerFor(intent.getStringExtra(EXTRA_RUN))
                if (!text.isNullOrBlank() && run != null) {
                    run.control?.steerCoordinated(text.trim())
                }
            }
            ACTION_CONFIRM -> {
                val choice = when (intent.getStringExtra(EXTRA_CONFIRM_CHOICE)) {
                    "task" -> ConfirmChoice.Task
                    "deny" -> ConfirmChoice.Deny
                    else -> ConfirmChoice.Once
                }
                val run = handlerFor(intent.getStringExtra(EXTRA_RUN))
                // Stale-tap guard: a button stamped for a superseded request
                // (EXTRA_REQUEST != live WaitingConfirmation, or a stale
                // EXTRA_ASK_ID per IMP-129) confirms nothing.
                val expectedKey = if (intent.hasExtra(ConfirmationNotifier.EXTRA_REQUEST))
                    intent.getIntExtra(ConfirmationNotifier.EXTRA_REQUEST, 0) else null
                val expectedAskId = intent.getStringExtra(ConfirmationNotifier.EXTRA_ASK_ID)
                if (run != null) serviceScope.launch { run.control?.confirm(choice, expectedKey, expectedAskId) }
            }
            ACTION_DRAIN_FOLLOWUPS -> drainFollowUps(intent.getStringExtra(EXTRA_CONVERSATION))
            // IMP-169 queue manager: reorder the capacity queue / follow-ups.
            ACTION_MOVE_QUEUED -> {
                val runKey = intent.getStringExtra(EXTRA_RUN)
                val delta = intent.getIntExtra(EXTRA_DELTA, 0)
                val run = runKey?.let { center.byKey(it) }
                if (run != null && center.moveQueued(run, delta)) {
                    Log.i(TAG, "moved queued run $runKey by $delta (IMP-169)")
                }
            }
            ACTION_PROMOTE_QUEUED -> {
                val runKey = intent.getStringExtra(EXTRA_RUN)
                val run = runKey?.let { center.byKey(it) }
                if (run != null && center.promoteQueued(run)) {
                    Log.i(TAG, "promoted queued run $runKey (IMP-169)")
                }
            }
            // IMP-169 queue manager: hold/release one capacity run, or the whole queue.
            ACTION_PAUSE_QUEUED -> {
                val runKey = intent.getStringExtra(EXTRA_RUN)
                val paused = intent.getBooleanExtra(EXTRA_PAUSED, true)
                val run = runKey?.let { center.byKey(it) }
                val applied = run != null && if (paused) center.pauseQueued(run) else center.resumeQueued(run)
                if (applied) Log.i(TAG, "queued run $runKey paused=$paused (IMP-169)")
                // IMP-169: the same-process caller (pauseQueued) already
                // resumed the run directly, so this handler's resume returns
                // false — still release whatever the freed seat allows, or
                // the resumed run waits for the next finish to start.
                if (!paused) center.releaseReadyQueued().forEach { beginPromoted(it) }
            }
            ACTION_PAUSE_QUEUE -> {
                val paused = intent.getBooleanExtra(EXTRA_PAUSED, true)
                val held = if (paused) center.pauseAllQueued() else center.resumeAllQueued()
                val glue = followUpGlue
                val followHeld = when {
                    glue == null -> 0
                    paused -> if (glue.queue.pauseAll()) glue.queue.changes.value.count { !it.claimed } else 0
                    else -> if (glue.queue.resumeAll()) glue.queue.changes.value.count { !it.claimed } else 0
                }
                Log.i(TAG, "queue paused=$paused capacity=$held followUps=$followHeld (IMP-169)")
                if (!paused) {
                    center.releaseReadyQueued().forEach { beginPromoted(it) }
                    drainFollowUps(null)
                }
            }
        }
        // IMP-134: deferred while a channel delivery is in flight.
        maybeStopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // Real cancellation through each runner before the scope goes away.
        handlers.values.forEach { it.control?.cancel() }
        if (handlers.isNotEmpty()) {
            runCatching { center.store.interruptUnfinished() }
                .onFailure { DiagLog.warn(TAG, "interruptUnfinished failed", it) }
            // Settle now while the process lives (recoveryScope outlives
            // this service); the next onCreate recover() sweeps whatever
            // died with the process before finishing.
            // IMP-134: settle BEFORE cancelling the scope, so channel
            // delivery launched on serviceScope is not cancelled mid-flight.
            runCatching { kotlinx.coroutines.runBlocking { recovery.settleInterrupted() } }
                .onFailure { DiagLog.warn(TAG, "settleInterrupted failed", it) }
            handlers.values.forEach { notifications?.cancelRunNotifications(it) }
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    // ---------- start / drain ----------

    private fun beginFromIntent(intent: Intent, channel: Boolean) {
        val host = hostPort ?: run {
            DiagLog.error(TAG, "TaskHostPort not registered by the host; cannot start task (see TaskService KDoc)")
            return
        }
        val goal = intent.getStringExtra(EXTRA_GOAL).orEmpty()
        if (goal.isBlank()) {
            DiagLog.warn(TAG, "start intent without a goal; ignoring")
            return
        }
        val peer: ChannelPeer?
        val conversationId: String
        val channelMessageId: String?
        if (channel) {
            peer = ChannelPeer(
                channelId = intent.getStringExtra(EXTRA_CHANNEL_ID).orEmpty(),
                peerId = intent.getStringExtra(EXTRA_PEER_ID).orEmpty(),
                threadId = intent.getStringExtra(EXTRA_CONVERSATION).orEmpty(),
                group = intent.getStringExtra(EXTRA_PEER_GROUP),
                replyReference = intent.getStringExtra(EXTRA_PEER_REPLY_REFERENCE),
            )
            conversationId = peer.threadId
            channelMessageId = intent.getStringExtra(EXTRA_CHANNEL_MESSAGE_ID)
        } else {
            peer = null
            conversationId = intent.getStringExtra(EXTRA_CONVERSATION) ?: "shiina-chat"
            channelMessageId = null
        }
        if (conversationId.isBlank()) {
            DiagLog.warn(TAG, "start intent without a conversation; ignoring")
            return
        }
        when (val result = center.tryStart(conversationId, goal, channelPeer = peer, channelMessageId = channelMessageId)) {
            is StartResult.Started -> {
                result.run.channelPeer = peer
                beginRun(result.run, host)
            }
            is StartResult.Queued -> {
                result.run.channelPeer = peer
                Log.i(TAG, "run ${result.run.key} queued at position ${result.position}")
                refreshRunNotification(result.run)
            }
            StartResult.DuplicateChannelMessage ->
                Log.i(TAG, "duplicate channel message for conversation $conversationId; not re-run")
            StartResult.DuplicateFollowUp ->
                Log.i(TAG, "duplicate follow-up for conversation $conversationId; not re-run")
            StartResult.AlreadyRunningInConversation ->
                Log.i(TAG, "conversation $conversationId already has a task; host should defer via FollowUpHostGlue")
        }
        updateForeground()
    }

    private fun drainFollowUps(conversationId: String?) {
        val host = hostPort ?: run {
            DiagLog.warn(TAG, "drain requested but TaskHostPort is not registered; items stay queued")
            return
        }
        if (handlers.isEmpty() && !enterForeground()) return
        for (item in center.takeReady(conversationId)) {
            when (val result = center.tryStart(
                item.conversationId, item.text,
                followUp = item, channelPeer = item.channelPeer, channelMessageId = item.channelMessageId,
            )) {
                is StartResult.Started -> {
                    result.run.channelPeer = item.channelPeer
                    beginRun(result.run, host)
                }
                is StartResult.Queued -> {
                    result.run.channelPeer = item.channelPeer
                    refreshRunNotification(result.run)
                }
                StartResult.DuplicateChannelMessage -> center.followUps.remove(item.id)
                StartResult.DuplicateFollowUp -> Unit // tryStart already removed it
                StartResult.AlreadyRunningInConversation -> Unit // tryStart re-added it unclaimed
            }
        }
        updateForeground()
        maybeStopSelf()
    }

    private fun beginRun(run: TaskRun, host: TaskHostPort) {
        foregroundKey = run.key
        val begun = run.control?.begin(this, host) == true
        if (!begun) {
            DiagLog.error(TAG, "host supplied no runner/model for run ${run.key}; ending its registration")
            abortRun(run)
            return
        }
        refreshRunNotification(run)
    }

    private fun abortRun(run: TaskRun) {
        if (!run.finishedOnce.compareAndSet(false, true)) return
        val promoted = center.onEnded(run)
        unregister(run)
        promoted.forEach { beginPromoted(it) }
        evaluateRelockAfterFinish(run)
        updateForeground()
    }

    private fun beginPromoted(run: TaskRun) {
        val host = hostPort ?: run {
            DiagLog.error(TAG, "promoted run ${run.key} but TaskHostPort is gone; aborting it")
            abortRun(run)
            return
        }
        beginRun(run, host)
    }

    // ---------- cancel / state / finish ----------

    private fun handlerFor(runKey: String?): TaskRun? =
        if (runKey != null) handlers[runKey] else foregroundKey?.let { handlers[it] }

    private fun cancelRunByKey(runKey: String?) {
        val run = handlerFor(runKey) ?: run {
            Log.i(TAG, "cancel for unknown run key $runKey; nothing to do")
            return
        }
        if (center.cancelIfQueued(run)) {
            // Queued: never began, so there is no runner to stop; unregister honestly.
            if (run.finishedOnce.compareAndSet(false, true)) unregister(run)
            Log.i(TAG, "cancelled queued run ${run.key}")
        } else if (run.control?.cancel() == true) {
            // Running: cancellation already went through handle.cancel() + runner.stop();
            // the runner's terminal onFinished performs the end marks/promotion.
            Log.i(TAG, "cancel requested for running run ${run.key}")
        } else if (!run.isFinished) {
            abortRun(run)
        }
        updateForeground()
    }

    private fun onRunState(run: TaskRun, state: TaskState) {
        if (state is TaskState.Terminal) return // finish path owns terminal handling
        refreshRunNotification(run)
    }

    private fun onRunFinished(run: TaskRun, state: TaskState) {
        val reply = when (state) {
            is TaskState.Succeeded -> state.answer
            is TaskState.Failed -> state.reason
            else -> null
        }
        val successful = when (state) {
            is TaskState.Succeeded -> true
            is TaskState.Failed -> false
            else -> null
        }
        val deliveryId = notifications?.resultDeliveryId(run.key) ?: RunDeliveryIds.result(run.key)
        // markResult only records the outcome (phase Aftercare). markDelivered
        // fires per-branch below, only once the result actually reached the
        // user (local notification posted, or channel send completed) —
        // never upfront, so an undelivered result stays visibly Aftercare.
        center.markResult(run, reply, deliveryId = deliveryId, successful = successful)
        val promoted = center.onEnded(run)
        unregister(run)
        val peer = run.channelPeer
        if (peer != null) {
            pendingDeliveries.incrementAndGet()
            serviceScope.launch {
                try {
                    if (deliverChannelResult(run, peer, state, reply)) center.markDelivered(run)
                } finally {
                    // IMP-134: the delivery coroutine owns the deferred
                    // stop — decrement, then stop only if nothing remains.
                    pendingDeliveries.decrementAndGet()
                    maybeStopSelf()
                }
            }
        } else if (notifications?.postResult(run, state) == true) {
            center.markDelivered(run)
            // IMP-191 verify: the finished run just left the live set;
            // refresh the unified row from what is actually left so
            // Home does not keep showing the finished run as running.
            // Promoted runs below re-post via refreshRunNotification;
            // this covers the no-promotion case (result visible,
            // summary honest).
            notifications?.refreshSummary(
                TaskNotifications.categoryCounts(
                    center.runs().map { it.lastState to center.isQueued(it) },
                ),
            )
        }
        promoted.forEach { beginPromoted(it) }
        evaluateRelockAfterFinish(run)
        updateForeground()
        // IMP-134: a channel delivery launched above may still be in
        // flight; maybeStopSelf defers the stop until it lands.
        maybeStopSelf()
    }

    /**
     * P32 — production caller for keepalive's [TaskRelockHost] (core
     * TaskRelock policy; Shiina TaskRelockOps mirror): after a run ends,
     * evaluate the relock obligation. The live inputs are read inside
     * [TaskRelockHost.create] — main-screen interaction count
     * (ScreenAccessibility.mainInteractionCount) and keyguard lock state —
     * and core additionally needs runsRemain, supplied here as "any other
     * run still live in this service" ([handlers] non-empty after this run
     * unregistered and promotions began). Deliberately NOT
     * `center.phoneUsers(...)`: its seat pool is never taken in production
     * (runners hold ChatLoopRunner's separate pool keyed by spec id), so it
     * would dishonestly read empty and could lock under a phone-using run.
     * Conservative side effect: a chat-only run also defers the lock; the
     * obligation is kept and the next finish re-evaluates.
     *
     * No obligation, no action: [TaskRelockHost.onUnlocked] must have been
     * recorded by whoever actually performed a task-driven unlock. No
     * production unlock executor is wired yet, so today this evaluates to
     * NONE and invents nothing — it must never fake an obligation at
     * finish, which would relock a phone the user unlocked themselves.
     *
     * WAIT_IDLE gets Shiina's idle grace: capture the interaction count,
     * suspend-delay, [TaskRelockHost.idleElapsed] re-baselines only if
     * nobody interacted in between, then re-evaluate. LOCK is returned only
     * after the host's locker ran AND keyguard actually reads locked;
     * WARN (accessibility absent/refused/unconfirmed) and a failed idle
     * grace keep the obligation and log honestly that the phone may still
     * be unlocked — never claimed locked.
     *
     * Threading: the host's lockNow confirmation poll Thread.sleeps on the
     * calling thread (bounded 20x100ms; unavoidable in the existing
     * `() -> Boolean` seam), so evaluation never runs on main or the finish
     * caller — it launches on [serviceScope] (Dispatchers.Default) under
     * [relockMutex], wrapped NonCancellable so the stopSelf in
     * [onRunFinished] cannot abort a lock attempt mid-flight (process death
     * can still lose the in-memory obligation: same limit as the RunStore
     * honesty in the class KDoc). The idle grace is a suspending delay.
     */
    private fun evaluateRelockAfterFinish(finished: TaskRun) {
        if (!relockHost.hasObligation()) return
        serviceScope.launch {
            // NonCancellable outermost: acquiring the mutex must survive a
            // scope cancel from the stopSelf racing this evaluation.
            withContext(NonCancellable) {
                relockMutex.withLock {
                    var decision = relockHost.evaluate(runsRemain = handlers.isNotEmpty())
                    var idleGraceFailed = false
                    if (decision == TaskRelock.Decision.WAIT_IDLE) {
                        val before = ScreenAccessibility.mainInteractionCount()
                        delay(RELOCK_IDLE_GRACE_MS)
                        if (relockHost.idleElapsed(startInteractions = before)) {
                            decision = relockHost.evaluate(runsRemain = handlers.isNotEmpty())
                        } else {
                            idleGraceFailed = true
                            DiagLog.warn(TAG, "relock deferred after task ${finished.key}: user interacted " +
                                    "during idle grace; obligation kept, phone may still be unlocked")
                        }
                    }
                    if (!idleGraceFailed) {
                        when (decision) {
                            TaskRelock.Decision.LOCK ->
                                Log.i(TAG, "phone relocked after task ${finished.key} finished (keyguard confirmed)")
                            TaskRelock.Decision.WARN, TaskRelock.Decision.WAIT_IDLE ->
                                DiagLog.warn(TAG, "relock not confirmed after task ${finished.key}: obligation kept, " +
                                        "phone may still be unlocked — check it yourself")
                            TaskRelock.Decision.WAIT ->
                                Log.i(TAG, "relock deferred after task ${finished.key}: other runs remain; obligation kept")
                            TaskRelock.Decision.NONE -> Unit // already locked (core cleared it) or no obligation
                        }
                    }
                }
                maybeStopSelf()
            }
        }
    }

    /** True only when the result reached the user: channel send completed, or the local fallback notification posted. */
    private suspend fun deliverChannelResult(run: TaskRun, peer: ChannelPeer, state: TaskState, reply: String?): Boolean {
        val glue = followUpGlue
        if (glue == null) {
            DiagLog.warn(TAG, "no FollowUpHostGlue for channel result of ${run.key}; posting locally instead")
            return notifications?.postResult(run, state) == true
        }
        val result = Delivery.Result(
            id = RunDeliveryIds.result(run.key),
            threadId = peer.threadId,
            text = reply.orEmpty(),
            title = TaskNotifications.describeTitle(state),
        )
        val deliveredNow = runCatching {
            val prepared = glue.prepareResult(peer, result)
            if (prepared) glue.sendResult(peer, result) else null
        }.getOrElse {
            if (it is kotlinx.coroutines.CancellationException) throw it
            DiagLog.warn(TAG, "channel result delivery failed for ${run.key}", it)
            null
        }
        if (deliveredNow == null) {
            // No channel / failed preparation: surface locally rather than claim delivery.
            return notifications?.postResult(run, state) == true
        }
        if (deliveredNow != DeliveryState.Delivered) {
            // The channel existed but the send did not complete (Failed /
            // Uncertain / Pending): core ResultDelivery has already recorded
            // its failed/uncertain notice in the outbox (RunRecovery's
            // told-checks read exactly those), so claiming delivery here
            // would end the run as if the user got the result. Leave it
            // Aftercare instead — same rule as RunRecovery.settle.
            DiagLog.warn(TAG, "channel result for ${run.key} not delivered (state=$deliveredNow); result stays Aftercare")
            return false
        }
        Log.i(TAG, "channel result for ${run.key} delivered as $deliveredNow")
        return true
    }

    private fun unregister(run: TaskRun) {
        handlers.remove(run.key)
        releaseSlot(run.slot)
        // IMP-191 verify: do NOT cancel the unified summary here when
        // other runs remain — onRunFinished/abortRun refresh it from the
        // live snapshot right after. Cancelling unconditionally left a
        // window with children but no summary (un-collapsed husks) and,
        // with no later progress tick, a permanently missing group row.
        // With no runs left the summary must go (no empty husk).
        val notifier = notifications
        val remaining = handlers.values.count { !it.isFinished }
        if (remaining == 0 && handlers.isEmpty()) {
            notifier?.cancelRunNotifications(run)
        } else {
            notifier?.cancelProgressAndAttention(run)
        }
        if (foregroundKey == run.key) foregroundKey = null
    }

    // ---------- IMP-191 quick-reply persistence ----------

    /**
     * IMP-191: a quick-reply typed on a finished run's result banner (or
     * after the service stopped) has no live ask to answer. Persist it
     * durably — a user turn in the run's conversation plus a follow-up
     * queue entry drained as the next task — instead of dropping it.
     * Returns false (and logs) when there is no conversation to attach
     * to; the reply action is never faked as answered.
     */
    private fun persistOrphanReply(conversationId: String?, runKey: String?, text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return false
        val target = conversationId?.takeIf { it.isNotBlank() }
            ?: runKey?.let { center.byKey(it)?.conversationId }
            ?: return false.also {
                DiagLog.warn(TAG, "IMP-191 orphan reply dropped: no conversation for run $runKey")
            }
        val now = System.currentTimeMillis()
        val appended = runCatching {
            ConversationStore.of(applicationContext).appendTurn(
                target,
                Turn(trimmed, "", DeskTurn.STATUS, runId = runKey, atMs = now),
                now,
            )
        }.getOrElse {
            DiagLog.warn(TAG, "IMP-191 orphan reply append failed for $target", it)
            false
        }
        // Queue the same text as the next task of this conversation; the
        // existing drain (on foreground / next start) runs it for real.
        // defer() is a synchronous durable write (no suspend), so it runs
        // inline here — no coroutine needed.
        val glue = followUpGlue ?: liveGlue
        val queued = glue?.let {
            runCatching { it.defer(text = trimmed, conversationId = target) }
                .getOrElse { e ->
                    DiagLog.warn(TAG, "IMP-191 orphan reply defer failed for $target", e)
                    false
                }
        } ?: false
        if (queued) runCatching { drainFollowUps(target) }
        Log.i(TAG, "IMP-191 orphan reply persisted for $target (appended=$appended queued=$queued)")
        return appended || queued
    }

    // ---------- notifications / foreground ----------

    private fun refreshRunNotification(run: TaskRun) {
        val notifier = notifications ?: return
        val state = run.lastState
        val notification = notifier.progressNotification(
            run = run,
            state = state,
            activeCount = center.running().size,
            queued = center.isQueued(run),
        )
        if (run.key == foregroundKey) {
            runCatching { startForegroundTyped(notifier.progressId(run), notification) }
                .onFailure { DiagLog.warn(TAG, "foreground notification refresh failed for ${run.key}", it) }
            // IMP-191 verify: the foreground child alone does not refresh
            // the unified summary; siblings still collapse under it.
            // Re-post honest counts here too (no-op cost: one notify).
            notifier.refreshSummary(
                TaskNotifications.categoryCounts(
                    center.runs().map { it.lastState to center.isQueued(it) },
                ),
            )
        } else if (!notifier.isSilenced(run.conversationId)) {
            // IMP-191: grouped posting (unified summary + honest category
            // snapshot from the live center, preserving this run's queued
            // flag for its child category).
            val counts = TaskNotifications.categoryCounts(
                center.runs().map { it.lastState to center.isQueued(it) },
            )
            notifier.postProgress(
                run,
                notification,
                categoryCounts = counts,
                queued = center.isQueued(run),
            )
        }
        notifier.postAttention(
            run,
            state?.takeUnless { it is TaskState.Terminal }?.let { notifier.attentionNotification(run, it) },
        )
    }

    private fun updateForeground() {
        if (handlers.isEmpty()) {
            foregroundKey = null
            return
        }
        val current = foregroundKey?.let { handlers[it] }?.takeIf { !it.isFinished }
        if (current != null) {
            refreshRunNotification(current)
            return
        }
        val next = handlers.values.firstOrNull { !it.isFinished } ?: return
        foregroundKey = next.key
        refreshRunNotification(next)
    }

    private fun enterForeground(): Boolean {
        val notifier = notifications ?: return false
        return try {
            startForegroundTyped(TaskNotifications.ID_PROGRESS_FIRST, notifier.preparingNotification())
            true
        } catch (e: Exception) {
            DiagLog.error(TAG, "startForeground failed (manifest FGS type/permission missing?)", e)
            // IMP-134: structural refusal — nothing can be running or
            // delivering when foreground entry itself failed; stop for
            // this start only so a racing newer start survives.
            stopSelfResult(lastStartId)
            false
        }
    }

    private fun startForegroundTyped(id: Int, notification: android.app.Notification) {
        // Mirrors KeepAliveService.foregroundType(): read the manifest-declared
        // type (specialUse for this service) instead of hard-coding a constant.
        val type = foregroundType()
        try {
            if (type != 0) startForeground(id, notification, type) else startForeground(id, notification)
        } catch (e: Exception) {
            DiagLog.error(TAG, "typed startForeground failed", e)
            throw e
        }
    }

    private fun foregroundType(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        return runCatching {
            val info = packageManager.getServiceInfo(
                ComponentName(this, TaskService::class.java), 0,
            )
            info.foregroundServiceType
        }.getOrDefault(0)
    }

    companion object {
        private const val TAG = "ShiinaTask"

        /** Shiina RELOCK_IDLE_GRACE_MS: how long to wait out a user's last interaction before re-baselining (see [evaluateRelockAfterFinish]). */
        private const val RELOCK_IDLE_GRACE_MS = 5_000L

        /** Host registration seam (see class KDoc for the exact adoption lines). */
        @Volatile var hostPort: TaskHostPort? = null

        /**
         * P31: process-level handle to the one [FollowUpHostGlue] the running
         * service built its TaskCenter queue from (set in buildCenter). Chat
         * steers with no live run defer onto this same instance — a second
         * queue over the same file would diverge in memory. Null until the
         * service first builds its center.
         */
        @Volatile var liveGlue: FollowUpHostGlue? = null
            internal set

        /**
         * P24: process-level handle to the running service's [TaskCenter]
         * (set in buildCenter), so UI surfaces can read a
         * [TaskCenterState] snapshot without a Service instance. Null until
         * the service first builds its center.
         */
        @Volatile var liveCenter: TaskCenter<TaskRun>? = null
            internal set

        /** Live [TaskCenterState] snapshot, or null when no service center exists yet. */
        fun liveSnapshot(): TaskCenterState? = liveCenter?.let { TaskCenterState.snapshot(it) }

        /**
         * P32: process-level relock arming for a task-driven unlock performed
         * by a runner (gate unlock-drive). Set by the running service to its
         * [TaskRelockHost.onUnlocked]; runners call it only after a real
         * performed unlock, never when the user unlocked themselves.
         */
        @Volatile var onTaskUnlocked: (() -> Unit)? = null

        const val ACTION_START = "com.example.shiina.task.START"
        const val ACTION_START_CHANNEL = "com.example.shiina.task.START_CHANNEL"
        const val ACTION_CANCEL = "com.example.shiina.task.CANCEL"
        const val ACTION_ANSWER = "com.example.shiina.task.ANSWER"
        const val ACTION_CONFIRM = "com.example.shiina.task.CONFIRM"
        const val ACTION_STEER = "com.example.shiina.task.STEER"
        const val ACTION_DRAIN_FOLLOWUPS = "com.example.shiina.task.DRAIN_FOLLOWUPS"
        const val ACTION_MOVE_QUEUED = "com.example.shiina.task.MOVE_QUEUED"
        const val ACTION_PROMOTE_QUEUED = "com.example.shiina.task.PROMOTE_QUEUED"
        /** IMP-169 queue manager: hold or release one capacity-queued run ([EXTRA_PAUSED]). */
        const val ACTION_PAUSE_QUEUED = "com.example.shiina.task.PAUSE_QUEUED"
        /** IMP-169 queue manager: hold or release the whole queue (follow-ups + capacity). */
        const val ACTION_PAUSE_QUEUE = "com.example.shiina.task.PAUSE_QUEUE"

        const val EXTRA_GOAL = "goal"
        const val EXTRA_CONVERSATION = "conversation"
        const val EXTRA_RUN = "run"
        /** IMP-084: notification deep-link extras (activity intents only; [EXTRA_RUN] stays the service-registry key). */
        const val EXTRA_RUN_ID = "run_id"
        const val EXTRA_OPEN_TAKEOVER = "open_takeover"
        const val EXTRA_ANSWER = "answer"
        const val EXTRA_CONFIRM_CHOICE = "confirm_choice"
        const val EXTRA_STEER_TEXT = "steer_text"
        const val EXTRA_CHANNEL_ID = "channel_id"
        const val EXTRA_PEER_ID = "peer_id"
        const val EXTRA_PEER_GROUP = "peer_group"
        const val EXTRA_PEER_REPLY_REFERENCE = "peer_reply_reference"
        const val EXTRA_CHANNEL_MESSAGE_ID = "channel_message_id"
        const val EXTRA_DELTA = "delta"
        const val EXTRA_PAUSED = "paused"
        const val KEY_REPLY = "reply"

        /**
         * Start a task in the foreground service. Returns false when the
         * system rejects the start (API 31+ background restriction or no
         * foreground exemption) — nothing was queued, so the caller owns
         * persisting the goal (FollowUpHostGlue.defer) and draining later.
         */
        fun start(context: Context, goal: String, conversationId: String? = null): Boolean =
            dispatchForeground(
                context,
                Intent(context, TaskService::class.java).setAction(ACTION_START)
                    .putExtra(EXTRA_GOAL, goal)
                    .apply { if (conversationId != null) putExtra(EXTRA_CONVERSATION, conversationId) }
            )

        /** Channel-originated task; [peer] is retained for dedup and result delivery. */
        fun startChannel(context: Context, peer: ChannelPeer, messageId: String, goal: String): Boolean =
            dispatchForeground(
                context,
                Intent(context, TaskService::class.java).setAction(ACTION_START_CHANNEL)
                    .putExtra(EXTRA_GOAL, goal)
                    .putExtra(EXTRA_CONVERSATION, peer.threadId)
                    .putExtra(EXTRA_CHANNEL_ID, peer.channelId)
                    .putExtra(EXTRA_PEER_ID, peer.peerId)
                    .putExtra(EXTRA_PEER_GROUP, peer.group)
                    .putExtra(EXTRA_PEER_REPLY_REFERENCE, peer.replyReference)
                    .putExtra(EXTRA_CHANNEL_MESSAGE_ID, messageId)
            )

        /** Cancel one run by key, or the foreground (shown) run when [runKey] is null. */
        fun cancel(context: Context, runKey: String? = null): Boolean =
            dispatchService(
                context,
                Intent(context, TaskService::class.java).setAction(ACTION_CANCEL)
                    .apply { if (runKey != null) putExtra(EXTRA_RUN, runKey) },
            )

        fun answer(context: Context, text: String, runKey: String? = null): Boolean =
            dispatchService(
                context,
                Intent(context, TaskService::class.java).setAction(ACTION_ANSWER)
                    .putExtra(EXTRA_ANSWER, text)
                    .apply { if (runKey != null) putExtra(EXTRA_RUN, runKey) },
            )

        /** P31: steer the foreground (or [runKey]) run mid-flight, through its SteerCoordinator. */
        fun steer(context: Context, text: String, runKey: String? = null): Boolean =
            dispatchService(
                context,
                Intent(context, TaskService::class.java).setAction(ACTION_STEER)
                    .putExtra(EXTRA_STEER_TEXT, text)
                    .apply { if (runKey != null) putExtra(EXTRA_RUN, runKey) },
            )

        fun confirm(context: Context, choice: ConfirmChoice, runKey: String? = null): Boolean =
            dispatchService(
                context,
                Intent(context, TaskService::class.java).setAction(ACTION_CONFIRM)
                    .putExtra(EXTRA_CONFIRM_CHOICE, choiceWire(choice))
                    .apply { if (runKey != null) putExtra(EXTRA_RUN, runKey) },
            )

        /** Let the service claim ready follow-ups for [conversationId] (null = any conversation). */
        fun drainFollowUps(context: Context, conversationId: String? = null): Boolean =
            dispatchService(
                context,
                Intent(context, TaskService::class.java).setAction(ACTION_DRAIN_FOLLOWUPS)
                    .apply { if (conversationId != null) putExtra(EXTRA_CONVERSATION, conversationId) },
            )

        /**
         * IMP-169 queue manager: move one queued capacity run by [delta]
         * (-1 = earlier). Applied directly to the live center when the
         * service is up (same process), else dispatched as an intent.
         */
        fun moveQueued(context: Context, runKey: String, delta: Int): Boolean {
            val center = liveCenter
            val run = center?.byKey(runKey)
            if (run != null && center.moveQueued(run, delta)) return true
            return dispatchService(
                context,
                Intent(context, TaskService::class.java).setAction(ACTION_MOVE_QUEUED)
                    .putExtra(EXTRA_RUN, runKey).putExtra(EXTRA_DELTA, delta),
            )
        }

        /** IMP-169 queue manager: promote one queued capacity run to the head of the capacity queue. */
        fun promoteQueued(context: Context, runKey: String): Boolean {
            val center = liveCenter
            val run = center?.byKey(runKey)
            if (run != null && center.promoteQueued(run)) return true
            return dispatchService(
                context,
                Intent(context, TaskService::class.java).setAction(ACTION_PROMOTE_QUEUED)
                    .putExtra(EXTRA_RUN, runKey),
            )
        }

        /**
         * IMP-169 queue manager: hold or release one capacity-queued run.
         * Applied to the live center when the service is up (same process),
         * and when releasing, any run freed into a seat is begun by the
         * caller via [releaseReadyQueued] results — direct application
         * returns the released runs' keys so ChatState can begin them
         * through the service drain path.
         */
        fun pauseQueued(context: Context, runKey: String, paused: Boolean): Boolean {
            val center = liveCenter
            val run = center?.byKey(runKey)
            if (run != null) {
                val applied = if (paused) center.pauseQueued(run) else center.resumeQueued(run)
                if (applied && !paused) {
                    // Released: start whatever the freed seat allows now.
                    dispatchService(
                        context,
                        Intent(context, TaskService::class.java).setAction(ACTION_PAUSE_QUEUED)
                            .putExtra(EXTRA_RUN, runKey).putExtra(EXTRA_PAUSED, false),
                    )
                }
                return applied
            }
            return dispatchService(
                context,
                Intent(context, TaskService::class.java).setAction(ACTION_PAUSE_QUEUED)
                    .putExtra(EXTRA_RUN, runKey).putExtra(EXTRA_PAUSED, paused),
            )
        }

        /**
         * IMP-169 queue manager: hold or release the whole queue.
         * Capacity holds and the follow-up queue's persisted global hold
         * flip together; when the service is up the same call resumes
         * claimable work (released capacity runs begin, follow-ups drain).
         * Returns true when the hold state actually changed (or was dispatched).
         */
        fun pauseQueue(context: Context, paused: Boolean): Boolean {
            val center = liveCenter
            val glue = liveGlue
            if (center != null) {
                if (paused) center.pauseAllQueued() else center.resumeAllQueued()
                glue?.queue?.let { if (paused) it.pauseAll() else it.resumeAll() }
                // Re-dispatch only to begin/drain on release; holding needs no service work.
                if (!paused) {
                    return dispatchService(
                        context,
                        Intent(context, TaskService::class.java).setAction(ACTION_PAUSE_QUEUE)
                            .putExtra(EXTRA_PAUSED, false),
                    )
                }
                return true
            }
            return dispatchService(
                context,
                Intent(context, TaskService::class.java).setAction(ACTION_PAUSE_QUEUE)
                    .putExtra(EXTRA_PAUSED, paused),
            )
        }

        /** Stop the service itself (running tasks are cancelled through their runners in onDestroy). */
        fun stop(context: Context) {
            context.applicationContext.stopService(Intent(context, TaskService::class.java))
        }

        private fun choiceWire(choice: ConfirmChoice): String = when (choice) {
            ConfirmChoice.Once -> "once"
            ConfirmChoice.Task -> "task"
            ConfirmChoice.Deny -> "deny"
        }

        private fun dispatchForeground(context: Context, intent: Intent): Boolean = runCatching {
            ContextCompat.startForegroundService(context.applicationContext, intent)
            true
        }.getOrElse {
            DiagLog.error(TAG, "startForegroundService rejected (API 31+ background-start restriction?)", it)
            false
        }

        private fun dispatchService(context: Context, intent: Intent): Boolean = runCatching {
            // If the service is not running and the app is in the background,
            // startService throws on modern Android — reported, not faked.
            context.applicationContext.startService(intent)
            true
        }.getOrElse {
            DiagLog.error(TAG, "startService rejected", it)
            false
        }
    }
}
