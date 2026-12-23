package com.example.shiina.channels

import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * P199 app-side: one channel's inbound journal — pending messages that
 * were received but not yet acknowledged by the gateway sink, plus the
 * seen-message set for dedup (Shiina per-channel stores, one shared shape).
 *
 * File: `filesDir/channels/<channelId>-inbox.json`. Whole-file atomic
 * rewrite on every change (inbound volume is low). A corrupt file reads
 * as empty-but-unreadable ([readable] = false): channels must not treat
 * that as "nothing seen" and replay the vendor history over old tasks.
 *
 * Source images: image-bearing journal records keep their saved files'
 * paths (workspace-relative) so a quoted-reply later can re-attach them
 * without re-downloading (Telegram/WeChat quote resolution).
 */
class ChannelJournalStore(private val file: File) {

    private val json = ShiinaJson.lenientKeysEncodeDefaults
    private val serializer = ListSerializer(PendingChannelMessage.serializer())

    @Volatile var readable: Boolean = true
        private set

    private val lock = Any()
    private val pending = LinkedHashMap<String, PendingChannelMessage>()
    private val seen = LinkedHashSet<String>()
    private val sourceImagesByMessage = HashMap<String, List<String>>()

    init { load() }

    fun hasMessage(messageId: String): Boolean = synchronized(lock) {
        messageId in seen || messageId in pending
    }

    fun pending(): List<PendingChannelMessage> = synchronized(lock) { pending.values.toList() }

    fun sourceImages(messageId: String): List<String> =
        synchronized(lock) { sourceImagesByMessage[messageId].orEmpty() }

    /**
     * Journals [message] (idempotent by messageId) and returns the stored
     * record, or null when the account changed under us ([expected] stale)
     * — the caller then stops this poll round without advancing cursors.
     */
    @Synchronized
    fun journal(
        message: PendingChannelMessage,
        sourceImages: List<String> = emptyList(),
    ): PendingChannelMessage? {
        synchronized(lock) {
            if (message.messageId in pending) return pending.getValue(message.messageId)
            // Already seen + acked in this process (Shiina acknowledgedMessages): never re-pend it.
            if (message.messageId in seen) return null
            pending[message.messageId] = message
            seen += message.messageId
            if (sourceImages.isNotEmpty()) sourceImagesByMessage[message.messageId] = sourceImages
            persistLocked()
            return message
        }
    }

    @Synchronized
    fun acknowledge(messageId: String, alsoHandled: List<String> = emptyList()) {
        synchronized(lock) {
            pending.remove(messageId)
            seen += messageId
            alsoHandled.forEach { pending.remove(it); seen += it }
            persistLocked()
        }
    }

    /** Unbind: drop pending + seen + source images in memory and on disk (deleting the file alone resurrects them from memory). */
    @Synchronized
    fun dropAll() {
        synchronized(lock) {
            pending.clear()
            seen.clear()
            sourceImagesByMessage.clear()
            persistLocked()
        }
    }

    /** Drops pending records for peers the channel no longer accepts. */
    @Synchronized
    fun dropUnaccepted(accepts: (ChannelPeer) -> Boolean) {
        synchronized(lock) {
            val gone = pending.values.filter { !accepts(it.peer) }.map { it.messageId }
            gone.forEach { pending.remove(it) }
            if (gone.isNotEmpty()) persistLocked()
        }
    }

    private fun load() {
        runCatching {
            if (!file.isFile) return
            val list = json.decodeFromString(serializer, file.readText())
            synchronized(lock) {
                list.forEach {
                    pending[it.messageId] = it
                    seen += it.messageId
                }
            }
        }.onFailure { readable = false }
    }

    private fun persistLocked() {
        runCatching {
            file.parentFile?.mkdirs()
            AtomicFiles.write(file, json.encodeToString(serializer, pending.values.toList()), durable = true)
        }
    }

    companion object {
        fun fileIn(filesDir: File, channelId: String): File =
            File(File(filesDir, "channels"), "$channelId-inbox.json")
    }
}
