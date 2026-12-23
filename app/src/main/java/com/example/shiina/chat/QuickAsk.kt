package com.example.shiina.chat

/** IMP-192 quick-ask chips for the + sheet: content-sniffed one-tap prompts about the clipboard/history text. Pure so unit tests drive it without Android. */
object QuickAsk {
    data class Chip(val label: String, val instruction: String)

    fun chips(text: String): List<Chip> {
        val t = text.lowercase()
        val out = ArrayList<Chip>()

        fun isErrorLike(s: String): Boolean {
            val lines = s.lines()
            return lines.any { it.contains("exception") || it.contains("traceback") } ||
                (lines.size >= 3 && lines.count { it.startsWith("\tat ") || it.startsWith("    at ") } >= 2) ||
                (Regex("\\bat [\\w.$]+\\(").find(s) != null && s.contains("exception", ignoreCase = true))
        }

        if (isErrorLike(text)) {
            out += Chip("Explain error", "Explain this error and suggest a fix:\n\n")
        }
        if (Regex("https?://\\S+").containsMatchIn(text)) {
            out += Chip("Open link", "Open and summarize this link:\n\n")
        }
        if (text.contains("TODO")) {
            out += Chip("Do TODO", "Work on this TODO:\n\n")
        }
        if (out.isEmpty() || !text.lines().any { it.isBlank() }) {
            out += Chip("Summarize", "Summarize this:\n\n")
        }
        return out
    }
}
