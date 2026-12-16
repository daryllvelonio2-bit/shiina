package com.example.shiina.core.model

/**
 * Names supplied by the model (conversation titles, dispatched task names, the personal assistant's task names...) all pass through here: anything that does not look like a name is rejected, never truncated into shape.
 *
 * A model occasionally does not name things, but answers, explains, or refuses ("Sorry, I cannot open your device settings directly..."); truncating such a reply to the limit and storing it
 * would turn the name into half an answer, permanently stuck on lists and cards. So: take the first non-blank line, strip surrounding quotes, a "Title:" prefix, and trailing punctuation,
 * and reject anything over the limit (a name is never that long; growing that long means it was not naming). On rejection the caller falls back: try the next model for a title, record nothing if all fail
 * (the UI uses the first sentence); task names fall back to the user's own words.
 */
object ModelName {
    /** Conversation title: at most 40 characters. */
    val Title = Limit(40)

    /** The name of one dispatched task: fits on one card/report line. */
    val Task = Limit(60)

    data class Limit(val max: Int)

    private val PREFIX = Regex("^(title|name)\\s*:\\s*", RegexOption.IGNORE_CASE)
    private val WRAP = "\"'`*#".toSet()
    private val TAIL = ".!?,;: ".toSet()

    /** Accept [raw] as a name; null when empty or longer than [limit]. */
    fun accept(raw: String?, limit: Limit): String? {
        var t = raw?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() } ?: return null
        t = t.replace(PREFIX, "")
        t = t.trim { it in WRAP || it.isWhitespace() }.trimEnd { it in TAIL }.trim { it in WRAP || it.isWhitespace() }
        if (t.isBlank() || t.length > limit.max) return null
        return t
    }

    /** Old overlong replies were truncated to exactly the limit and stored: a name of exactly this length is likely a cut-off half-sentence, used when cleaning up old data. */
    fun looksCut(name: String, limit: Limit): Boolean = name.trim().length == limit.max
}
