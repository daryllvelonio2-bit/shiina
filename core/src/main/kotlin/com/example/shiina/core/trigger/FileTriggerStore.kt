package com.example.shiina.core.trigger

import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * [TriggerStore]'s on-disk implementation (pure JVM): all state transitions delegate to [MemoryTriggerStore]; after every change the whole
 * [TriggerSnapshot] is atomically written back to [file] (temp file + fsync + rename). When the file cannot be read, the original is moved aside to
 * `.corrupt-timestamp` for inspection and treated as an empty plan table, never overwriting a file the user may still want to see —
 * the same policy as [com.example.shiina.core.run.FileFollowUpQueueStore].
 *
 * Shiina's [TriggerDefinition] is already fully serializable (condition state, multiple clock times and channel origin all live in main fields),
 * so no "main file + extended state" two-file split is needed; the host's PlanStore already persists the same shape.
 * P30 (core; the host picks the file and the alarm/dispatch wiring).
 */
class FileTriggerStore(
    private val file: File,
    private val json: Json = ShiinaJson.lenientKeysEncodeDefaults,
) : TriggerStore {
    private val memory = MemoryTriggerStore(load())

    @Synchronized override fun upsert(trigger: TriggerDefinition) { memory.upsert(trigger); save() }
    override fun get(id: String): TriggerDefinition? = memory.get(id)
    override fun all(): List<TriggerDefinition> = memory.all()
    override fun windows(): List<TriggerWindow> = memory.windows()

    @Synchronized override fun claimDue(nowMs: Long, eligible: (TriggerDefinition) -> Boolean): List<TriggerWindow> {
        val claimed = memory.claimDue(nowMs, eligible)
        if (claimed.isNotEmpty()) save()
        return claimed
    }

    @Synchronized override fun claimNow(id: String, nowMs: Long): TriggerWindow? {
        val window = memory.claimNow(id, nowMs)
        if (window != null) save()
        return window
    }

    @Synchronized override fun mark(key: String, state: TriggerWindowState, reason: String?): Boolean {
        val marked = memory.mark(key, state, reason)
        if (marked) save()
        return marked
    }

    @Synchronized override fun retireDeliveredOneShots() { memory.retireDeliveredOneShots(); save() }

    @Synchronized override fun remove(id: String) { memory.remove(id); save() }

    /** Saves an edit and ends the old condition check's dispatch eligibility (see [MemoryTriggerStore.edit]); returns true once the change is on disk. */
    @Synchronized fun edit(trigger: TriggerDefinition, original: TriggerDefinition? = null): Boolean {
        val edited = memory.edit(trigger, original)
        if (edited) save()
        return edited
    }

    fun snapshot(): TriggerSnapshot = memory.snapshot()

    private fun load(): TriggerSnapshot {
        if (!file.isFile) return TriggerSnapshot(emptyList(), emptyList())
        return runCatching { json.decodeFromString<TriggerSnapshot>(file.readText()) }.getOrElse {
            runCatching { AtomicFiles.quarantine(file, AtomicFiles.Quarantine.RenameCorrupt) }
            TriggerSnapshot(emptyList(), emptyList())
        }
    }

    private fun save() {
        file.parentFile?.mkdirs()
        val text = json.encodeToString(memory.snapshot())
        if (!AtomicFiles.write(file, text, durable = true, move = AtomicFiles.Move.Rename)) {
            AtomicFiles.tempFor(file).delete()
            error("trigger store rename failed")
        }
    }
}
