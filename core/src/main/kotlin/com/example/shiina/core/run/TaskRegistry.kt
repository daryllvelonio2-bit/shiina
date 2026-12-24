package com.example.shiina.core.run

import com.example.shiina.core.screen.uistate.AppWait

sealed interface StartResult<out R> {
    data class Started<R>(val run: R) : StartResult<R>
    /** Beyond the total task cap, queued at position [position] in line. */
    data class Queued<R>(val run: R, val position: Int) : StartResult<R>
    /** An already-registered channel message is never executed again, including server redeliveries after a process restart. */
    data object DuplicateChannelMessage : StartResult<Nothing>
    /** This queued item has already had a run registered; whatever later happens to that run (interrupted, cancelled, ended), it must never execute again. */
    data object DuplicateFollowUp : StartResult<Nothing>
    /** This conversation already has a task (running or queued): not accepted; the conversation's own persistent queue queues it instead. */
    data object AlreadyRunningInConversation : StartResult<Nothing>
}

/**
 * Running tasks indexed by conversation, the total task cap, phone seats ([seats]) and cross-task app contention ([resources]).
 * [limit] [limit] is only the total cap (a wide constant, see [TaskCapacity]); how many tasks operate the phone at once is limited by seats, and chat is unaffected by it.
 * [create] [create] builds the task object at registration time; R in the product is the host's task type (this file does not know it), replaced by a plain object in tests.
 *
 * This is the pure-core version of the app layer's TaskCenter: generics + lambda injection, all state in memory and in [store]/[followUps],
 * with no Android types. The host's foreground service (TaskService) stays in the app layer, P24. Default parameter order matches Shiina's.
 */
class TaskCenter<R : Any>(
    private val limit: () -> ParallelLimit,
    private val conversationOf: (R) -> String,
    /** The task's unique id (notification buttons carry it); two consecutive tasks in one conversation have different ids. */
    private val keyOf: (R) -> String,
    val store: RunStore = MemoryRunStore(),
    val resources: ResourceScheduler = ResourceScheduler(),
    /** Persistent queue for the next task in the same conversation; tests swap in an in-memory implementation. */
    val followUps: FollowUpQueue = FollowUpQueue(),
    /** Serialization key per workspace; isolated per conversation by default, and conversations of the same project queue serially when a workspace resolver is passed. */
    private val workspaceOf: (R) -> String = conversationOf,
    private val resolveWorkspace: (String) -> String = { it },
    /** Phone seat count, read fresh each time; called under [PhoneSeats]' lock, so it must be cheap and take no other lock. */
    seatCount: () -> Int = { 1 },
    private val create: (conversationId: String, goal: String) -> R,
) {
    private val running = mutableListOf<R>()
    private val queued = mutableListOf<R>()
    /** IMP-169: capacity-queued runs the user held back, held by identity like [queued]; a paused run is never promoted until resumed. */
    private val pausedQueued = mutableListOf<R>()
    /** Slots for operating the phone at the same time, taken by task id ([keyOf]); released in [onEnded] when a task finishes. */
    val seats = PhoneSeats(seatCount)
    /** Migrating callers keep taking resources from here; actual ownership belongs to [resources]. */
    val clipLock get() = resources.clipboard

    /**
     * [epoch] [epoch] is the conversation's persistent generation (taken by the caller from host conversation storage) at creation/enqueue time, stored with the run ledger;
     * when the conversation is later deleted its generation bumps, and this run's finish write-back becomes expired and does not write it back.
     */
    @Synchronized
    fun tryStart(conversationId: String, goal: String, queueInConversation: Boolean = false,
        channelPeer: ChannelPeer? = null, channelMessageId: String? = null,
        followUp: QueuedFollowUp? = null, epoch: Long = 0,
        triggerWindowKey: String? = null, triggerCondition: String? = null): StartResult<R> {
        if (channelMessageId != null) {
            val source = channelPeer?.withoutReplyReference()
            if (store.all().any {
                it.channelMessageId == channelMessageId && it.channelPeer?.withoutReplyReference() == source
            }) return StartResult.DuplicateChannelMessage
        }
        if (followUp != null && store.all().any { it.followUpId == followUp.id }) {
            followUps.remove(followUp.id)
            return StartResult.DuplicateFollowUp
        }
        val workspace = resolveWorkspace(conversationId)
        val sameConversation = byConversation(conversationId) != null
        if (sameConversation && !queueInConversation) {
            // Send tap and task finish collided: put it back in the queue under the same lock, so the caller knows the next item is still queued
            followUp?.let { followUps.add(it) }
            return StartResult.AlreadyRunningInConversation
        }
        val sameWorkspaceActive = runs().any { workspaceOf(it) == workspace }
        val run = create(conversationId, goal)
        val record = StoredRun(RunId(keyOf(run)), conversationId, goal, RunPhase.Preparing,
            triggerWindowKey = triggerWindowKey, channelPeer = channelPeer, channelMessageId = channelMessageId,
            userText = triggerCondition, followUpId = followUp?.id, epoch = epoch)
        return if (!sameConversation && !sameWorkspaceActive && running.size < limit().max) {
            store.save(record)
            running += run
            StartResult.Started(run)
        } else {
            // The capacity queue also keeps the persistent queued item, removed only when truly markRunning; process death leaves no unrecoverable gap.
            store.save(record.copy(phase = RunPhase.Queued))
            queued += run
            StartResult.Queued(run, queued.size)
        }
    }

    @Synchronized fun runs(): List<R> = running + queued
    @Synchronized fun running(): List<R> = running.toList()
    @Synchronized fun queued(): List<R> = queued.toList()
    @Synchronized fun isQueued(run: R): Boolean = queued.any { it === run }
    @Synchronized fun byConversation(id: String): R? = runs().firstOrNull { conversationOf(it) == id }
    @Synchronized fun byKey(key: String): R? = runs().firstOrNull { keyOf(it) == key }

    /**
     * Tasks holding or waiting for a phone seat (excluding [ignore]); ones that only chat and never touched the phone do not count.
     * Lock order is TaskCenter -> [PhoneSeats]; the seat side never calls back here.
     */
    @Synchronized fun phoneUsers(ignore: R? = null): List<R> {
        val keys = seats.holders().toSet() + seats.waiting()
        return runs().filter { it !== ignore && keyOf(it) in keys }
    }

    /**
     * Task [owner] wants to open [pkg] on its own screen: take it and return true when nobody holds it, it holds it itself, or the holding task no longer uses it ([stillUsed] false,
     * e.g. the app closed itself); otherwise another task is using it and returns false. Check and take share one lock, so of two tasks opening the same app at once only one succeeds.
     */
    @Synchronized
    fun reserve(pkg: String, owner: String, stillUsed: () -> Boolean): Boolean =
        resources.reserveApp(pkg, owner, { byKey(it) != null }, stillUsed)

    /** Whether task [owner] can now take [pkg] (check only, same rules as [reserve]). */
    @Synchronized
    fun appFree(pkg: String, owner: String, stillUsed: () -> Boolean): Boolean =
        resources.appFree(pkg, owner, { byKey(it) != null }, stillUsed)

    /**
     * Task [owner] waits for another task to release [pkg], at most [timeoutMs] (see [ResourceScheduler.awaitApp]: mutually waiting tasks do not wait).
     * Suspends waiting without holding this lock; whether it is still running is judged by the task list at the moment waiting began.
     */
    suspend fun awaitApp(pkg: String, owner: String, timeoutMs: Long, free: suspend () -> Boolean): AppWait {
        val active = synchronized(this) { runs().map(keyOf).toSet() }
        return resources.awaitApp(pkg, owner, timeoutMs, { it in active }, free)
    }

    /** Still queued: leave the queue and return true (the caller records it as cancelled); already running returns false, and the task cancels itself. */
    @Synchronized
    fun cancelIfQueued(run: R): Boolean {
        if (queued.none { it === run }) return false
        val record = store.get(RunId(keyOf(run)))
        record?.let { store.save(it.copy(phase = RunPhase.Ended)) }
        record?.followUpId?.let(followUps::remove)
        pausedQueued.removeAll { it === run }
        return queued.removeAll { it === run }
    }

    /** Task ended (or cancelled while queued); returns the tasks released from the queue by this and due to start. */
    @Synchronized
    fun onEnded(run: R): List<R> {
        if (queued.removeAll { it === run }) {
            pausedQueued.removeAll { it === run }
            return emptyList()
        }
        running.removeAll { it === run }
        resources.releaseOwner(keyOf(run))
        seats.release(keyOf(run))
        return releaseReadyQueued()
    }

    /**
     * IMP-169: release claimable capacity-queued runs into running while
     * room remains, skipping runs the user paused (they keep their place)
     * and runs blocked by conversation/workspace. Returns the released
     * runs; the caller starts them. [onEnded] funnels through here.
     */
    @Synchronized
    fun releaseReadyQueued(): List<R> {
        val started = mutableListOf<R>()
        while (queued.isNotEmpty() && running.size < limit().max) {
            val index = queued.indexOfFirst { candidate ->
                val conv = conversationOf(candidate)
                val ws = workspaceOf(candidate)
                pausedQueued.none { it === candidate } &&
                    running.none { conversationOf(it) == conv || workspaceOf(it) == ws } &&
                    queued.takeWhile { it !== candidate }.none {
                        conversationOf(it) == conv || workspaceOf(it) == ws
                    }
            }
            if (index < 0) break
            val next = queued.removeAt(index)
            running += next
            store.get(RunId(keyOf(next)))?.let { store.save(it.copy(phase = RunPhase.Preparing)) }
            started += next
        }
        return started
    }

    @Synchronized fun markRunning(run: R) {
        val record = store.get(RunId(keyOf(run)))
        record?.let { store.save(it.copy(phase = RunPhase.Running, roundInProgress = true)) }
        // Only at this step does the queued item's persistent lifecycle end; a crash before this is deduped and reported interrupted by the run ledger.
        record?.followUpId?.let(followUps::remove)
    }

    /** The detailed record is already opened: the ledger stores only its id, readable after a process restart to generate the account from events. */
    @Synchronized fun markRecord(run: R, recordId: String) {
        store.get(RunId(keyOf(run)))?.let { store.save(it.copy(recordId = recordId)) }
    }

    @Synchronized fun markResult(run: R, reply: String?, deliveryId: String? = null, successful: Boolean? = null) {
        store.get(RunId(keyOf(run)))?.let { store.save(it.copy(phase = RunPhase.Aftercare, reply = reply,
            deliveryId = deliveryId, runSucceeded = successful)) }
    }

    @Synchronized fun markDelivered(run: R) {
        store.get(RunId(keyOf(run)))?.let { store.save(it.copy(phase = RunPhase.Ended, roundInProgress = false)) }
    }

    /**
     * User words received at the finish boundary that can no longer be injected into the original Run: with no task in this conversation now, return true (the caller tries to start);
     * with one, write the persistent queue first - on success return false, on write failure also return true so the caller takes the concurrency-protected persistence-retry path.
     * Check and stay share one lock and cannot interleave with [onEnded].
     */
    @Synchronized fun deferOrStart(threadId: String, text: String, id: String, source: QueuedSource = QueuedSource.Fallback): Boolean {
        if (byConversation(threadId) == null) return true
        // On write failure, also hand to startFollowUp to retry; tryStart blocks concurrency under the same lock and never reports an unpersisted item as queued.
        return !followUps.add(QueuedFollowUp(id, threadId, text, System.currentTimeMillis(), source))
    }

    /** Before starting, confirm the queued item is persisted; an already-in-ledger claimed item need not be rewritten. */
    @Synchronized fun persistFollowUp(item: QueuedFollowUp): Boolean {
        if (store.all().any { it.followUpId == item.id }) {
            followUps.remove(item.id)
            return true
        }
        return followUps.containsId(item.id) || followUps.add(item)
    }

    /** This conversation's next item; takes only one, and only when its conversation has no task. */
    @Synchronized fun takeReady(conversationId: String? = null): List<QueuedFollowUp> {
        val started = store.all().mapNotNull { it.followUpId }.toSet()
        started.forEach(followUps::remove)
        return followUps.claimNext({ byConversation(it) == null }, conversationId) { it.id in started }
    }

    @Synchronized fun cancelFollowUp(id: String): Boolean = followUps.cancel(id) != null

    /**
     * IMP-169 queue manager: move one queued run one step within the
     * capacity queue (delta -1 = earlier). Running runs are never moved.
     * Returns false when the run is not queued or the move would leave
     * the queue bounds.
     */
    @Synchronized
    fun moveQueued(run: R, delta: Int): Boolean {
        if (delta == 0) return false
        val from = queued.indexOfFirst { it === run }
        if (from < 0) return false
        val to = from + delta
        if (to !in queued.indices) return false
        queued.removeAt(from)
        queued.add(to, run)
        return true
    }

    /** IMP-169 queue manager: move one queued run to the head of the capacity queue. */
    @Synchronized
    fun promoteQueued(run: R): Boolean {
        val from = queued.indexOfFirst { it === run }
        if (from <= 0) return false
        queued.removeAt(from)
        queued.add(0, run)
        return true
    }

    /**
     * IMP-169 queue manager: hold one capacity-queued run in place.
     * It keeps its queue position but [onEnded]/[releaseReadyQueued]
     * skip it until resumed. False when the run is not queued or already held.
     */
    @Synchronized
    fun pauseQueued(run: R): Boolean {
        if (queued.none { it === run } || pausedQueued.any { it === run }) return false
        pausedQueued += run
        return true
    }

    /** IMP-169 queue manager: release one capacity-queued run's hold. False when not queued or not held. */
    @Synchronized
    fun resumeQueued(run: R): Boolean {
        if (queued.none { it === run }) return false
        return pausedQueued.removeAll { it === run }
    }

    /** IMP-169 queue manager: whether [run] is a capacity-queued run the user has held back. */
    @Synchronized
    fun isPausedQueued(run: R): Boolean = pausedQueued.any { it === run }

    /**
     * IMP-169 queue manager: hold every capacity-queued run (in-memory
     * holds, like the capacity queue itself). Returns how many were newly held.
     */
    @Synchronized
    fun pauseAllQueued(): Int {
        var held = 0
        queued.forEach { run ->
            if (pausedQueued.none { it === run }) {
                pausedQueued += run
                held++
            }
        }
        return held
    }

    /** IMP-169 queue manager: release every capacity-queued hold. Returns how many were released. */
    @Synchronized
    fun resumeAllQueued(): Int {
        val released = pausedQueued.size
        pausedQueued.clear()
        return released
    }

    /** IMP-169 queue manager: whether any capacity-queued run is currently held. */
    @Synchronized
    fun hasPausedQueued(): Boolean = pausedQueued.isNotEmpty()
}

/** Legacy name from the migration period; existing callers and tests may still gradually move to TaskCenter. */
typealias TaskRegistry<R> = TaskCenter<R>
