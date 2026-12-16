package com.example.shiina.core.frontdesk

/**
 * Checking a fragment of the user's own words ("words") in front-desk tools,
 * supplied by the entry point (chat page, call). The fragment from the front
 * desk is used only for checking: which sentence the user actually said it in;
 * the whole sentence is what goes to the back desk — taking a fragment cannot
 * change the user's meaning ("do not delete those photos" quoted as "delete
 * those photos" still hands over the whole sentence).
 * A sentence with several things in it still dispatches only one task: the
 * back desk gets the whole sentence and does them in order (see dedup in
 * [DeskToolExecutor]).
 * "Which sentence it fell in" is judged uniformly with [matches]: front-desk
 * paraphrases (number forms, omitted words, punctuation, language variants)
 * still count.
 */
interface DeskWords {
    /** Which sentence the user said [fragment] in (this turn's or an earlier one), returning that whole sentence; null when nothing matches. Used for dispatching, follow-ups, answers. */
    fun said(fragment: String): String?

    /** Only what the user said this turn: returns the whole sentence when [fragment] fell in this turn's words, otherwise null. Used for cancel: stopping a task must be what the user wants to stop right now. */
    fun saidNow(fragment: String): String?

    companion object {
        /** This turn was not opened by the user (front desk reported): nothing counts, and old user words cannot be used to dispatch, follow up, answer or cancel. */
        val None: DeskWords = object : DeskWords {
            override fun said(fragment: String): String? = null
            override fun saidNow(fragment: String): String? = null
        }

        /** At least this share of adjacent character pairs in the paraphrase must have occurred in the user's sentence for it to count as that sentence. */
        const val MIN_SHARED = 0.6

        /**
         * Whether the front desk's [fragment] paraphrases this user [sentence]: both
         * sides are [normalize]d first, a substring counts directly; otherwise the
         * share of adjacent character pairs (bigrams) in the paraphrase that occur
         * in the original must reach [MIN_SHARED].
         * The front desk (especially a realtime voice model) hears sound, not the
         * transcript, so paraphrases commonly change number forms, drop words and
         * tweak word order; adding a large passage the original never had, or
         * talking about something else entirely, keeps the share down.
         */
        fun matches(sentence: String, fragment: String): Boolean {
            val f = normalize(fragment)
            val s = normalize(sentence)
            if (f.isEmpty() || s.isEmpty()) return false
            if (f in s) return true
            if (f.length < 2 || s.length < 2) return false
            val grams = s.windowed(2).toHashSet()
            val asked = f.windowed(2)
            return asked.count { it in grams } >= asked.size * MIN_SHARED
        }

        /**
         * Normalization for checking: lowercase, keep only letters and digits,
         * unify digits to ASCII digits (fullwidth digits included).
         */
        fun normalize(text: String): String {
            val out = StringBuilder(text.length)
            for (c in text.lowercase()) {
                when {
                    c.isDigit() -> out.append('0' + c.digitToInt())
                    c.isLetterOrDigit() -> out.append(c)
                }
            }
            return out.toString()
        }
    }
}
