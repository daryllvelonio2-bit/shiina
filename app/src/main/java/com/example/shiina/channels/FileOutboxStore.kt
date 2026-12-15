package com.example.shiina.channels

import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.DeliveryRecord
import com.example.shiina.core.run.DeliveryState
import com.example.shiina.core.workspace.AtomicFiles
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * P199 app-side: durable [com.example.shiina.core.run.OutboxStore] —
 * `filesDir/channels/outbox.json`, whole-file atomic rewrite (core
 * [AtomicFiles]). Delivery bodies (result texts, image names) persist so
 * a process death mid-send recovers as Uncertain/Failed honestly instead
 * of resending a duplicate (core `Outbox` never auto-retries Uncertain).
 */
class FileOutboxStore(private val file: File) : com.example.shiina.core.run.OutboxStore {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val serializer = ListSerializer(DeliveryRecord.serializer())

    private val lock = Any()
    private val records = LinkedHashMap<String, DeliveryRecord>()

    init {
        runCatching {
            if (file.isFile) {
                json.decodeFromString(serializer, file.readText()).forEach { records[it.delivery.id] = it }
            }
        }
        // Attempting at load = died mid-send: core Outbox treats it Uncertain.
    }

    override fun get(id: String): DeliveryRecord? = synchronized(lock) { records[id] }

    override fun save(record: DeliveryRecord) = synchronized(lock) {
        records[record.delivery.id] = record
        persistLocked()
    }

    override fun saveAll(records: List<DeliveryRecord>) {
        synchronized(lock) {
            records.forEach { this.records[it.delivery.id] = it }
            persistLocked()
        }
    }

    override fun all(): List<DeliveryRecord> = synchronized(lock) { records.values.toList() }

    private fun persistLocked() {
        runCatching {
            file.parentFile?.mkdirs()
            AtomicFiles.write(file, json.encodeToString(serializer, records.values.toList()), durable = true)
        }
    }
}
