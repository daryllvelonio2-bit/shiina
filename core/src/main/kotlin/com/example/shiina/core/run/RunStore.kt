package com.example.shiina.core.run

/** Minimal persisted run-state record. After an interruption, only notify and allow a rerun; never resume mid-screen. */
data class StoredRun(
    val id: RunId,
    val threadId: String,
    val goal: String,
    val phase: RunPhase,
    val reply: String? = null,
    val deliveryId: String? = null,
    val roundInProgress: Boolean = false,
    val triggerWindowKey: String? = null,
    val runSucceeded: Boolean? = null,
    /** Reply address and inbound id for non-local tasks; old records missing them still recover as local tasks by default. */
    val channelPeer: ChannelPeer? = null,
    val channelMessageId: String? = null,
    /** The user's original words for display in the conversation; a condition-check run's [goal] is the generated check target, and the user's own condition text is stored here. */
    val userText: String? = null,
    /** Persistent queue item id; on recovery it prevents an already-registered run from being queued and executed again. */
    val followUpId: String? = null,
    /** Detailed run record id; after a process interruption, read it only to generate the account, never to replay tool calls from it. */
    val recordId: String? = null,
    /**
     * This conversation's persistent generation (epoch) at run creation/enqueue time (see ConversationStore's epoch in the app module).
     * Deleting a conversation bumps the generation once; finish-time and recovery write-backs check it: a turn written by an expired run does not resurrect the deleted conversation.
     * Old records lack this field and count as 0 (a never-deleted conversation is also 0).
     */
    val epoch: Long = 0,
)

interface RunStore {
    /**
     * Store one record. Every implementation honors the "taking over" convention (written uniformly with [putTakingOver]): a newly registered scheduled run (its id is not yet in the ledger, carrying triggerWindowKey)
     * replaces, in the same write, the same-slot record that never started ([neverStartedScheduled]) - the handover record left before dispatch, or an old run queued before the restart.
     * Both land together: killed midway, the ledger holds either the old record (redispatched as queued on recovery) or the new run, never neither.
     */
    fun save(record: StoredRun)
    fun get(id: RunId): StoredRun?
    fun all(): List<StoredRun>

    /**
     * On process restart or task-service destruction, mark interruptions one by one; never silently rerun tool calls. [live] holds runs still running now and is left alone.
     * A scheduled run that never started executing ([neverStartedScheduled]) is likewise left alone: it has done nothing, so the schedule side redispatches it in its original slot or reports "failed to start".
     * Both moments (restart cleanup, task-service destruction) go through here; the rule is written in this one place.
     */
    fun interruptUnfinished(live: Set<RunId> = emptySet()): List<StoredRun> {
        val interrupted = all().filter {
            it.phase != RunPhase.Ended && it.phase != RunPhase.Interrupted && it.id !in live && !it.neverStartedScheduled
        }
        interrupted.forEach { save(it.copy(phase = RunPhase.Interrupted)) }
        return interrupted
    }
}

/**
 * This scheduled task was only queued once and never started executing, and the process was reclaimed or restarted before it began.
 * It has done nothing: on restart it does not count as "interrupted", gets no result-pending notice, and the schedule side redispatches it in its original slot.
 */
val StoredRun.neverStartedScheduled: Boolean
    get() = phase == RunPhase.Queued && triggerWindowKey != null

/**
 * [RunStore.save] The [RunStore.save] taking-over convention: when [record] is a newly registered scheduled run, first drop same-slot never-started records, then insert [record].
 * A replaced record has done nothing and has no reply, so keeping it would only occupy the ledger; drop it outright. Each implementation calls this within its own single write.
 */
fun MutableMap<RunId, StoredRun>.putTakingOver(record: StoredRun) {
    val key = record.triggerWindowKey
    if (key != null && record.id !in this) values.removeAll { it.triggerWindowKey == key && it.neverStartedScheduled }
    this[record.id] = record
}

class MemoryRunStore : RunStore {
    private val records = linkedMapOf<RunId, StoredRun>()
    @Synchronized override fun save(record: StoredRun) { records.putTakingOver(record) }
    @Synchronized override fun get(id: RunId): StoredRun? = records[id]
    @Synchronized override fun all(): List<StoredRun> = records.values.toList()
}
