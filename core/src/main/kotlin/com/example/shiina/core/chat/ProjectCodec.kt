package com.example.shiina.core.chat

import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * One user project in the drawer: an id, a display name, its environment
 * variables and when it was created. Which conversations belong to it is
 * kept here as [conversationIds] — the conversation record itself has no
 * project field, so membership lives with the project (ungrouped = in no
 * project's list).
 */
@Serializable
data class ProjectRecord(
    val id: String,
    val name: String = "",
    val env: Map<String, String> = emptyMap(),
    val createdAtMs: Long = 0L,
    val conversationIds: List<String> = emptyList(),
)

/** Everything the project file holds. */
@Serializable
data class ProjectFile(
    val projects: List<ProjectRecord> = emptyList(),
)

/**
 * The projects file's JSON half, Android-free and JVM-testable (the file
 * half is `ProjectStore` in :app — org.json there, this codec here, kept in
 * sync by the round-trip test). Unknown keys are ignored so a newer build's
 * file still opens in an older one; anything unreadable decodes to null and
 * the caller starts from an empty store instead of inventing rows.
 *
 * The :app store writes through org.json (the same file format) so the
 * store stays dependency-free; this codec is the canonical shape the unit
 * test pins down.
 */
object ProjectCodec {
    private val json = ShiinaJson.lenientKeysEncodeDefaults

    fun encode(file: ProjectFile): String = json.encodeToString(ProjectFile.serializer(), file)

    /** The store file; null when [raw] is not one (garbage, wrong types, blank). */
    fun decode(raw: String): ProjectFile? =
        runCatching { json.decodeFromString(ProjectFile.serializer(), raw.trim()) }.getOrNull()
}
