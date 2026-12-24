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
     * themself ("always-answer-myself list", P163). Matched through
     * [numbersEqualForPolicy] (IMP-142): digit-normalised, suffix/
     * country-code tolerant, so `0917…` blocks `+63917…` too.
     */
    fun getAlwaysMine(context: Context): List<String> =
        prefs(context).getStringSet("answer_always_mine", emptySet())?.toList().orEmpty()

    fun setAlwaysMine(context: Context, numbers: List<String>) {
        prefs(context).edit()
            .putStringSet("answer_always_mine", numbers.map { normalizeNumber(it) }.filter { it.isNotBlank() }.toSet())
            .apply()
    }

    /**
     * Allowed number rules (P163): suffix rules of the normalised number
     * (at least 7 digits, IMP-142) that make a caller "listed" for
     * [AutoAnswerWho.LISTED]. Empty list = nobody is listed.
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
 * IMP-142 number identity for exact-entry lists (always-mine / listed
 * numbers): digit-normalised forms match when exactly equal, or — when
 * both are at least 7 digits and the shorter is a suffix of the longer
 * (country-code tolerant: `5551234` matches `+15551234`), or they share
 * the last-9-digits tail (trunk-prefix tolerant: local `0917…` matches
 * `+63917…`, whose country code replaces the trunk 0). Entries shorter
 * than 7 digits never match anything but themselves exactly, so a 1–3
 * digit fragment can never claim every caller. Pure, JVM-testable —
 * mirrors the suffix-9 identity in [numbersMatch].
 */
fun numbersEqualForPolicy(a: String?, b: String?): Boolean {
    val x = normalizeNumber(a).removePrefix("+")
    val y = normalizeNumber(b).removePrefix("+")
    if (x.isEmpty() || y.isEmpty()) return false
    if (x == y) return true
    val shorter = minOf(x.length, y.length)
    if (shorter < 7) return false
    val (short, long) = if (x.length <= y.length) x to y else y to x
    if (long.endsWith(short)) return true
    // Trunk/country-code swap: same last-9 tail (0917… ≡ +63917…).
    return x.length >= 9 && y.length >= 9 && x.takeLast(9) == y.takeLast(9)
}

/**
 * Pure answer decision (P163). True only when every gate passes:
 *
 * 1. policy disabled → false;
 * 2. caller on the always-mine list → false (user answers themself, always);
 * 3. no caller number (withheld/private) → false: the AI never auto-answers
 *    a call it cannot identify, whatever [who] says;
 * 4. [who] admits the caller: ALL → yes; UNKNOWN → only when NOT listed
 *    and not a known saved Contact (IMP-142: the host positively confirms
 *    [inContacts] == false, or the check is unknown so plain not-listed
 *    behaviour stands); LISTED → only when listed by [listedRules];
 *    NONE → no.
 *
 * A "listed" match is a normalised prefix/substring rule hit, or an exact
 * match in [listedNumbers] (e.g. contacts the host resolved). Exact-entry
 * lists ([alwaysMine]/[listedNumbers]) match through
 * [numbersEqualForPolicy] — digit-normalised, suffix/country-code
 * tolerant (IMP-142): `0917…` matches `+63917…`; entries under 7 digits
 * match only themselves exactly. Kind/store rules are applied by the
 * caller building [listedRules]; this function stays a pure predicate
 * over its inputs.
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
    // IMP-142: identity matching through [numbersEqualForPolicy] (digit-
    // normalised, suffix/country-code tolerant) so "0917…" blocks its
    // "+63917…" caller and a 7-digit always-mine entry blocks its
    // international form. Short (1–6 digit) fragments match only
    // themselves exactly, never every caller by substring.
    if (alwaysMine.any { numbersEqualForPolicy(it, caller) }) return false
    var listed = listedNumbers.any { numbersEqualForPolicy(it, caller) } ||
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
        // IMP-142: a saved Contact is never an "unknown number" — under
        // UNKNOWN the AI picks up only callers the host could positively
        // confirm are NOT in Contacts (inContacts == false). Unknown
        // (null: no READ_CONTACTS / lookup failed) keeps the plain
        // not-listed behaviour so existing setups are unaffected.
        AnswerPolicyStore.AutoAnswerWho.UNKNOWN ->
            (!listed || notInContactsRule) && inContacts != true
        AnswerPolicyStore.AutoAnswerWho.LISTED -> listed || notInContactsRule
        AnswerPolicyStore.AutoAnswerWho.NONE -> false
    }
}
