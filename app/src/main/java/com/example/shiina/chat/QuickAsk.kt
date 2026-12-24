package com.example.shiina.chat

/**
 * IMP-192 quick-ask chips for the + sheet: content-sniffed one-tap prompts
 * about the clipboard/history text. Pure so unit tests drive it without
 * Android. Chips are ordered most-specific first and capped at [MAX_CHIPS]:
 * an error stack gets "Explain error" before the generic "Summarize".
 */
object QuickAsk {
    data class Chip(val label: String, val instruction: String)

    const val MAX_CHIPS = 4

    /** Max chars of a clipboard preview snippet in the + sheet. */
    const val PREVIEW_CHARS = 160

    /**
     * IMP-192: one-line preview snippet of [text] for the sheet's live
     * clipboard card. Whitespace runs collapse to single spaces and the
     * result is capped at [PREVIEW_CHARS] (with an ellipsis when cut).
     * Blank input previews as an empty string.
     */
    fun preview(text: String): String {
        val collapsed = text.trim().replace(Regex("\\s+"), " ")
        if (collapsed.length <= PREVIEW_CHARS) return collapsed
        return collapsed.take(PREVIEW_CHARS).trimEnd() + "…"
    }

    private val URL = Regex("https?://\\S+")

    fun chips(text: String): List<Chip> {
        if (text.isBlank()) return emptyList()
        val out = ArrayList<Chip>()

        fun isErrorLike(s: String): Boolean {
            val lower = s.lowercase()
            val exceptionLike = Regex("(?i)\\b[a-z][\\w.$]*?(exception|error)\\b").containsMatchIn(s) ||
                lower.contains("traceback")
            val frameLines = s.lines().count {
                val t = it.trimStart()
                t.startsWith("at ") && t.contains("(") && t.contains(")")
            }
            return exceptionLike || frameLines >= 2 ||
                (lower.contains("fatal") && lower.contains("exception"))
        }

        if (isErrorLike(text)) {
            out += Chip("Explain error", "Explain this error and suggest a fix:\n\n")
        }
        if (URL.containsMatchIn(text)) {
            out += Chip("Open link", "Open and summarize this link:\n\n")
        }
        if (Regex("(?mi)^\\s*(//|#|--|\\*\\s*)?\\s*TODO\\b").containsMatchIn(text) || text.contains("TODO")) {
            out += Chip("Do TODO", "Work on this TODO:\n\n")
        }
        if (Regex("(?i)\\btranslate\\b").containsMatchIn(text)) {
            // The clipboard already asks for a translation; do exactly that.
            out += Chip("Translate", "Translate this:\n\n")
        } else {
            // IMP-192 expansion names "Translate" as a standing 1-tap action:
            // offer it for every non-blank copy, not only when the text
            // itself mentions translating.
            out += Chip("Translate", "Translate this:\n\n")
        }
        // IMP-192 expansion names "Summarize" as a standing 1-tap action
        // (like Translate above): offer it for every non-blank copy,
        // including multi-paragraph text; the MAX_CHIPS cap still
        // keeps the most specific chips first.
        out += Chip("Summarize", "Summarize this:\n\n")
        if (text.lines().size >= 4 && text.length >= 120) {
            out += Chip("Continue writing", "Continue this and keep the same style:\n\n")
        }
        return out.take(MAX_CHIPS)
    }
}
