package com.example.shiina.core.trigger

import com.example.shiina.core.workspace.AtomicFiles
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * [TriggerStore] 的落盘实现(纯 JVM):状态转换全部委托给 [MemoryTriggerStore],每次变更后把整个
 * [TriggerSnapshot] 原子写回 [file](临时文件 + 落盘 + 改名)。读不出来时把原文件挪到
 * `.corrupt-时间戳` 留现场,当作空计划表,不覆盖用户可能还想看的文件——和
 * [com.example.shiina.core.run.FileFollowUpQueueStore] 同一策略。
 *
 * Shiina 的 [TriggerDefinition] 本就完整可序列化(条件状态、多个钟点、渠道来历都在主字段里),
 * 所以不需要 Mika 那份「主文件 + 扩展状态」双文件拆分;宿主的 PlanStore 已按同一形状存取。
 * P30 (core; 宿主 picks the file and the alarm/dispatch wiring).
 */
class FileTriggerStore(
    private val file: File,
    private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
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

    /** 保存编辑并终止旧条件检查的派发资格(见 [MemoryTriggerStore.edit]);改动落盘后返回 true。 */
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
