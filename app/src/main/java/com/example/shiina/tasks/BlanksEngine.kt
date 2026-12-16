package com.example.shiina.tasks

/**
 * Pure engine for `{{name}}` blanks in saved-task instructions (P90).
 *
 * No Android, no Compose, no I/O: parsing and filling only ever produce new
 * strings, the template string passed in is never mutated (Kotlin strings are
 * immutable anyway, and this object never writes back anywhere).
 *
 * Rules:
 * - A blank is `{{name}}` where name is 1–40 chars, contains no `{`, `}` or
 *   newline, and is non-blank after trimming surrounding whitespace.
 * - At most [MAX_FIELDS] *distinct* names. Repeated names share one value.
 * - [fill] returns null when a distinct name is missing/blank, or when there
 *   are more than [MAX_FIELDS] distinct names — callers must not partially fill.
 */
object BlanksEngine {
    const val MAX_FIELDS = 12
    const val NAME_MAX = 40

    private val MARKER = Regex("\\{\\{([^{}\\r\\n]{1,40})\\}\\}")

    /** One blank occurrence in the template, with its offsets in the raw text. */
    data class BlankOccurrence(
        val name: String,
        /** Offset of the opening `{{` in the template. */
        val start: Int,
        /** Offset just past the closing `}}` in the template. */
        val endExclusive: Int,
        /** Index into [Parsed.fields] (distinct, first-seen order). */
        val fieldIndex: Int,
    )

    data class Parsed(
        /** Distinct field names in first-seen order. */
        val fields: List<String>,
        val occurrences: List<BlankOccurrence>,
        /** Total distinct count, even when it exceeds [MAX_FIELDS]. */
        val distinctCount: Int,
        val overLimit: Boolean,
    )

    fun validName(name: String): Boolean =
        name.isNotBlank() && name.trim().length in 1..NAME_MAX &&
            name.none { it == '{' || it == '}' || it == '\r' || it == '\n' }

    fun parse(template: String): Parsed {
        val fields = LinkedHashMap<String, Int>()
        val occurrences = ArrayList<BlankOccurrence>()
        for (match in MARKER.findAll(template)) {
            val name = match.groupValues[1].trim()
            if (name.isEmpty()) continue
            val index = fields.getOrPut(name) { fields.size }
            occurrences += BlankOccurrence(name, match.range.first, match.range.last + 1, index)
        }
        return Parsed(
            fields = fields.keys.toList(),
            occurrences = occurrences,
            distinctCount = fields.size,
            overLimit = fields.size > MAX_FIELDS,
        )
    }

    /** Distinct names only, first-seen order. Empty when the template has no blanks. */
    fun fields(template: String): List<String> = parse(template).fields

    /**
     * Cursor offset in a *filled* result corresponding to the first occurrence
     * of [fieldIndex] (0-based into [parse] fields): the position where that
     * field's value starts. Returns -1 when the field does not occur or any
     * earlier value is missing/blank (positions cannot be computed honestly).
     */
    fun cursorOffsetForField(template: String, values: Map<String, String>, fieldIndex: Int): Int {
        val parsed = parse(template)
        if (fieldIndex !in parsed.fields.indices) return -1
        var cursor = 0
        var lastEnd = 0
        for (occ in parsed.occurrences) {
            cursor += occ.start - lastEnd
            if (occ.fieldIndex == fieldIndex) return cursor
            val value = values[occ.name]?.trim().orEmpty()
            if (value.isEmpty()) return -1
            cursor += value.length
            lastEnd = occ.endExclusive
        }
        return -1
    }

    /** Cursor offset in a *template* (editor) landing on the first `{{fieldIndex}}` marker. */
    fun templateCursorForField(template: String, fieldIndex: Int): Int =
        parse(template).occurrences.firstOrNull { it.fieldIndex == fieldIndex }?.start ?: -1

    /**
     * Fill every blank from [values] (keyed by distinct name). Returns null —
     * never a partial result — when the template has more than [MAX_FIELDS]
     * distinct names or any distinct name has a missing/blank value.
     * The [template] string itself is never mutated.
     */
    fun fill(template: String, values: Map<String, String>): String? {
        val parsed = parse(template)
        if (parsed.overLimit) return null
        parsed.fields.forEach { name ->
            if (values[name].isNullOrBlank()) return null
        }
        return MARKER.replace(template) { match ->
            val name = match.groupValues[1].trim()
            values[name]?.trim() ?: match.value
        }
    }

    /** Human list rendering: blanks shown as `[name]` (Shiina FillMarkers.plain parity). */
    fun plain(template: String): String =
        MARKER.replace(template) { "[${it.groupValues[1].trim()}]" }

    /** True when [template] contains at least one well-formed blank. */
    fun hasBlanks(template: String): Boolean = parse(template).occurrences.isNotEmpty()
}
