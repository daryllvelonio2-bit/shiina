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

sealed interface DayResult {
    /** Each sentence in [lines] has [NoteSignal.entries] as the span digests it is based on (indices in this request). */
    /** [brief]: one overview sentence for this digest (see [CitedLines.Parsed.brief]); null when absent. */
    data class Done(val lines: List<NoteSignal>, val dropped: Map<NoteDrop, Int>, val brief: String? = null) : DayResult
    data class Failed(val unreachable: Boolean = false) : DayResult
    data object BudgetExhausted : DayResult
}

/**
 * Level 2 of the day-message digest: combines one day's per-app span digests ([DigestNote], level 1) into that day's single digest.
 * This is the first time multiple apps go into one request: only level-1 sentences go in (written by the model from notifications and already validated), no notification raw text.
 * Sentences still originate from text other people wrote, so [Untrusted] still applies, no tools, one request only; every output sentence must point to the span-digest sentences it is based on,
 * untraceable ones are dropped (see [CitedLines] for reading). App names are read by the caller from the system by package name ([appLabel]) and written outside the untrusted block.
 */
class NoticeDay(private val model: ChatModel, private val language: String, private val timeoutMs: Long = LearnTuning.TIMEOUT_MS) {
    suspend fun digest(notes: List<DigestNote>, zone: ZoneId, appLabel: (String) -> String): DayResult {
        require(notes.isNotEmpty() && notes.size <= LearnTuning.DAY_NOTES_MAX) { "notes ${notes.size}" }
        val messages = listOf(Message(Role.User, listOf(Part.Text(buildInput(notes, language, zone, appLabel))), Author.Shiina))
        val reply = try {
            withTimeoutOrNull(timeoutMs) { model.complete(Prompts.role(PROMPT), messages, emptyList()) }
                ?: return DayResult.Failed()
        } catch (e: ModelError.ProactiveBudgetExceeded) {
            return DayResult.BudgetExhausted
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            return DayResult.Failed()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            return DayResult.Failed(unreachable = e is ModelError.Network || e is ModelError.Proxy)
        }
        val text = reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
        return parse(text, notes.size) ?: DayResult.Failed()
    }

    companion object {
        const val PROMPT = "notice_day"

        fun noteId(index: Int): String = CitedLines.id("s", index)

        private val TAG = Regex("<\\s*/?\\s*untrusted", RegexOption.IGNORE_CASE)
        private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

        private fun untrusted(s: String): String = Untrusted.wrap(s.replace(TAG, "(untrusted"))

        /**
         * Input sent to the model: language, then sentences listed in time order. Times are ours; conversation names and sentences are inside the untrusted block;
         * app names are outside it, are that app's own names, and have been through one cleaning pass ([NoticeFilter.appName]).
         */
        fun buildInput(notes: List<DigestNote>, language: String, zone: ZoneId, appLabel: (String) -> String): String = buildString {
            appendLine("Language for the digest: $language")
            appendLine()
            appendLine("Notes from today (oldest first):")
            notes.forEachIndexed { i, n ->
                appendLine()
                val from = TIME.format(Instant.ofEpochMilli(n.fromMs).atZone(zone))
                val to = TIME.format(Instant.ofEpochMilli(n.toMs).atZone(zone))
                appendLine("[${noteId(i)}] app: ${NoticeFilter.appName(appLabel(n.packageName), n.packageName)}, time: ${if (from == to) from else "$from-$to"}")
                n.title?.let { NoticeFilter.clean(it, LearnTuning.CONTACT_NAME_MAX) }?.takeIf(String::isNotEmpty)?.let { appendLine("chat: ${untrusted(it)}") }
                appendLine("note: ${untrusted(NoticeFilter.clean(n.text, LearnTuning.NOTE_MAX))}")
            }
        }.trimEnd()

        fun parse(raw: String, noteCount: Int): DayResult.Done? =
            CitedLines.parse(raw, "lines", "s", noteCount, LearnTuning.DAY_LINES_MAX, LearnTuning.DAY_LINE_MAX)?.let { DayResult.Done(it.lines, it.dropped, it.brief) }
    }
}
