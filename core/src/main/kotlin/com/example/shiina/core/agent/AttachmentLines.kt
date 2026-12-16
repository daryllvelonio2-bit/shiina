package com.example.shiina.core.agent

/**
 * How attachments in the user's words are written: one "Attachment:/workspace/inbox/<name>(<size>)" line per attachment at the end of the message, stored in the conversation and handed to the task verbatim.
 * The conversation page draws attachments from these lines as photo tiles and file cards (the app's AttachmentMessage); language hints, answer-language checks, and memory/skill quotes all exclude these lines (see [UserWords]).
 * Messages in old conversations use the same writing.
 */
object AttachmentLines {
    private const val PREFIX = "Attachment:"

    /** Names may contain parentheses ("report (1).csv"): size is only recognised in the last pair of parentheses as "number + B/KB/MB"; paths are under the sandbox /workspace. */
    private val LINE = Regex("^Attachment:(/workspace/.+)\\((\\d+(?:\\.\\d+)? (?:B|KB|MB))\\)$")

    /** A split sentence: [files] is each attachment's path and the size written in the message ("2 KB"), in order of appearance; [words] is everything besides the attachment lines (trimmed). */
    data class Parsed(val files: List<Pair<String, String>>, val words: String)

    fun sizeLabel(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        // Anything that would round to 1024 KB is written in MB instead
        bytes < 1024 * 1024 - 512 -> "${(bytes + 512) / 1024} KB"
        else -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    fun composeBytes(text: String, files: List<Pair<String, Long>>): String =
        compose(text, files.map { (path, bytes) -> path to sizeLabel(bytes) })

    fun line(path: String, size: String): String = "$PREFIX$path($size)"

    /** Words first, one line per attachment after; attachment lines only when words are empty. */
    fun compose(text: String, files: List<Pair<String, String>>): String =
        (listOf(text).filter { it.isNotEmpty() } + files.map { (p, s) -> line(p, s) }).joinToString("\n")

    fun parse(text: String): Parsed {
        val files = mutableListOf<Pair<String, String>>()
        val rest = mutableListOf<String>()
        for (l in text.lines()) {
            val m = LINE.matchEntire(l.trim())
            if (m != null) files += m.groupValues[1] to m.groupValues[2] else rest += l
        }
        if (files.isEmpty()) return Parsed(emptyList(), text.trim())
        return Parsed(files, rest.joinToString("\n").trim())
    }

    /** Words with attachment lines removed; returned as-is when there are none. */
    fun words(text: String): String = parse(text).let { if (it.files.isEmpty()) text else it.words }
}
