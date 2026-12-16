package com.example.shiina.core.proactive

import com.example.shiina.core.model.Author
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.screen.observation.Untrusted
import com.example.shiina.core.prompt.Prompts
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** One validated span-digest sentence: [entries] are the notification stretches it is based on (indices within this batch, at least one), [text] is the cleaned sentence. */
data class NoteSignal(val entries: List<Int>, val text: String)

/** Why a sentence was dropped (counts only, no content). */
enum class NoteDrop {
    /** Beyond [LearnTuning.NOTES_MAX]. */
    OverLimit,
    /** Not an object, or no text. */
    Malformed,
    /** A cited notification id is not in this batch (counted once per sentence containing one). */
    UnknownId,
    /** No valid notification id at all: sentences without a basis are dropped. */
    NoIds,
    /** Fails the sensitive-information gate (passwords, verification codes, card numbers, and the like). */
    Sensitive,
}

sealed interface NotesResult {
    data class Noted(val notes: List<NoteSignal>, val dropped: Map<NoteDrop, Int>) : NotesResult
    /** [unreachable]: never even connected to the model, this batch is kept; otherwise this batch counts as done (not sent again). Same meaning as [LearnResult.Failed]. */
    data class Failed(val unreachable: Boolean = false) : NotesResult
    data object BudgetExhausted : NotesResult
}

/**
 * Level 1 of the day-message digest: one app's batch of notification raw texts (at most [LearnTuning.NOTES_BATCH_MAX] stretches) -> a few "what happened" sentences.
 * Every sentence must point to the notification stretches it is based on (ids within this batch); untraceable ones are dropped: the levels above (day, week) work only on these sentences,
 * and a basis is what allows checking back. Only new sentences are added; earlier ones are never rewritten (repeatedly rewriting the same summary propagates errors ever further). Pure logic; the model is supplied by the caller.
 *
 * Injection defenses as in [NoticeLearn]: one request only, empty tool list, with timeout; notification text is all inside [Untrusted]; one app per batch;
 * only the JSON value at the end of the reply is recognized ([ReplyJson]), strictly validated. URLs, tracking numbers, and phone numbers inside sentences are kept as-is;
 * sentences failing [SensitiveFilter] are dropped whole.
 */
class NoticeNotes(private val model: ChatModel, private val language: String, private val timeoutMs: Long = LearnTuning.TIMEOUT_MS) {
    suspend fun note(packageName: String, entries: List<NoticeEntry>, zone: ZoneId): NotesResult {
        require(entries.isNotEmpty() && entries.size <= LearnTuning.NOTES_BATCH_MAX) { "batch size ${entries.size}" }
        require(entries.all { it.packageName == packageName }) { "one app per batch" }
        val messages = listOf(Message(Role.User, listOf(Part.Text(buildInput(packageName, entries, language, zone))), Author.Shiina))
        val reply = try {
            withTimeoutOrNull(timeoutMs) { model.complete(Prompts.role(PROMPT), messages, emptyList()) }
                ?: return NotesResult.Failed()
        } catch (e: ModelError.ProactiveBudgetExceeded) {
            return NotesResult.BudgetExhausted
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            return NotesResult.Failed()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            return NotesResult.Failed(unreachable = e is ModelError.Network || e is ModelError.Proxy)
        }
        val text = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        return parse(text, entries.size) ?: NotesResult.Failed()
    }

    companion object {
        const val PROMPT = "notice_notes"

        fun entryId(index: Int): String = CitedLines.id("e", index)

        private val TAG = Regex("<\\s*/?\\s*untrusted", RegexOption.IGNORE_CASE)
        private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

        private fun untrusted(s: String): String = Untrusted.wrap(s.replace(TAG, "(untrusted"))

        /** Input sent to the model: language, package name, then stretches listed one by one (time and group-vs-direct are ours, outside the untrusted block). */
        fun buildInput(packageName: String, entries: List<NoticeEntry>, language: String, zone: ZoneId): String = buildString {
            appendLine("Language for notes: $language")
            appendLine("App package: $packageName")
            appendLine()
            appendLine("Notifications (oldest first):")
            entries.forEachIndexed { i, e ->
                appendLine()
                appendLine("[${entryId(i)}] time: ${TIME.format(Instant.ofEpochMilli(e.atMs).atZone(zone))}")
                e.group?.let { appendLine("chat: ${if (it) "group" else "private"}") }
                val title = NoticeFilter.clean(e.title, LearnTuning.TITLE_MAX)
                val said = NoticeFilter.clean(listOfNotNull(e.sender?.takeIf(String::isNotBlank), e.text).joinToString(": "), LearnTuning.TEXT_MAX)
                if (title.isNotEmpty()) appendLine("title: ${untrusted(title)}")
                if (said.isNotEmpty()) appendLine("text: ${untrusted(said)}")
            }
        }.trimEnd()

        /**
         * Strictly reads the reply: the JSON value at the end must be `{"notes":[...]}` or a bare array; other forms and overlong replies are unreadable (null, the whole batch counts as failed).
         * Per sentence: at least one notification id from this batch, and text; text is cleaned and capped at [LearnTuning.NOTE_MAX].
         */
        fun parse(raw: String, entryCount: Int): NotesResult.Noted? =
            CitedLines.parse(raw, "notes", "e", entryCount, LearnTuning.NOTES_MAX, LearnTuning.NOTE_MAX)?.let { NotesResult.Noted(it.lines, it.dropped) }
    }
}
