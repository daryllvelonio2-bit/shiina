package com.example.shiina.core.learn.memory

import com.example.shiina.core.general.MemoryRequests
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelJson
import com.example.shiina.core.model.ModelJson.field
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Suppress("EnumEntryName")
enum class NoteKind { added, updated, forgot, pending }

/**
 * One line under the result card. It carries only the kind and id, not the memory content: the conversation file is plaintext, and the content is fetched from the encrypted memory each time ([text]).
 * [undoToken] goes to [MemoryStore.undo]. [NoteKind.pending] and [pendingId] were stored when procedures used to require approval; they remain only so old conversations can be read, and are no longer produced.
 */
@kotlinx.serialization.Serializable
data class MemoryNote(val kind: NoteKind, val memoryId: String, val undoToken: String?, val pendingId: String?) {
    /** [item] is the current entry for [memoryId]; when it is gone (deleted, cleared) write "a deleted memory". */
    fun text(item: MemoryItem?): String {
        val content = item?.content ?: DELETED
        return when (kind) {
            NoteKind.added -> "remembered: $content"
            NoteKind.updated -> "updated: $content" + (item?.replaces?.let { "(was: $it)" } ?: "")
            NoteKind.forgot -> if (item == null) "forgot a memory" else "forgot: $content"
            NoteKind.pending -> "Should I always do this from now on? $content"
        }
    }

    companion object {
        const val DELETED = "a deleted memory"
    }
}

/**
 * A separate call after the task ends (lightweight model, no tools): look only at what the user said this time and related existing memories, and propose additions, edits and deletions.
 * Every entry the model gives is validated again in code; if the model errs or its reply is unusable, do nothing, without affecting the task outcome.
 */
class MemoryExtractor(private val model: ChatModel) {
    suspend fun extract(utterances: List<String>, related: List<MemoryItem>, store: MemoryStore, source: (String) -> MemorySource): List<Change> {
        if (utterances.none { it.isNotBlank() }) return emptyList()
        val labels = related.take(MAX_RELATED).mapIndexed { i, m -> "#${i + 1}" to m }.toMap()
        val ops = try {
            ModelJson.completeParsed(model, PROMPT, listOf(Message(Role.User, listOf(Part.Text(request(utterances, labels))), Author.Shiina)), ::parse)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return emptyList()
        val said = UserUtterances().apply { utterances.forEach(::add) }
        return ops.take(MAX_OPS).mapNotNull { apply(it, labels, said, store, source) }
    }

    private fun apply(o: JsonObject, labels: Map<String, MemoryItem>, said: UserUtterances, store: MemoryStore, source: (String) -> MemorySource): Change? {
        fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
        val quote = str("quote")?.takeIf { said.contains(it) } ?: return null
        val keywords = (o["keywords"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content } ?: emptyList()
        val target = str("target")?.let { t -> labels[t] ?: labels["#$t"] }
        fun fromUser(content: String) = (listOf(content) + keywords).all { said.unsupportedSpecifics(it, quote).isEmpty() }
        // The quoted line is the user asking to remember it ("remember that my home wifi password is..."): the user's request is itself the basis, so skip the sensitive-information check
        val asked = said.quotedClauses(quote).any { clauses -> clauses.any(MemoryRequests::asksToRemember) }
        return when (str("op")) {
            "add" -> {
                val kind = MemoryKind.entries.find { it.name == str("kind") } ?: return null
                val content = str("content")?.takeIf(::fromUser) ?: return null
                store.add(kind, content, keywords, source(quote), userAsked = asked).getOrNull()
            }
            "update" -> {
                val t = target ?: return null
                // A one-off parameter must not change a long-term preference
                if (ONE_OFF.containsMatchIn(quote)) return null
                val content = str("content")?.takeIf(::fromUser) ?: return null
                store.update(t.id, content, keywords.takeIf { it.isNotEmpty() }, source(quote), userAsked = asked).getOrNull()
            }
            "forget" -> {
                val t = target ?: return null
                if (!FORGET.containsMatchIn(quote)) return null
                store.forget(t.id).getOrNull()
            }
            else -> null
        }
    }

    private fun request(utterances: List<String>, labels: Map<String, MemoryItem>) = buildString {
        appendLine("What the user said this time:")
        utterances.filter { it.isNotBlank() }.forEachIndexed { i, u -> appendLine("${i + 1}. $u") }
        appendLine()
        if (labels.isEmpty()) append("Related existing memories: None")
        else {
            appendLine("Related existing memories:")
            labels.forEach { (label, m) -> appendLine("$label [${m.kind.name}] ${m.content}") }
        }
    }.trimEnd()

    companion object {
        const val MAX_OPS = 5
        const val MAX_RELATED = 10
        private val FORGET = Regex("forget|don't remember|delete|no need to remember", RegexOption.IGNORE_CASE)
        private val ONE_OFF = Regex("this time|for today|just for now", RegexOption.IGNORE_CASE)

        val PROMPT: String by lazy { Prompts.role("memory_extract") }

        /** Existing memories related to what was said this time (including pending ones, to avoid proposing the same procedure again). */
        fun related(utterances: List<String>, items: List<MemoryItem>): List<MemoryItem> =
            MemoryIndex(items).search(utterances.joinToString("\n"), MAX_RELATED, includePending = true).map { it.first }

        /** Turn a change into the hint line under the result card. */
        fun notes(changes: List<Change>): List<MemoryNote> = changes.map { c ->
            when (c) {
                is Change.Added -> MemoryNote(NoteKind.added, c.item.id, c.undoToken, null)
                is Change.Updated -> MemoryNote(NoteKind.updated, c.item.id, c.undoToken, null)
                is Change.Forgot -> MemoryNote(NoteKind.forgot, c.before.id, c.undoToken, null)
            }
        }

        /** The first readable JSON object in the reply (see [ModelJson]); null when unusable. */
        internal fun parse(text: String): List<JsonObject>? {
            val obj = ModelJson.firstObject(text) ?: return null
            return (obj.field("ops", "operations") as? JsonArray)?.mapNotNull { it as? JsonObject }
        }
    }
}
