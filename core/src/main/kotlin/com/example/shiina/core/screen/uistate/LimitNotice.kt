package com.example.shiina.core.screen.uistate

/**
 * "Limit reached" phrasings newly appearing on the UI after an action: today's uses are used up, operations too frequent, try again tomorrow, and the like.
 * Only short text that appeared after the action counts (banners, popups, page dialogs): text already on screen before the action (explanations, help pages) does not,
 * nor do long paragraphs. Recognition is by phrasing only, not by site or app.
 */
object LimitNotice {
    /** Whitespace is stripped and case ignored when comparing. */
    val WORDS = listOf(
        "outofuses", "nousesleft", "outofchances", "quotausedup", "limitreached", "limitexceeded", "usesareexhausted", "usesexhausted",
        "toofrequentoperations", "requeststoofrequent", "toomanyrequests", "doingthattoooften",
        "limitreached", "reachedthelimit", "reachedyourlimit", "reachedthedailylimit", "reachedyourdailylimit", "dailylimit",
        "tryagaintomorrow", "comebacktomorrow", "toomanyrequests", "doingthattoooften",
    )

    /** Phrasings with a few words in between, like "communication limit reached" or "daily delivery limit exceeded". */
    private val REACHED = Regex("(reached|exceeded)[^,.!?]{0,24}limit|limit(reached|exceeded)", RegexOption.IGNORE_CASE)

    /** Cap for "short text" (characters after stripping whitespace): a sentence or two in a banner or popup. */
    private const val MAX_CHARS = 120

    /** [before] is one screen from before the action (null when unreadable, in which case everything on screen counts as newly appeared); returns the newly appeared sentence, null when there is none. */
    fun find(before: ScreenSnapshot?, after: ScreenSnapshot?): String? {
        after ?: return null
        val earlier = before?.let(::texts).orEmpty().map(::compact).toSet()
        return texts(after).firstOrNull { t ->
            val c = compact(t)
            c.length <= MAX_CHARS && c !in earlier && (WORDS.any { it in c } || REACHED.containsMatchIn(c))
        }?.trim()
    }

    private fun texts(s: ScreenSnapshot): List<String> =
        s.elements.filter { !it.editable && !it.hint && it.name.isNotBlank() }.map { it.name } + listOfNotNull(s.web?.dialog?.message)

    private fun compact(t: String) = t.filterNot(Char::isWhitespace).lowercase()
}
