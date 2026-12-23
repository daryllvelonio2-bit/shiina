package com.example.shiina.core.chat

import com.example.shiina.core.agent.Turn
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * One stored conversation: the drawer's row (id, title, createdAt, updatedAt,
 * archived, pinned) plus every turn it holds. Turn payloads are stored whole —
 * the desk loop re-reads them on the next turn — so nothing is lost by
 * persisting the core [Turn] type directly.
 */
@Serializable
data class ConversationRecord(
    val id: String,
    val title: String = "",
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val archived: Boolean = false,
    val pinned: Boolean = false,
    val turns: List<Turn> = emptyList(),
)

/** Everything the conversation file holds: the drawer index plus the conversation that was open last. */
@Serializable
data class ConversationFile(
    val lastOpenedId: String? = null,
    val conversations: List<ConversationRecord> = emptyList(),
)

/**
 * The conversation file's JSON half, Android-free and JVM-testable (the file
 * half is `ConversationStore` in :app). Unknown keys are ignored so a newer
 * build's file still opens in an older one; anything unreadable decodes to
 * null and the caller starts from an empty store instead of inventing rows.
 */
object ConversationCodec {
    private val json = ShiinaJson.lenientKeysEncodeDefaults
    private val turnsSerializer = ListSerializer(Turn.serializer())

    fun encode(file: ConversationFile): String = json.encodeToString(ConversationFile.serializer(), file)

    /** The store file; null when [raw] is not one (garbage, or the older one-conversation file). */
    fun decode(raw: String): ConversationFile? =
        runCatching { json.decodeFromString(ConversationFile.serializer(), raw.trim()) }.getOrNull()

    /** The older file: a bare JSON array of one conversation's turns. */
    fun decodeLegacyTurns(raw: String): List<Turn>? =
        runCatching { json.decodeFromString(turnsSerializer, raw.trim()) }.getOrNull()
}
