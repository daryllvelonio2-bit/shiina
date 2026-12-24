package com.example.shiina.core.run

import com.example.shiina.core.workspace.AtomicFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File

/** Where a queued item comes from: the user explicitly chose "queue", or a steer missed the current task's finish and can only queue for the next one. */
enum class QueuedSource { Explicit, Fallback }

/**
 * What waits in this conversation for the next task to start: items the user chose to queue, or steers that missed the current task.
 * [claimed] is memory-only: the service has taken it and is registering the run; if the process is killed now, after restart it is still pending (rerun rather than lose it).
 * [paused] is the IMP-169 queue-manager hold: persisted, never claimed while set, and clearable by resume so the item keeps its place.
 */
data class QueuedFollowUp(
    val id: String,
    val conversationId: String,
    val text: String,
    val createdAt: Long = 0L,
    val source: QueuedSource = QueuedSource.Explicit,
    val claimed: Boolean = false,
    /** Queuing cannot change a task's identity; after recovery it still runs, replies, and applies its unlock policy via the original channel. */
    val provenance: RunProvenance = RunProvenance(),
    val channelPeer: ChannelPeer? = null,
    val channelMessageId: String? = null,
    /**
     * Persistent-worker next job (docs/design-worker-sessions.md): owned by the
     * worker router (ChatState.sendToWorker), never claimed by the TaskService
     * drain — that drain would run it as a plain one-shot service task with the
     * 5-turn window and a report turn in the worker conversation instead of the
     * worker's own direct-runner path. The worker queue passes
     * [FollowUpQueue.claimNext]'s includeWorkerOwned to claim these.
     */
    val workerOwned: Boolean = false,
    /** IMP-169: the user paused this one item; it stays queued but is never claimed until resumed. Persisted like the rest of the item. */
    val paused: Boolean = false,
)

/** How queued items are persisted; tests swap in an in-memory implementation. */
interface FollowUpQueueStore {
    fun load(): List<QueuedFollowUp>
    fun save(items: List<QueuedFollowUp>)

    /** IMP-169 global queue hold, persisted beside the items; false by default so old stores keep working. */
    fun loadPaused(): Boolean = false
    fun savePaused(paused: Boolean) {}
}

/** An in-memory-only queue, for tests. */
class MemoryFollowUpQueueStore(initial: List<QueuedFollowUp> = emptyList()) : FollowUpQueueStore {
    private var items = initial.toList()
    private var paused = false
    @Synchronized override fun load(): List<QueuedFollowUp> = items
    @Synchronized override fun save(items: List<QueuedFollowUp>) { this.items = items.toList() }
    @Synchronized override fun loadPaused(): Boolean = paused
    @Synchronized override fun savePaused(paused: Boolean) { this.paused = paused }
}

/**
 * Persistence of the queue ledger (pure JVM): on each add/remove, write a temp file, fsync, then atomically replace.
 * When unreadable, move the original file aside to `.corrupt-<timestamp>` as a kept scene and treat it as an empty queue, without overwriting a file the user may still want to see.
 * `claimed` is not persisted: if the process is killed after claiming but before registering the run, the entry is still pending after restart. P31 (core; host picks the file).
 * IMP-169: the per-item `paused` flag and the global queue hold ride along — `paused` in each item JSON, the global hold in a sibling sidecar file so old ledgers stay readable.
 */
class FileFollowUpQueueStore(private val file: File) : FollowUpQueueStore {
    @Synchronized override fun load(): List<QueuedFollowUp> {
        if (!file.isFile) return emptyList()
        return runCatching {
            Json.parseToJsonElement(file.readText()).jsonArray.mapNotNull { element ->
                val o = element as? JsonObject ?: return@mapNotNull null
                val id = o["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val conversationId = o["conversationId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val text = o["text"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                QueuedFollowUp(
                    id = id,
                    conversationId = conversationId,
                    text = text,
                    createdAt = o["createdAt"]?.jsonPrimitive?.longOrNull ?: 0L,
                    source = QueuedSource.entries.firstOrNull { it.name == o["source"]?.jsonPrimitive?.contentOrNull }
                        ?: QueuedSource.Explicit,
                    provenance = provenance(o),
                    channelPeer = channelPeer(o),
                    channelMessageId = o["channelMessageId"]?.jsonPrimitive?.contentOrNull,
                    workerOwned = o["workerOwned"]?.jsonPrimitive?.contentOrNull == "true",
                    paused = o["paused"]?.jsonPrimitive?.contentOrNull == "true",
                )
            }.distinctBy { it.id }
        }.getOrElse {
            // Keep the bad file; do not let the next write overwrite it; add a sequence number on a same-millisecond repeat
            runCatching { AtomicFiles.quarantine(file, AtomicFiles.Quarantine.RenameCorrupt) }
            emptyList()
        }
    }

    @Synchronized override fun save(items: List<QueuedFollowUp>) {
        file.parentFile?.mkdirs()
        val json = JsonArray(items.map { q ->
            buildJsonObject {
                put("id", q.id)
                put("conversationId", q.conversationId)
                put("text", q.text)
                put("createdAt", q.createdAt)
                put("source", q.source.name)
                put("provenance", buildJsonObject {
                    put("origin", q.provenance.origin.name)
                    put("attendance", q.provenance.attendance.name)
                })
                q.channelPeer?.let { peer -> put("channelPeer", buildJsonObject {
                    put("channelId", peer.channelId)
                    put("peerId", peer.peerId)
                    put("threadId", peer.threadId)
                    peer.group?.let { put("group", it) }
                    peer.replyReference?.let { put("replyReference", it) }
                }) }
                put("channelMessageId", q.channelMessageId)
                put("workerOwned", q.workerOwned)
                put("paused", q.paused)
            }
        }).toString()
        if (!AtomicFiles.write(file, json, durable = true, move = AtomicFiles.Move.Rename)) {
            AtomicFiles.tempFor(file).delete()
            error("follow-up queue rename failed")
        }
    }

    /** IMP-169 global hold sidecar (sibling of the ledger); unreadable or absent reads as not paused. */
    private fun pausedFile(): File = File(file.parentFile, file.name + ".paused")

    @Synchronized override fun loadPaused(): Boolean =
        runCatching { pausedFile().takeIf { it.isFile }?.readText()?.trim() == "true" }.getOrDefault(false)

    @Synchronized override fun savePaused(paused: Boolean) {
        val target = pausedFile()
        target.parentFile?.mkdirs()
        if (!AtomicFiles.write(target, paused.toString(), durable = true, move = AtomicFiles.Move.Rename)) {
            AtomicFiles.tempFor(target).delete()
            error("follow-up queue pause rename failed")
        }
    }

    private fun provenance(o: JsonObject): RunProvenance {
        val value = o["provenance"] as? JsonObject ?: return RunProvenance()
        return RunProvenance(
            origin = RunOrigin.entries.firstOrNull { it.name == value["origin"]?.jsonPrimitive?.contentOrNull }
                ?: RunOrigin.Ui,
            attendance = Attendance.entries.firstOrNull { it.name == value["attendance"]?.jsonPrimitive?.contentOrNull }
                ?: Attendance.Present,
        )
    }

    private fun channelPeer(o: JsonObject): ChannelPeer? {
        val peer = o["channelPeer"] as? JsonObject ?: return null
        return runCatching {
            ChannelPeer(
                peer.getValue("channelId").jsonPrimitive.content,
                peer.getValue("peerId").jsonPrimitive.content,
                peer.getValue("threadId").jsonPrimitive.content,
                peer["group"]?.jsonPrimitive?.contentOrNull,
                peer["replyReference"]?.jsonPrimitive?.contentOrNull,
            )
        }.getOrNull()
    }
}

/**
 * Persistent FIFO for the next task in the same conversation: explicitly queued items and steer fallbacks both live here.
 * The service claims one item per conversation at a time ([claimNext]); after claiming it registers the run, and [remove]s it only when execution truly starts.
 * `changes` is the UI's sole source (including claimed-but-not-removed items, which the UI hides by `claimed`).
 * IMP-169 pause: a per-item [QueuedFollowUp.paused] hold plus a queue-wide [pausedAll] hold; [claimNext] skips both, so pausing never loses or moves an item.
 */
class FollowUpQueue(private val store: FollowUpQueueStore = MemoryFollowUpQueueStore()) {
    private val _changes = MutableStateFlow(store.load())
    val changes: StateFlow<List<QueuedFollowUp>> = _changes.asStateFlow()

    /** IMP-169: the queue-wide hold; while true, [claimNext] claims nothing. Persisted in the store sidecar. */
    private val _pausedAll = MutableStateFlow(runCatching { store.loadPaused() }.getOrDefault(false))
    val pausedAll: StateFlow<Boolean> = _pausedAll.asStateFlow()

    /** Idempotent by id: enqueueing the same utterance again replaces it with a fresh unclaimed version (send racing finish). */
    @Synchronized
    fun add(item: QueuedFollowUp): Boolean {
        val current = _changes.value
        val next = if (current.any { it.id == item.id }) {
            current.map { if (it.id == item.id) item.copy(claimed = false) else it }
        } else current + item.copy(claimed = false)
        return publish(next)
    }

    /** User cancellation: an already-claimed (starting) item cannot be cancelled. */
    @Synchronized
    fun cancel(id: String): QueuedFollowUp? {
        val item = _changes.value.firstOrNull { it.id == id && !it.claimed } ?: return null
        return if (publish(_changes.value.filterNot { it.id == id })) item else null
    }

    /**
     * Claim the next item: only items in an idle conversation that are not yet claimed; with [onlyConversation], only that conversation is considered.
     * Without a conversation, at most one item per conversation is claimed (in queue order). Claiming is not persisted: death before registration retries, and after registration the run record's followUpId dedups.
     * IMP-169: while the queue is globally paused nothing is claimed, and a per-item paused item is skipped for the next claimable one in its conversation (a paused head no longer blocks the lane).
     */
    @Synchronized
    fun claimNext(isFree: (String) -> Boolean, onlyConversation: String? = null,
        includeWorkerOwned: Boolean = false,
        alreadyStarted: (QueuedFollowUp) -> Boolean = { false }): List<QueuedFollowUp> {
        if (_pausedAll.value) return emptyList()
        val picked = mutableListOf<QueuedFollowUp>()
        val conversations = mutableSetOf<String>()
        for (item in _changes.value) {
            if (item.claimed || item.paused || alreadyStarted(item)) continue
            // Worker-owned next jobs belong to the worker router's own queue
            // claim; the service drain (includeWorkerOwned=false) must skip them.
            if (item.workerOwned && !includeWorkerOwned) continue
            if (onlyConversation != null && item.conversationId != onlyConversation) continue
            if (!conversations.add(item.conversationId)) continue
            if (!isFree(item.conversationId)) { conversations.remove(item.conversationId); continue }
            picked += item
            if (onlyConversation != null) break
        }
        if (picked.isEmpty()) return emptyList()
        val ids = picked.map { it.id }.toSet()
        _changes.value = _changes.value.map { if (it.id in ids) it.copy(claimed = true) else it }
        return picked
    }

    /** The run has started executing, a registered run needs recovery dedup, or a capacity-queued item was cancelled: remove this item from the ledger and persist. */
    @Synchronized
    fun remove(id: String): Boolean {
        val current = _changes.value
        if (current.none { it.id == id }) return false
        return publish(current.filterNot { it.id == id })
    }

    /** The user paused all tasks: clear the whole queue and persist, so nothing starts itself after recovery. Returns the removed items. */
    @Synchronized
    fun clear(): List<QueuedFollowUp> {
        val current = _changes.value
        if (current.isEmpty() || !publish(emptyList())) return emptyList()
        return current
    }

    /**
     * IMP-169 queue manager: hold one unclaimed item in place (persisted).
     * False when the item is missing, already claimed, or already paused —
     * a claimed item is already starting and cannot be held back.
     */
    @Synchronized
    fun pauseItem(id: String): Boolean = setItemPaused(id, paused = true)

    /** IMP-169 queue manager: release one item's hold (persisted); it keeps its queue place. False when missing, claimed, or not paused. */
    @Synchronized
    fun resumeItem(id: String): Boolean = setItemPaused(id, paused = false)

    private fun setItemPaused(id: String, paused: Boolean): Boolean {
        val current = _changes.value
        val index = current.indexOfFirst { it.id == id }
        if (index < 0) return false
        val item = current[index]
        if (item.claimed || item.paused == paused) return false
        val next = current.toMutableList()
        next[index] = item.copy(paused = paused)
        return publish(next)
    }

    /**
     * IMP-169 queue manager: hold the whole queue (persisted sidecar).
     * Nothing is claimed while held; running work is untouched and every
     * item keeps its place. False when already paused or the write fails.
     */
    @Synchronized
    fun pauseAll(): Boolean = setPausedAll(paused = true)

    /** IMP-169 queue manager: release the queue-wide hold (persisted). False when not paused or the write fails. */
    @Synchronized
    fun resumeAll(): Boolean = setPausedAll(paused = false)

    private fun setPausedAll(paused: Boolean): Boolean {
        if (_pausedAll.value == paused) return false
        return runCatching {
            store.savePaused(paused)
            _pausedAll.value = paused
        }.isSuccess
    }

    @Synchronized
    fun dropConversation(conversationId: String) {
        val current = _changes.value
        if (current.none { it.conversationId == conversationId }) return
        publish(current.filterNot { it.conversationId == conversationId })
    }

    /** This conversation's queued items not yet claimed, in order. */
    @Synchronized
    fun pendingFor(conversationId: String): List<QueuedFollowUp> =
        _changes.value.filter { it.conversationId == conversationId && !it.claimed }

    /**
     * IMP-169 queue manager: move one unclaimed item within its own
     * conversation's pending order (delta -1 = earlier). FIFO across
     * conversations is untouched — claimNext still picks per-conversation
     * heads. Persisted like every other mutation; false when the item is
     * missing, claimed, or the move would leave its conversation.
     */
    @Synchronized
    fun move(id: String, delta: Int): Boolean {
        if (delta == 0) return false
        val current = _changes.value
        val from = current.indexOfFirst { it.id == id && !it.claimed }
        if (from < 0) return false
        val conversationId = current[from].conversationId
        val pending = current.withIndex()
            .filter { it.value.conversationId == conversationId && !it.value.claimed }
            .map { it.index }
        val position = pending.indexOf(from)
        val targetPosition = position + delta
        if (targetPosition !in pending.indices) return false
        val to = pending[targetPosition]
        val next = current.toMutableList()
        val item = next.removeAt(from)
        // Removing `from` shifts every later index down by one. Backward
        // (delta < 0): insert at the neighbour's original index lands
        // before it. Forward (delta > 0): insert at the neighbour's
        // original index lands after it in the shortened list. Either
        // way the item swaps exactly one pending neighbour.
        next.add(to, item)
        return publish(next)
    }

    /**
     * IMP-169 queue manager: promote one unclaimed item to the head of
     * its conversation's pending order (the next job to run there).
     * Persisted; false when missing/claimed or already at the head.
     */
    @Synchronized
    fun promote(id: String): Boolean {
        val current = _changes.value
        val from = current.indexOfFirst { it.id == id && !it.claimed }
        if (from < 0) return false
        val conversationId = current[from].conversationId
        val head = current.indexOfFirst { it.conversationId == conversationId && !it.claimed }
        if (head < 0 || head == from) return false
        val next = current.toMutableList()
        val item = next.removeAt(from)
        next.add(head, item)
        return publish(next)
    }

    @Synchronized
    fun containsId(id: String): Boolean = _changes.value.any { it.id == id }

    @Synchronized
    fun contains(conversationId: String): Boolean =
        _changes.value.any { it.conversationId == conversationId && !it.claimed }

    /** Persist first, then publish the in-memory state; when the write fails, the caller must not report this item as persistently queued. */
    private fun publish(items: List<QueuedFollowUp>): Boolean {
        val next = items.toList()
        return runCatching {
            store.save(next)
            _changes.value = next
        }.isSuccess
    }
}

/** The bookkeeping shape of an exported image (the host maps its own file type to this; core knows only name/size/hash). */
data class ExportedImage(val uri: String, val name: String, val size: Long, val sha256: String? = null)

/**
 * The result text and exported images each have a receipt; images with an unknown outcome are never resent during recovery.
 * Pure-core version: Shiina's wording goes through string resources; here fixed English explains the notification channel handed to the host;
 * the ids of failure/uncertain notices reuse Shiina's `failed:<result>` / `uncertain:<result>` numbering,
 * so cleanup ([RunRecovery]) recognizes already-notified results and does not resend.
 */
object ResultDelivery {
    private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "webp")

    suspend fun prepare(outbox: Outbox, channel: Channel, peer: ChannelPeer, result: Delivery.Result, files: List<ExportedImage>) {
        val images = if (!channel.supportsImages) emptyList() else files
            .filter { it.name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS }
            .distinctBy { it.uri }
            .mapIndexed { index, file ->
                Delivery.Image("${result.id}:image:$index", result.threadId, file.uri, file.name, file.size, file.sha256)
            }
        outbox.prepare(peer, listOf(result) + images)
    }

    suspend fun send(outbox: Outbox, channel: Channel, peer: ChannelPeer, result: Delivery.Result): DeliveryState {
        val saved = outbox.get(result.id)
        val text = saved?.delivery as? Delivery.Result ?: result
        val images = outbox.records().filter { it.peer == peer && it.delivery is Delivery.Image &&
            it.delivery.id.startsWith("${result.id}:image:") }
            .sortedBy { it.delivery.id.substringAfterLast(':').toIntOrNull() ?: Int.MAX_VALUE }
        val states = (listOf(text) + images.map { it.delivery }).map { outbox.deliver(channel, peer, it).state }
        val state = when {
            states.any { it == DeliveryState.Uncertain || it == DeliveryState.Attempting } -> DeliveryState.Uncertain
            states.any { it == DeliveryState.Failed } -> DeliveryState.Failed
            states.all { it == DeliveryState.Delivered } -> DeliveryState.Delivered
            else -> DeliveryState.Pending
        }
        if (state != DeliveryState.Delivered) {
            val failed = state == DeliveryState.Failed
            val notice = if (failed) RunRecovery.failedNotice(result.id) else RunRecovery.uncertainNotice(result.id)
            // The text was sent first and already arrived: do not call the whole result "delivery failed"; say honestly how many images did not go out
            val failedImages = states.drop(1).count { it == DeliveryState.Failed }
            val textDelivered = states.first() == DeliveryState.Delivered
            val message = when {
                failed && textDelivered && failedImages == 1 ->
                    "The last task's text result was delivered, but 1 image couldn't be sent. Check the chat."
                failed && textDelivered && failedImages > 1 ->
                    "The last task's text result was delivered, but $failedImages images couldn't be sent. Check the chat."
                failed -> "The last task finished, but its result notification failed. Check the chat."
                else -> "The last result may already have been delivered. Check the chat first to avoid doing it twice."
            }
            outbox.deliver(channel, peer, Delivery.Notice(notice, peer.threadId, message))
        }
        return state
    }
}
