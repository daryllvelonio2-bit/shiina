package com.example.shiina.channels

import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.DeliveryRecord
import com.example.shiina.core.run.DeliveryState
import com.example.shiina.core.run.LEDGER_MAX_ENDED
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * P199 app-side: durable [com.example.shiina.core.run.OutboxStore] —
 * `filesDir/channels/outbox.json`, whole-file atomic rewrite (core
 * [AtomicFiles]). Delivery bodies (result texts, image names) persist so
 * a process death mid-send recovers as Uncertain/Failed honestly instead
 * of resending a duplicate (core `Outbox` never auto-retries Uncertain).
 *
 * Core `Delivery`/`DeliveryRecord` carry no serializer, so persistence
 * goes through the DTOs below (app-side only; core untouched).
 *
 * Retention (Shiina FileOutboxStore parity): Pending/Attempting records
 * are never dropped; ended ones (Delivered/Failed/Uncertain) keep only
 * the most recent [LEDGER_MAX_ENDED], just-saved ids always kept, so
 * the file does not grow without bound. Core's retainRecent is
 * `internal` to :core, hence the identical local helper below.
 */
class FileOutboxStore(private val file: File) : com.example.shiina.core.run.OutboxStore {

    @Serializable
    private data class PeerDto(
        val channelId: String, val peerId: String, val threadId: String,
        val group: String? = null, val replyReference: String? = null,
    )

    @Serializable
    private data class DeliveryDto(
        val kind: String,
        val id: String,
        val threadId: String,
        val askId: String? = null,
        val askKind: String? = null,
        /** IMP-182: persisted delivery restores the taskWide button offer. */
        val taskWide: Boolean = false,
        val text: String? = null,
        val restored: Boolean = false,
        val title: String? = null,
        val uri: String? = null,
        val name: String? = null,
        val size: Long = 0L,
        val sha256: String? = null,
    )

    @Serializable
    private data class RecordDto(val peer: PeerDto, val delivery: DeliveryDto, val state: String)

    private val json = ShiinaJson.lenientKeysEncodeDefaults
    private val serializer = kotlinx.serialization.builtins.ListSerializer(RecordDto.serializer())

    private val lock = Any()
    private val records = LinkedHashMap<String, DeliveryRecord>()

    init {
        runCatching {
            if (file.isFile) {
                json.decodeFromString(serializer, file.readText()).forEach { dto ->
                    val record = dto.toRecord() ?: return@forEach
                    records[record.delivery.id] = record
                }
            }
        }
        // Attempting at load = died mid-send: core Outbox treats it Uncertain.
    }

    override fun get(id: String): DeliveryRecord? = synchronized(lock) { records[id] }

    override fun save(record: DeliveryRecord) = synchronized(lock) {
        val merged = LinkedHashMap(this.records).apply { put(record.delivery.id, record) }
        val retained = retainRecent(merged, LEDGER_MAX_ENDED, listOf(record.delivery.id)) {
            it.state != DeliveryState.Pending && it.state != DeliveryState.Attempting
        }
        this.records.clear()
        this.records.putAll(retained)
        persistLocked()
    }

    override fun saveAll(records: List<DeliveryRecord>) {
        synchronized(lock) {
            val merged = LinkedHashMap(this.records)
            records.forEach { merged[it.delivery.id] = it }
            val retained = retainRecent(merged, LEDGER_MAX_ENDED, records.map { it.delivery.id }) {
                it.state != DeliveryState.Pending && it.state != DeliveryState.Attempting
            }
            this.records.clear()
            this.records.putAll(retained)
            persistLocked()
        }
    }

    /**
     * Core retainRecent, mirrored (core's is internal to :core): keep
     * every non-ended record plus the most recent [maxEnded] ended
     * ones in insertion order; [justSaved] ids are kept regardless, so
     * memory and disk never diverge.
     */
    private fun <K, V> retainRecent(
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

    override fun all(): List<DeliveryRecord> = synchronized(lock) { records.values.toList() }

    private fun persistLocked() {
        runCatching {
            file.parentFile?.mkdirs()
            AtomicFiles.write(file, json.encodeToString(serializer, records.values.map { it.toDto() }), durable = true)
        }
    }

    private fun DeliveryRecord.toDto(): RecordDto {
        val peerDto = PeerDto(peer.channelId, peer.peerId, peer.threadId, peer.group, peer.replyReference)
        val deliveryDto = when (val d = delivery) {
            is Delivery.Ask -> DeliveryDto("ask", d.id, d.threadId, askId = d.askId, askKind = d.kind.name, text = d.text, taskWide = d.taskWide)
            is Delivery.Result -> DeliveryDto("result", d.id, d.threadId, text = d.text, restored = d.restored, title = d.title)
            is Delivery.Image -> DeliveryDto("image", d.id, d.threadId, uri = d.uri, name = d.name, size = d.size, sha256 = d.sha256)
            is Delivery.Progress -> DeliveryDto("progress", d.id, d.threadId, text = d.text)
            is Delivery.Notice -> DeliveryDto("notice", d.id, d.threadId, text = d.text)
        }
        return RecordDto(peerDto, deliveryDto, state.name)
    }

    private fun RecordDto.toRecord(): DeliveryRecord? {
        val peer = ChannelPeer(peer.channelId, peer.peerId, peer.threadId, peer.group, peer.replyReference)
        val delivery: Delivery = when (delivery.kind) {
            "ask" -> Delivery.Ask(
                id = delivery.id,
                threadId = delivery.threadId,
                askId = delivery.askId.orEmpty(),
                kind = runCatching { Delivery.Ask.Kind.valueOf(delivery.askKind.orEmpty()) }.getOrDefault(Delivery.Ask.Kind.Input),
                text = delivery.text.orEmpty(),
                taskWide = delivery.taskWide,
            )
            "result" -> Delivery.Result(
                id = delivery.id, threadId = delivery.threadId,
                text = delivery.text.orEmpty(),
                restored = delivery.restored,
                title = delivery.title ?: "Task result",
            )
            "image" -> Delivery.Image(
                id = delivery.id, threadId = delivery.threadId,
                uri = delivery.uri.orEmpty(), name = delivery.name.orEmpty(),
                size = delivery.size, sha256 = delivery.sha256,
            )
            "progress" -> Delivery.Progress(delivery.id, delivery.threadId, delivery.text.orEmpty())
            "notice" -> Delivery.Notice(delivery.id, delivery.threadId, delivery.text.orEmpty())
            else -> return null
        }
        val deliveryState = runCatching { DeliveryState.valueOf(this.state) }.getOrDefault(DeliveryState.Uncertain)
        return DeliveryRecord(peer, delivery, deliveryState)
    }
}
