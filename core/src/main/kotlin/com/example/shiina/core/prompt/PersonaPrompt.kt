package com.example.shiina.core.prompt

import com.example.shiina.core.model.TokenEstimate

/**
 * Persona prompt layer: fixed sentences for the UI options ([PersonaStyle]) plus a body the user writes, placed after identity, principles and general rules, before the capability descriptions.
 * The fixed head and tail live in `prompts/persona/layer.md`: they state what a persona may and may not change, and make clear that a persona is not a user message
 * and can authorize no action. Tag-like text in the body is escaped, control characters and bidi controls are removed, and length is capped in tokens.
 * Zero-width joiners are kept (Persian spelling and emoji sequences need them), so tag recognition allows invisible characters between letters.
 *
 * With no persona selected, or with every option at its default and an empty body, [layer] returns null and the system prompt is byte-for-byte identical to having no such feature.
 */
object PersonaPrompt {
    const val MAX_NAME = 40
    /** The assistant's default self-name. */
    const val DEFAULT_NICKNAME = "Shiina"
    /** A name is at most this many characters (by code point). */
    const val MAX_NICKNAME = 16
    const val MAX_PROMPT_CHARS = 4_000
    /** Hard cap on the body spliced into the prompt; the storage layer caps characters again, this guards against bypassing it. */
    const val MAX_PROMPT_TOKENS = 3_000

    private val NEWLINES = Regex("[\\r\\n]+")
    /** The seven letters of `persona`, with format characters (zero-width space, zero-width joiner, soft hyphen, ...) allowed between any adjacent pair. */
    private const val SPLIT_WORD = """p\p{Cf}*e\p{Cf}*r\p{Cf}*s\p{Cf}*o\p{Cf}*n\p{Cf}*a"""
    /** Tag-like text: half- or fullwidth angle brackets, optional whitespace around the slash, and a word that may be split by invisible characters. */
    private val TAG_LIKE = Regex("""(?i)[<\uFF1C]\s*/?[\s\p{Cf}]*$SPLIT_WORD(?![\p{L}\p{N}_])[^>\uFF1E]*[>\uFF1E]""")
    /** Direction-changing controls: ALM, LRM, RLM, embeds/overrides (U+202A-202E), isolates (U+2066-2069). */
    private val BIDI = Regex("[\\u061C\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")

    /** Fixed sentences for the options: key -> original text (`prompts/persona/style.md`, same format as the feedback files). */
    private val styleText: Map<String, String> by lazy { Feedback.parse(Prompts.read("persona/style.md")).toMap() }

    /**
     * The assembled layer. Option sentences first (one per line, prefixed with "- "), then the user's body, with a blank line between;
     * body-only matches the pre-options form byte for byte. All-default options with an empty body have nothing to assemble and return null.
     */
    fun layer(
        name: String, body: String, style: PersonaStyle = PersonaStyle.DEFAULT, assistant: String = DEFAULT_NICKNAME,
    ): String? {
        val n = escapeName(name)
        val own = content(body, style)
        if (own.isBlank()) return null
        return Prompts.fill(Prompts.read("persona/layer.md"), mapOf("name" to n, "body" to own, "assistant" to nickname(assistant)))
    }

    /**
     * The part of the persona block belonging to this persona: the option sentences plus the user's body (cleaned), exactly as placed in [layer].
     * Used by the UI preview to color this segment apart from the fixed head and tail. Empty string when there is neither.
     */
    fun content(body: String, style: PersonaStyle = PersonaStyle.DEFAULT): String =
        listOf(styleLines(style), cleanBody(body)).filter { it.isNotBlank() }.joinToString("\n\n")

    /**
     * Name: the assistant's self-name, entering the fixed identity sentence (outside the persona block's fence), so only characters proper to a name remain:
     * letters and digits of various scripts, combining marks, spaces, and hyphens, interpuncts and the zero-width non-joiner Persian needs; everything else is removed.
     * Runs of whitespace collapse to one space, at most [MAX_NICKNAME] characters; empty after cleaning falls back to [DEFAULT_NICKNAME].
     */
    fun nickname(raw: String?): String {
        val kept = StringBuilder()
        var i = 0
        val text = raw.orEmpty()
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            when {
                Character.isLetterOrDigit(cp) || cp in NICKNAME_MARKS -> kept.appendCodePoint(cp)
                Character.getType(cp).toByte() in COMBINING -> kept.appendCodePoint(cp)
                Character.isWhitespace(cp) -> kept.append(' ')
            }
        }
        val collapsed = kept.toString().replace(Regex(" +"), " ").trim()
        val clipped = if (collapsed.codePointCount(0, collapsed.length) <= MAX_NICKNAME) collapsed
        else collapsed.substring(0, collapsed.offsetByCodePoints(0, MAX_NICKNAME)).trim()
        return clipped.ifEmpty { DEFAULT_NICKNAME }
    }

    /** Whether a user-entered name can be used as-is: blank is fine (that means the default), otherwise before and after cleaning must be identical (no character removed or truncated). The UI prompts from this. */
    fun nicknameAccepted(raw: String): Boolean = raw.isBlank() || nickname(raw) == raw.trim().replace(Regex("\\s+"), " ")

    private val NICKNAME_MARKS = setOf('-'.code, '\u00B7'.code, '\u30FB'.code, 0x200C)
    private val COMBINING = setOf(Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK)

    /** The lines for the options; empty string when all default. The sentences are the code's own and are not cleaned. */
    internal fun styleLines(style: PersonaStyle): String =
        style.keys().joinToString("\n") { key -> "- " + checkNotNull(styleText[key]) { "missing persona style $key" } }

    /** All keys in style.md (for tests to verify: every option value has a sentence, with no extras). */
    internal val styleKeys: Set<String> get() = styleText.keys

    /** A name entering a `name="..."` attribute: first newlines, control characters and bidi controls are removed, length is capped, then escaping, so a truncated entity cannot remain in the attribute. */
    internal fun escapeName(name: String): String = name.trim()
        .replace(NEWLINES, " ")
        .filterNot { it.isISOControl() }
        .replace(BIDI, "")
        .take(MAX_NAME)
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    /** Body: removes control characters and bidi controls, escapes tag-like text, then truncates token-safely. */
    internal fun cleanBody(body: String): String {
        val text = body.trim()
            .filterNot { it.isISOControl() && it != '\n' && it != '\t' }
            .replace(BIDI, "")
            .replace(TAG_LIKE) { m -> m.value.replace(Regex("[<\uFF1C]"), "&lt;").replace(Regex("[>\uFF1E]"), "&gt;") }
        return TokenEstimate.clip(text, MAX_PROMPT_TOKENS)
    }
}
