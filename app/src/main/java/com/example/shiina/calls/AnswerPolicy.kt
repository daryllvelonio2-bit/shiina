package com.example.shiina.calls

import android.content.Context

/**
 * Answer policy for incoming phone calls (P163): who the AI may auto-answer,
 * persisted in SharedPreferences `shiina_calls` (same shape as VoicePrefs).
 *
 * The decision itself is the pure [shouldAutoAnswer] below — no Android, no
 * clock, no I/O — so it is unit-testable and the in-call service can call it
 * for every ringing call. Nothing here answers a call by itself; the service
 * (P161) asks, the Telecom `Call.answer()` does.
 */
object AnswerPolicyStore {
    private const val PREFS = "shiina_calls"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Who may be auto-answered. Stored ids are stable; rename = new feature. */
    enum class AutoAnswerWho(val id: String, val label: String) {
        UNKNOWN("unknown", "Unknown numbers"),
        LISTED("listed", "Listed numbers only"),
        ALL("all", "Everyone"),
        NONE("none", "No one (always ring)"),
    }

    /**
     * IMP-180 contact-group rules: caller groups that widen or narrow
     * auto-answer beyond the listed-numbers rules. Stored ids are stable.
     */
    enum class ContactGroupRule(val id: String, val label: String) {
        NOT_IN_CONTACTS("not_in_contacts", "Not in Contacts"),
        FAVORITES("favorites", "Favorites"),
    }

    fun getGroupRules(context: Context): Set<ContactGroupRule> {
        val raw = prefs(context).getStringSet("answer_group_rules", emptySet()).orEmpty()
        return ContactGroupRule.entries.filter { it.id in raw }.toSet()
    }

    fun setGroupRules(context: Context, rules: Set<ContactGroupRule>) {
        prefs(context).edit().putStringSet("answer_group_rules", rules.map { it.id }.toSet()).apply()
    }

    fun getWho(context: Context): AutoAnswerWho {
        val raw = prefs(context).getString("answer_who", null)
        return AutoAnswerWho.entries.firstOrNull { it.id == raw } ?: AutoAnswerWho.NONE
    }

    fun setWho(context: Context, who: AutoAnswerWho) {
        prefs(context).edit().putString("answer_who", who.id).apply()
    }

    /** Master switch: false = never auto-answer, whatever [getWho] says. */
    fun getEnabled(context: Context): Boolean = prefs(context).getBoolean("answer_enabled", false)
    fun setEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean("answer_enabled", value).apply()
    }

    /** Seconds to let it ring before auto-answering. 0 = answer at once. */
    fun getWaitSeconds(context: Context): Int = prefs(context).getInt("answer_wait_seconds", 0).coerceIn(0, 60)
    fun setWaitSeconds(context: Context, value: Int) {
        prefs(context).edit().putInt("answer_wait_seconds", value.coerceIn(0, 60)).apply()
    }

    /**
     * Numbers the AI must never pick up — the user always answers these
     * themself ("always-answer-myself list", P163). Exact string match on
     * the normalised form ([digitsOnly] with a leading '+' kept).
     */
    fun getAlwaysMine(context: Context): List<String> =
        prefs(context).getStringSet("answer_always_mine", emptySet())?.toList().orEmpty()

    fun setAlwaysMine(context: Context, numbers: List<String>) {
        prefs(context).edit()
            .putStringSet("answer_always_mine", numbers.map { normalizeNumber(it) }.filter { it.isNotBlank() }.toSet())
            .apply()
    }

    /**
     * Allowed number rules (P163): substrings/prefixes of the normalised
     * number that make a caller "listed" for [AutoAnswerWho.LISTED].
     * Empty list = nobody is listed.
     */
    fun getListedRules(context: Context): List<String> =
        prefs(context).getStringSet("answer_listed_rules", emptySet())?.toList().orEmpty()

    fun setListedRules(context: Context, rules: List<String>) {
        prefs(context).edit()
            .putStringSet("answer_listed_rules", rules.map { normalizeNumber(it) }.filter { it.isNotBlank() }.toSet())
            .apply()
    }
}

/** Normalised caller identity for policy matching: '+' kept, everything else (spaces, dashes, parens) dropped. */
fun normalizeNumber(raw: String?): String {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    val plus = trimmed.startsWith("+")
    val digits = trimmed.filter { it.isDigit() }
    return if (plus) "+$digits" else digits
}

/**
 * Pure answer decision (P163). True only when every gate passes:
 *
 * 1. policy disabled → false;
 * 2. caller on the always-mine list → false (user answers themself, always);
 * 3. no caller number (withheld/private) → false: the AI never auto-answers
 *    a call it cannot identify, whatever [who] says;
 * 4. [who] admits the caller: ALL → yes; UNKNOWN → only when NOT listed;
 *    LISTED → only when listed by [listedRules]; NONE → no.
 *
 * A "listed" match is a normalised prefix/substring rule hit, or an exact
 * match in [listedNumbers] (e.g. contacts the host resolved). Kind/store
 * rules from the saved policy are applied by the caller building
 * [listedRules]; this function stays a pure predicate over its inputs.
 *
 * IMP-180 group rules (all optional, off by default):
 * - [ContactGroupRule.NOT_IN_CONTACTS] in [groupRules] with [inContacts] =
 *   false admits an otherwise-unlisted caller under UNKNOWN/LISTED, so
 *   "answer everyone not in Contacts" can be expressed without listing
 *   numbers. With [AutoAnswerWho.NONE] it never auto-answers.
 * - [ContactGroupRule.FAVORITES] with [isFavorite] = true counts the
 *   caller as listed under every non-NONE rule.
 */
fun shouldAutoAnswer(
    enabled: Boolean,
    who: AnswerPolicyStore.AutoAnswerWho,
    callerNumber: String?,
    alwaysMine: List<String> = emptyList(),
    listedRules: List<String> = emptyList(),
    listedNumbers: List<String> = emptyList(),
    groupRules: Set<AnswerPolicyStore.ContactGroupRule> = emptySet(),
    inContacts: Boolean? = null,
    isFavorite: Boolean = false,
): Boolean {
    if (!enabled) return false
    val caller = normalizeNumber(callerNumber)
    if (caller.isBlank()) return false
    if (alwaysMine.any { normalizeNumber(it) == caller }) return false
    var listed = listedNumbers.any { normalizeNumber(it) == caller } ||
        listedRules.any { rule ->
            val r = normalizeNumber(rule).removePrefix("+")
            // IMP-142: suffix match on digit-normalized forms (country-code
            // tolerant), never a bare substring — "555" must not list every
            // number containing it, and the rule must be long enough to mean
            // something (last-9-digits identity at minimum).
            val c = caller.removePrefix("+")
            r.length >= 7 && c.endsWith(r)
        }
    // IMP-180: Favorites count as listed; "Not in Contacts" admits
    // known-absent callers when the host could actually check contacts.
    if (isFavorite && AnswerPolicyStore.ContactGroupRule.FAVORITES in groupRules) listed = true
    val notInContactsRule = AnswerPolicyStore.ContactGroupRule.NOT_IN_CONTACTS in groupRules &&
        inContacts == false
    return when (who) {
        AnswerPolicyStore.AutoAnswerWho.ALL -> true
        AnswerPolicyStore.AutoAnswerWho.UNKNOWN -> !listed || notInContactsRule
        AnswerPolicyStore.AutoAnswerWho.LISTED -> listed || notInContactsRule
        AnswerPolicyStore.AutoAnswerWho.NONE -> false
    }
}
