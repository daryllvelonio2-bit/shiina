package com.example.shiina.core.run

import com.example.shiina.core.workspace.AtomicFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File

/** 文件账本里已结束记录默认保留的条数(运行、子任务账本共用)。P24/P28 (core; 宿主 picks the file). */
const val LEDGER_MAX_ENDED = 500

/**
 * 保留所有未结束的记录和最近 [maxEnded] 条已结束的记录。账本只增不减会让每次状态变化都重写越来越大的文件;
 * 已结束的按 [records] 的插入顺序留新删旧,刚保存的 [justSaved] 无论在哪个位置都保留,写盘和内存才不会分叉。
 */
internal fun <K, V> retainRecent(
    records: Map<K, V>,
    maxEnded: Int,
    justSaved: Collection<K>,
    isEnded: (V) -> Boolean,
): LinkedHashMap<K, V> {
    val ended = records.filterValues(isEnded).keys
    val excess = ended.size - maxEnded
    if (excess <= 0) return LinkedHashMap(records)
    val keep = justSaved.toHashSet()
    val dropped = ended.asSequence().filter { it !in keep }.take(excess).toHashSet()
    return LinkedHashMap<K, V>().apply {
        records.forEach { (id, value) -> if (id !in dropped) put(id, value) }
    }
}

/**
 * App 私有目录里的运行账本(纯 JVM):每次转阶段后原子替换,异常重启不会把半份 JSON 当成记录。
 * 先写盘再改内存,写失败时内存仍和盘上一致;读不出来时把原文件留成 `.corrupt-时间戳` 现场后当作空账本。
 * 终态(Ended/Interrupted)记录只留最近 [maxEnded] 条,未结束的一律保留——恢复善后还要靠它们认领过什么。
 * P24 (core; 宿主 picks the file and feeds it to TaskCenter(store = ...)).
 */
class FileRunStateStore(
    private val file: File,
    /** 终态记录最多保留的条数;未结束的记录一律保留。 */
    private val maxEnded: Int = LEDGER_MAX_ENDED,
) : RunStore {
    private val records = linkedMapOf<RunId, StoredRun>()

    init {
        require(maxEnded >= 0) { "maxEnded must not be negative" }
        if (file.isFile) runCatching {
            Json.parseToJsonElement(file.readText()).jsonArray.forEach { item ->
                val o = item.jsonObject
                val id = RunId(o.getValue("id").jsonPrimitive.content)
                records[id] = StoredRun(
                    id, o.getValue("threadId").jsonPrimitive.content, o.getValue("goal").jsonPrimitive.content,
                    phase(o.getValue("phase").jsonPrimitive.content, o),
                    o["reply"]?.jsonPrimitive?.contentOrNull, o["deliveryId"]?.jsonPrimitive?.contentOrNull,
                    o["roundInProgress"]?.jsonPrimitive?.content == "true",
                    o["triggerWindowKey"]?.jsonPrimitive?.contentOrNull,
                    // 布尔值不是字符串:用 content 不能用 contentOrNull(对布尔 primitive 返回 null,会把 false 读丢)
                    o["runSucceeded"]?.jsonPrimitive?.content?.toBooleanStrictOrNull(),
                    channelPeer(o),
                    o["channelMessageId"]?.jsonPrimitive?.contentOrNull,
                    o["userText"]?.jsonPrimitive?.contentOrNull,
                    o["followUpId"]?.jsonPrimitive?.contentOrNull,
                    o["recordId"]?.jsonPrimitive?.contentOrNull,
                    // 旧格式没有代次:按 0 读,和从没删过的对话一致(数字同理用 content,不用 contentOrNull)
                    o["epoch"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L,
                )
            }
        }.onFailure {
            AtomicFiles.quarantine(file, AtomicFiles.Quarantine.CopyCorrupt)
            records.clear()
        }
    }

    @Synchronized override fun save(record: StoredRun) {
        // 先写盘再改内存:写失败时内存仍和盘上一致
        // 新登记的定时运行在同一次写盘里替下同时段没开始过的记录(见 RunStore.save)
        val next = LinkedHashMap(records).apply { putTakingOver(record) }
        // 未结束的记录不能丢；终态只留最近的，账本才不会随使用无限增长
        val retained = retainRecent(next, maxEnded, listOf(record.id)) { it.phase.isTerminal() }
        file.parentFile?.mkdirs()
        val json = JsonArray(retained.values.map { r -> buildJsonObject {
            put("id", r.id.value); put("threadId", r.threadId); put("goal", r.goal)
            put("phase", code(r.phase))
            when (val p = r.phase) {
                is RunPhase.WaitingUser -> put("askId", p.askId)
                is RunPhase.Parked -> put("askId", p.askId)
                is RunPhase.Paused -> put("reason", p.reason)
                else -> Unit
            }
            put("reply", r.reply)
            put("deliveryId", r.deliveryId)
            put("roundInProgress", r.roundInProgress)
            put("triggerWindowKey", r.triggerWindowKey)
            put("runSucceeded", r.runSucceeded)
            r.channelPeer?.let { peer -> put("channelPeer", buildJsonObject {
                put("channelId", peer.channelId); put("peerId", peer.peerId); put("threadId", peer.threadId)
                peer.group?.let { put("group", it) }
                peer.replyReference?.let { put("replyReference", it) }
            }) }
            put("channelMessageId", r.channelMessageId)
            put("userText", r.userText)
            put("followUpId", r.followUpId)
            put("recordId", r.recordId)
            put("epoch", r.epoch)
        } }).toString()
        check(AtomicFiles.write(file, json, durable = true, move = AtomicFiles.Move.Rename)) { "run store rename failed" }
        // 盘上已经是裁剪后的账本，内存跟着换，get/all 才不会拿到盘上没有的记录
        records.clear()
        records.putAll(retained)
    }

    @Synchronized override fun get(id: RunId): StoredRun? = records[id]
    @Synchronized override fun all(): List<StoredRun> = records.values.toList()

    private fun channelPeer(o: JsonObject): ChannelPeer? {
        val peer = o["channelPeer"] as? JsonObject ?: return null
        return runCatching {
            ChannelPeer(peer.getValue("channelId").jsonPrimitive.content,
                peer.getValue("peerId").jsonPrimitive.content, peer.getValue("threadId").jsonPrimitive.content,
                peer["group"]?.jsonPrimitive?.contentOrNull, peer["replyReference"]?.jsonPrimitive?.contentOrNull)
        }.getOrNull()
    }

    private fun code(phase: RunPhase): String = when (phase) {
        RunPhase.Queued -> "queued"
        RunPhase.Preparing -> "preparing"
        RunPhase.Running -> "running"
        is RunPhase.WaitingUser -> "waiting_user"
        is RunPhase.Parked -> "parked"
        is RunPhase.Paused -> "paused"
        RunPhase.Finishing -> "finishing"
        RunPhase.Aftercare -> "aftercare"
        RunPhase.Ended -> "ended"
        RunPhase.Interrupted -> "interrupted"
    }

    private fun phase(code: String, o: JsonObject): RunPhase {
        val askId = o["askId"]?.jsonPrimitive?.contentOrNull
        return when (code) {
            "queued" -> RunPhase.Queued
            "preparing" -> RunPhase.Preparing
            "running" -> RunPhase.Running
            "waiting_user" -> RunPhase.WaitingUser(askId)
            "parked" -> RunPhase.Parked(askId.orEmpty())
            "paused" -> RunPhase.Paused(o["reason"]?.jsonPrimitive?.contentOrNull.orEmpty())
            "finishing" -> RunPhase.Finishing
            "aftercare" -> RunPhase.Aftercare
            "ended" -> RunPhase.Ended
            else -> RunPhase.Interrupted
        }
    }
}

private fun RunPhase.isTerminal(): Boolean = this == RunPhase.Ended || this == RunPhase.Interrupted
