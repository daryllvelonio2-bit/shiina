package com.example.shiina.core.learn.memory

import kotlinx.serialization.Serializable

@Suppress("EnumEntryName")
enum class MemoryKind { fact, preference, procedure }

/** Only procedures can be pending (awaiting the user's approval). */
@Suppress("EnumEntryName")
enum class MemoryStatus { active, pending }

/**
 * [type]: `user_said` (with the user's own words in [quote]), `manual` (written by the user in settings), or `inferred` -- the user asked Shiina to remember, but the content was summarised by Shiina
 * itself (it contains specific values the user never said); then [quote] is the sentence in which the user made the request, not the source of the content. This kind exists
 * only when the user enabled "let Shiina summarise and remember on its own" (see [MemoryStore.inferenceAllowed]); it is marked as not said by the user wherever it is handed to tasks and the UI.
 */
@Serializable
data class MemorySource(
    val type: String,
    val quote: String? = null,
    val conversationId: String? = null,
    val atMs: Long,
    val channel: String? = null,
)

/** [replaces]: the old content replaced by this update; only one version is kept (shown in the UI as "was: ..."). */
@Serializable
data class MemoryItem(
    val id: String,
    val kind: MemoryKind,
    val content: String,
    val keywords: List<String>,
    val source: MemorySource,
    val status: MemoryStatus,
    val pinned: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long,
    val lastUsedAt: Long? = null,
    val useCount: Int = 0,
    val replaces: String? = null,
)
