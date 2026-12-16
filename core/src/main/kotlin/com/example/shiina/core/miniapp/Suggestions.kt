package com.example.shiina.core.miniapp

import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.screen.observation.Untrusted
import kotlinx.serialization.json.JsonPrimitive

/**
 * Shiina proactively suggesting improvements (design draft §11.5): after a task with the user present uses a mini app and tools record signals (`rejected_params` for rejected parameters,
 * `raw_sql` for using read-only SQL), hand over the answer, then in the background use a lightweight model to draft a suggestion. Only the rules are managed here:
 * which signals trigger a draft, the prompt given to the model, how replies are accepted, and how many entries the registry keeps.
 */
object Suggestions {
    /** At most this many unhandled suggestions per mini app. */
    const val MAX = 3

    /** Do not re-draft the same signal within this long. */
    const val WINDOW_MS = 7 * 24 * 60 * 60 * 1000L

    /** Maximum characters in the sentence shown to people. */
    const val TEXT_MAX = 40

    /** Maximum characters in the sentence that becomes the iteration goal. */
    const val GOAL_MAX = 120

    /**
     * Which of [signals] should be drafted this time: when unhandled suggestions already reach [MAX], draft none;
     * drop signals drafted within the last 7 days -- check [MiniAppEntry.drafted] (still remembered after a suggestion is deleted via "No thanks") and the suggestions still present.
     */
    fun shouldDraft(entry: MiniAppEntry, signals: Set<String>, nowMs: Long): Set<String> {
        if (entry.suggestions.size >= MAX) return emptySet()
        fun recent(atMs: Long) = nowMs - atMs < WINDOW_MS
        return signals.filterTo(linkedSetOf()) { signal ->
            entry.drafted[signal]?.let(::recent) != true && entry.suggestions.none { it.signal == signal && recent(it.atMs) }
        }
    }

    /**
     * Prompt for the lightweight model (`roles/miniapp_suggest.md`): signals, the mini app's card [card], the user's words this time [userWords].
     * Both the card and the user's words are wrapped in untrusted; when the card is empty (the port did not fetch it), fall back to the manifest [m]'s name and description.
     */
    fun prompt(m: MiniAppManifest, card: String, signals: Set<String>, userWords: String): String {
        val shown = card.trim().ifEmpty { listOf(m.name, m.description).filter { it.isNotBlank() }.joinToString("\n") }
        return Prompts.fill(
            Prompts.role("miniapp_suggest"),
            mapOf(
                "signals" to signals.sorted().joinToString(", "),
                "card" to Untrusted.wrap(shown, "miniapp"),
                "words" to Untrusted.wrap(userWords.trim(), "user"),
                "text_max" to TEXT_MAX,
                "goal_max" to GOAL_MAX,
            ),
        )
    }

    /**
     * Turn the `{"text":"...","goal":"..."}` in the model reply (possibly wrapped in explanation or a code block) into a suggestion;
     * after trimming, null if text is empty or exceeds [TEXT_MAX] characters, goal is empty or exceeds [GOAL_MAX] characters, or either is not a string.
     */
    fun parse(reply: String, signal: String, nowMs: Long, id: String): Suggestion? {
        val obj = firstJsonObject(reply) ?: return null
        fun field(name: String, max: Int): String? =
            (obj[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() && it.length <= max }
        val text = field("text", TEXT_MAX) ?: return null
        val goal = field("goal", GOAL_MAX) ?: return null
        return Suggestion(id, text, goal, signal, nowMs)
    }

    /** Add [s] to the registry: keep only the newest [MAX] by time, newest first (same id replaces); [MiniAppEntry.drafted] records when this signal was drafted (only moves forward). */
    fun add(entry: MiniAppEntry, s: Suggestion): MiniAppEntry {
        val kept = (entry.suggestions.filter { it.id != s.id } + s).sortedByDescending { it.atMs }.take(MAX)
        val at = maxOf(entry.drafted[s.signal] ?: s.atMs, s.atMs)
        return entry.copy(suggestions = kept, drafted = entry.drafted + (s.signal to at))
    }
}
