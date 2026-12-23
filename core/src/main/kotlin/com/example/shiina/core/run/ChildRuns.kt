package com.example.shiina.core.run

import com.example.shiina.core.agent.AgentLoop
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.run.ResourceScope
import com.example.shiina.core.run.RunId
import com.example.shiina.core.run.RunInbox
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable enum class ChildPhase { Running, Completed, Failed, Interrupted, Unknown }

@Serializable data class ChildRecord(val id: String, val parentId: String, val phase: ChildPhase,
    val result: String? = null, val atMs: Long,
    /** The delegated question; one line on the UI says what this child task is doing. */
    val goal: String = "")

interface ChildRunStore {
    fun save(record: ChildRecord)
    fun get(id: String): ChildRecord?
    fun all(): List<ChildRecord>
}

class MemoryChildRunStore : ChildRunStore {
    private val records = linkedMapOf<String, ChildRecord>()
    @Synchronized override fun save(record: ChildRecord) { records[record.id] = record }
    @Synchronized override fun get(id: String) = records[id]
    @Synchronized override fun all() = records.values.toList()
}

/**
 * A child Run's own file ledger (pure JVM): on restart, in-progress child Runs become unknown; never automatically rerun or delivered to the user separately.
 * Write to disk first, then update memory; when a write fails, memory still matches disk; when unreadable, keep the original file as the scene and treat it as an empty ledger.
 * Ended entries keep only the most recent [maxEnded]; in-progress entries are always kept. P28 (core; the host picks the file).
 */
class FileChildRunStore(
    private val file: File,
    /** Maximum ended child Runs kept; in-progress ones are always kept. */
    private val maxEnded: Int = LEDGER_MAX_ENDED,
) : ChildRunStore {
    private val records = linkedMapOf<String, ChildRecord>()
    private val json = ShiinaJson.lenientKeys

    init {
        if (file.isFile) runCatching { json.decodeFromString<List<ChildRecord>>(file.readText()) }.onSuccess { loaded ->
            loaded.forEach { records[it.id] = if (it.phase == ChildPhase.Running) it.copy(phase = ChildPhase.Unknown) else it }
            if (loaded.any { it.phase == ChildPhase.Running }) persist()
        }.onFailure { AtomicFiles.quarantine(file, AtomicFiles.Quarantine.CopyCorrupt) }
    }

    @Synchronized override fun save(record: ChildRecord) {
        // Write to disk first, then update memory: when a write fails, memory still matches disk
        val next = LinkedHashMap(records).apply { put(record.id, record) }
        // In-progress entries must not be lost; ended ones keep only the most recent, so the ledger does not grow without bound as it is used
        val retained = retainRecent(next, maxEnded, listOf(record.id)) { it.phase != ChildPhase.Running }
        persist(retained.values.toList())
        records.clear()
        records.putAll(retained)
    }
    @Synchronized override fun get(id: String) = records[id]
    @Synchronized override fun all() = records.values.toList()

    private fun persist(all: List<ChildRecord> = records.values.toList()) {
        file.parentFile?.mkdirs()
        val ok = AtomicFiles.write(file, json.encodeToString(all), durable = true, move = AtomicFiles.Move.Rename)
        check(ok) { "child run store rename failed" }
    }
}

data class ChildResult(val id: RunId, val phase: ChildPhase, val text: String)

fun interface ChildRunHost { suspend fun spawn(spec: RunSpec, format: String?): ChildResult }

/** A child Run saves a conclusion preview before handing it to the parent Run; when the parent Run is gone, keep the Unknown record and do not rerun automatically.
 * IMP-158: cancelling the parent interrupts its children. [attachToParent]
 * registers a parent-cancellation hook (the app layer binds it to the
 * parent run's job/handle so [cancelAll] fires when the parent job is
 * cancelled); with no hook attached, callers invoke [cancelAll] from their
 * own parent-cancel path. Either way every live child of that parent is
 * cancelled and records Interrupted instead of outliving the parent. */
class ChildAgentRunner(
    private val create: (RunSpec, ResourceScope) -> AgentLoop,
    private val store: ChildRunStore,
    private val ownerAlive: (RunId) -> Boolean = { true },
    private val clock: () -> Long = System::currentTimeMillis,
) : ChildRunHost {
    constructor(
        create: (RunSpec) -> AgentLoop,
        store: ChildRunStore,
        ownerAlive: (RunId) -> Boolean = { true },
        clock: () -> Long = System::currentTimeMillis,
    ) : this({ spec, _ -> create(spec) }, store, ownerAlive, clock)

    private val active = HashMap<RunId, MutableSet<AgentLoop>>()

    override suspend fun spawn(spec: RunSpec, format: String?): ChildResult {
        val resources = ResourceScope()
        try {
            return runChild(spec, format, resources)
        } finally {
            resources.close()
        }
    }

    private suspend fun runChild(spec: RunSpec, format: String?, resources: ResourceScope): ChildResult {
        require(spec.parent != null && spec.provenance.origin == com.example.shiina.core.run.RunOrigin.Child)
        val parent = spec.parent
        val agent = create(spec, resources)
        val goal = spec.goal.take(200)
        synchronized(active) { active.getOrPut(parent) { mutableSetOf() } += agent }
        try {
            store.save(ChildRecord(spec.id.value, parent.value, ChildPhase.Running, atMs = clock(), goal = goal))
            val end = agent.run(spec, RunInbox())
            val raw = when (end) {
                is TaskState.Succeeded -> end.answer
                is TaskState.Failed -> end.reason
                TaskState.Cancelled -> INTERRUPTED
                else -> "no result"
            }
            // A failure must not be recorded as completion: spawn_agent's ok is judged on Completed, and Failed was previously written as Completed,
            // so the parent model would summarize a failed child task as a successful result.
            val phase = when (end) {
                is TaskState.Failed -> ChildPhase.Failed
                TaskState.Cancelled -> ChildPhase.Interrupted
                else -> ChildPhase.Completed
            }
            val checked = if (format == "json" && runCatching { Json.parseToJsonElement(raw) }.isFailure)
                "$raw\n(the child run's JSON did not pass validation; the original text is kept)" else raw
            // Only truncate the on-disk preview; the original handed back to the parent Run is truncated by spawn_agent to this request's allowance and its original length is reported.
            val preview = checked.take(MAX_RESULT_CHARS)
            store.save(ChildRecord(spec.id.value, parent.value, phase, preview, clock(), goal = goal))
            if (!ownerAlive(parent)) {
                store.save(ChildRecord(spec.id.value, parent.value, ChildPhase.Unknown, preview, clock(), goal = goal))
                return ChildResult(spec.id, ChildPhase.Unknown, checked)
            }
            return ChildResult(spec.id, phase, checked)
        } catch (e: CancellationException) {
            withContext(NonCancellable) { store.save(ChildRecord(spec.id.value, parent.value, ChildPhase.Interrupted, INTERRUPTED, clock(), goal = goal)) }
            throw e
        } finally {
            synchronized(active) { active[parent]?.remove(agent); if (active[parent]?.isEmpty() == true) active.remove(parent) }
        }
    }

    /** Cancel every live child of [parent]; each records Interrupted under NonCancellable. */
    fun cancelAll(parent: RunId) { synchronized(active) { active[parent]?.toList() }.orEmpty().forEach(AgentLoop::cancel) }

    /** IMP-158 wiring: fire [cancelAll] when the parent run's job is cancelled, so children
     * are interrupted on parent cancellation without the caller remembering a manual call site.
     * The app layer supplies its parent job (or handle phase) here — see ChatLoopRunner.stop(). */
    fun attachToParent(parent: RunId, parentJob: kotlinx.coroutines.Job?) {
        if (parentJob == null) return
        parentJob.invokeOnCompletion { cause ->
            if (cause is CancellationException) cancelAll(parent)
        }
    }

    companion object {
        /** Cap on a child task record's on-disk preview, not on the result handed back to the parent task. */
        const val MAX_RESULT_CHARS = 4000
        private const val INTERRUPTED = "interrupted"
    }
}
