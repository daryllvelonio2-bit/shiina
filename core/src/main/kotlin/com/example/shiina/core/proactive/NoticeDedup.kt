package com.example.shiina.core.proactive

import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Dedup: each notification key remembers the post times seen and the newest message time seen, keeping [capacity] keys by least-recent use.
 * Ordinary notifications are judged by (key, post time); conversation-style notifications only count as new when they carry a newer message than the last seen one.
 * Only times are remembered, not notification content; keys are not stored as-is either: a key carries the posting app's own tag (which may contain conversation identifiers),
 * so both in memory and in [encode] output there is only the first [ID_HEX] hex digits of the key's SHA-256 ([idOf]); the persisted form cannot be reversed to the original key.
 *
 * Message times are filled in by the posting app and cannot be fully trusted ([trusted]): judging by time alone, a time filled in the future would be recorded as-is as the watermark, after which genuinely new messages would always look "older";
 * times all filled as 0, or several squeezed into the same millisecond, would likewise never count later ones as new. So untrusted times do not enter the watermark, and when the previous content is available for comparison, content is compared:
 * whether this round's messages contain any not seen last time. Each message's fingerprint lives only in memory (not persisted: the persisted form holds only times by design),
 * so after a process restart the first round has nothing to compare and must rely on time alone -- and if that time is untrusted too, it counts as already seen.
 */
class NoticeDedup(private val capacity: Int = DEFAULT_CAPACITY) {
    /** [sigs] is the fingerprint of each of the messages seen last time (memory only; not present after decode). */
    private data class Seen(val postedAtMs: Long, val lastMessageAtMs: Long, val sigs: Set<Long>? = null)

    /** The messages in an accepted notification that were first seen this time (oldest to newest); empty for non-conversation-style ones. */
    class Admitted(val newMessages: List<NoticeMessage>)

    private val seen = object : LinkedHashMap<String, Seen>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Seen>) = size > capacity
    }

    /** Whether [record] has new content; if so, records it and returns true. */
    fun accept(record: NoticeRecord): Boolean = admit(record) != null

    /** If [record] has new content, records it and says which messages in it were first seen this time; null when there is no new content. */
    @Synchronized fun admit(record: NoticeRecord): Admitted? {
        val id = idOf(record.key)
        val before = seen[id]
        if (!record.conversation || record.messages.isEmpty()) {
            val fresh = before == null || record.postedAtMs != before.postedAtMs
            // Keep the previous message fingerprints: this round simply carried no messages (or all empty), and the next round needs something to compare against.
            if (fresh) seen[id] = Seen(record.postedAtMs, before?.lastMessageAtMs ?: Long.MIN_VALUE, before?.sigs)
            return if (fresh) Admitted(emptyList()) else null
        }
        // The remembered watermark is later than this notification's post time: impossible, treat as absent.
        val mark = before?.lastMessageAtMs?.takeIf { trusted(it, record.postedAtMs) || it < 1 } ?: Long.MIN_VALUE
        val sigs = record.messages.map(::fingerprint)
        val known = before?.sigs
        val new = when {
            before == null -> record.messages
            // Previous content is available for comparison: messages in this round not seen last time (the app merely evicting the oldest entries, or wrong times, cannot cause a miscount).
            known != null -> record.messages.filterIndexed { i, _ -> sigs[i] !in known }
            // First round after a restart: only time is available, and only trusted times count.
            else -> record.messages.filter { trusted(it.atMs, record.postedAtMs) && it.atMs > mark }
        }
        val newest = record.messages.filter { trusted(it.atMs, record.postedAtMs) }.maxOfOrNull { it.atMs }
        val fresh = before == null || new.isNotEmpty()
        // Record this round's content even when not new: the next round needs it for comparison.
        seen[id] = Seen(if (fresh) record.postedAtMs else before!!.postedAtMs, maxOf(newest ?: Long.MIN_VALUE, mark), sigs.toSet())
        return if (fresh) Admitted(new) else null
    }

    @Synchronized fun clear() = seen.clear()

    @Synchronized fun size(): Int = seen.size

    /** `{"v":2,"seen":[[key id, post time, newest message time], ...]}`, oldest to newest. */
    @Synchronized fun encode(): String = JsonObject(mapOf(
        "v" to JsonPrimitive(FORMAT),
        "seen" to JsonArray(seen.map { (id, v) ->
            JsonArray(listOf(JsonPrimitive(id), JsonPrimitive(v.postedAtMs), JsonPrimitive(v.lastMessageAtMs)))
        }),
    )).toString()

    companion object {
        const val DEFAULT_CAPACITY = 500
        /** Version of the stored format; other versions are read as empty. */
        const val FORMAT = 2
        const val ID_HEX = 16
        private const val HEX = "0123456789abcdef"

        /** A notification key's id: the first [ID_HEX] lowercase hex digits of its UTF-8 SHA-256. Hand-written hex; HexFormat is Android 34+ only. */
        fun idOf(key: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            return buildString(ID_HEX) {
                for (i in 0 until ID_HEX / 2) {
                    val b = digest[i].toInt() and 0xff
                    append(HEX[b ushr 4]); append(HEX[b and 0x0f])
                }
            }
        }

        private fun isId(s: String) = s.length == ID_HEX && s.all { it in HEX }

        /** How much later than the notification's post time a message time may be and still be trusted: the messaging server's clock running slightly ahead of the phone is common. */
        const val CLOCK_SKEW_MS = 2 * 60_000L

        /**
         * Whether a message's own time ([atMs], filled in by the posting app) can be trusted: it must be between 1 and the system-recorded post time ([postedAtMs]),
         * a little later ([CLOCK_SKEW_MS]) also counts. Unfilled, filled as 0, or far later than the notification's post time (mistaken, or deliberately future-dated) are all untrusted.
         * The notification journal also uses this rule to timestamp entries.
         */
        fun trusted(atMs: Long, postedAtMs: Long): Boolean = atMs in 1..postedAtMs + CLOCK_SKEW_MS

        /** One message's fingerprint (who said it, what was said, when): the first 8 bytes of its SHA-256. Only used in memory to compare "seen last time or not". */
        private fun fingerprint(m: NoticeMessage): Long {
            val d = MessageDigest.getInstance("SHA-256").digest((m.sender.orEmpty() + "\u0000" + m.text + "\u0000" + m.atMs).toByteArray(Charsets.UTF_8))
            var out = 0L
            for (i in 0 until 8) out = (out shl 8) or (d[i].toLong() and 0xff)
            return out
        }

        /** Reads back [encode]'s output; unreadable input (corruption, another format version, an id that does not look like an id) is treated as empty. */
        fun decode(text: String?, capacity: Int = DEFAULT_CAPACITY): NoticeDedup {
            val d = NoticeDedup(capacity)
            if (text.isNullOrBlank()) return d
            runCatching {
                val o = Json.parseToJsonElement(text).jsonObject
                require(o.getValue("v").jsonPrimitive.int == FORMAT)
                val entries = o.getValue("seen").jsonArray.map { e ->
                    val a = e.jsonArray
                    val id = a[0].jsonPrimitive.content
                    require(a[0].jsonPrimitive.isString && isId(id))
                    id to Seen(a[1].jsonPrimitive.long, a[2].jsonPrimitive.long)
                }
                entries.forEach { (k, v) -> d.seen[k] = v }
            }.onFailure { d.seen.clear() }
            return d
        }
    }
}
