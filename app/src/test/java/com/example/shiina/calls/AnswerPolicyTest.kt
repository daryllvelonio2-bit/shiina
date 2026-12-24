package com.example.shiina.calls

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * JVM tests for the pure answer decision (P163): [normalizeNumber] and
 * [shouldAutoAnswer]. [AnswerPolicyStore] itself is SharedPreferences-backed
 * and Android-bound; its pure enums/defaults are asserted here, the prefs
 * round-trip is harness-only.
 */
class AnswerPolicyTest {

    // Local assert helpers: (condition, message) order, unlike JUnit4's (message, condition).
    private fun assertFalse(cond: Boolean, msg: String = "expected false") {
        if (cond) org.junit.Assert.fail(msg)
    }

    private fun assertTrue(cond: Boolean, msg: String = "expected true") {
        if (!cond) org.junit.Assert.fail(msg)
    }

    @Test
    fun normalizeNumberKeepsLeadingPlusAndDigitsOnly() {
        assertEquals("+639171234567", normalizeNumber("+63 917-123-4567"))
        assertEquals("639171234567", normalizeNumber("63 (917) 123 4567"))
        assertEquals("09171234567", normalizeNumber(" 0917 123 4567 "))
        assertEquals("+15551234567", normalizeNumber("+1 (555) 123-4567"))
        // A plus in the middle is dropped like any other non-digit.
        assertEquals("12", normalizeNumber("1+2"))
    }

    @Test
    fun normalizeNumberOfBlankOrNullIsEmpty() {
        assertEquals("", normalizeNumber(null))
        assertEquals("", normalizeNumber(""))
        assertEquals("", normalizeNumber("   "))
        assertEquals("", normalizeNumber("no digits"))
        assertEquals("+", normalizeNumber("+"))
    }

    @Test
    fun disabledPolicyNeverAutoAnswers() {
        assertFalse(
            shouldAutoAnswer(
                enabled = false,
                who = AnswerPolicyStore.AutoAnswerWho.ALL,
                callerNumber = "+15551234567",
            ),
        )
    }

    @Test
    fun withheldCallerNumberNeverAutoAnswers() {
        for (who in AnswerPolicyStore.AutoAnswerWho.entries) {
            assertFalse(
                shouldAutoAnswer(enabled = true, who = who, callerNumber = null),
                "who=$who must not answer a withheld number",
            )
            assertFalse(
                shouldAutoAnswer(enabled = true, who = who, callerNumber = "  "),
                "who=$who must not answer a blank number",
            )
        }
    }

    @Test
    fun alwaysMineBeatsEveryWhoIncludingAll() {
        val mine = listOf("+1 (555) 123-4567")
        for (who in AnswerPolicyStore.AutoAnswerWho.entries) {
            assertFalse(
                shouldAutoAnswer(
                    enabled = true,
                    who = who,
                    callerNumber = "+15551234567",
                    alwaysMine = mine,
                ),
                "who=$who must defer to the always-mine list",
            )
        }
    }

    @Test
    fun whoAllAnswersAnyIdentifiedCallerNotOnAlwaysMine() {
        assertTrue(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.ALL,
                callerNumber = "09171234567",
                alwaysMine = listOf("+639999999999"),
            ),
        )
    }

    @Test
    fun whoNoneNeverAnswers() {
        assertFalse(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.NONE,
                callerNumber = "+15551234567",
            ),
        )
    }

    @Test
    fun whoUnknownAnswersOnlyUnlistedCallers() {
        assertTrue(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.UNKNOWN,
                callerNumber = "+15550001111",
                listedNumbers = listOf("+15559998888"),
            ),
        )
        assertFalse(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.UNKNOWN,
                callerNumber = "+1 555 999 8888",
                listedNumbers = listOf("+15559998888"),
            ),
        )
    }

    @Test
    fun whoListedNeedsAnExactNumberOrRuleHit() {
        assertTrue(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.LISTED,
                callerNumber = "+15559998888",
                listedNumbers = listOf("+15559998888"),
            ),
        )
        assertFalse(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.LISTED,
                callerNumber = "+15550001111",
                listedNumbers = listOf("+15559998888"),
            ),
        )
    }

    @Test
    fun listedRulesMatchAsNormalisedSubstrings() {
        val rules = listOf("555-0100", "+44 20")
        // Suffix match on digit-normalized forms (IMP-142): the rule's digits
        // must be the caller's tail (min 7 digits), country-code tolerant.
        assertTrue(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.LISTED,
                callerNumber = "+1 555 0100",
                listedRules = rules,
            ),
        )
        assertFalse(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.LISTED,
                callerNumber = "+1 555 0100 999",
                listedRules = rules,
            ),
        )
    }

    // ---- IMP-142: number-format mismatch, Contacts blind spot, short matching

    @Test
    fun numbersEqualForPolicyIsCountryCodeTolerant() {
        assertTrue(numbersEqualForPolicy("09171234567", "+639171234567"))
        assertTrue(numbersEqualForPolicy("+639171234567", "09171234567"))
        // IMP-142 test number: 7-digit entry matches its international form.
        assertTrue(numbersEqualForPolicy("5551234", "+15551234"))
        assertTrue(numbersEqualForPolicy("+15551234", "5551234"))
        assertTrue(numbersEqualForPolicy("+1 (555) 123-4567", "5551234567"))
        assertTrue(numbersEqualForPolicy("5551234567", "5551234567"))
        // Different subscribers never match.
        assertFalse(numbersEqualForPolicy("+15550001111", "+15559998888"))
        // Short forms match only themselves exactly — a 1–3 digit fragment
        // can never claim every longer number by suffix coincidence.
        assertTrue(numbersEqualForPolicy("12345", "12345"))
        assertFalse(numbersEqualForPolicy("555", "+15550001111"))
        assertFalse(numbersEqualForPolicy("123456", "+639123456"))
        // 7-8 digit tails on a longer international number: suffix identity.
        assertTrue(numbersEqualForPolicy("1234567", "+6391234567"))
        assertFalse(numbersEqualForPolicy("12345678", "+639171234567"))
        assertFalse(numbersEqualForPolicy(null, "5551234567"))
        assertFalse(numbersEqualForPolicy("", ""))
    }

    @Test
    fun alwaysMineMatchesAcrossNumberFormats() {
        // IMP-142: "0917…" fails to match "+63917…" before this fix. The
        // user always answers these themself, under every who-rule.
        for (who in AnswerPolicyStore.AutoAnswerWho.entries) {
            assertFalse(
                shouldAutoAnswer(
                    enabled = true,
                    who = who,
                    callerNumber = "+639171234567",
                    alwaysMine = listOf("09171234567"),
                ),
                "who=$who must defer to the local-format always-mine entry",
            )
        }
        // IMP-142 test: 7-digit always-mine entry blocks its +1 form.
        assertFalse(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.ALL,
                callerNumber = "+15551234",
                alwaysMine = listOf("5551234"),
            ),
        )
        // A short always-mine fragment blocks nothing but its exact self.
        assertTrue(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.ALL,
                callerNumber = "+15550001111",
                alwaysMine = listOf("555"),
            ),
        )
    }

    @Test
    fun listedNumbersMatchAcrossNumberFormats() {
        assertTrue(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.LISTED,
                callerNumber = "+639171234567",
                listedNumbers = listOf("09171234567"),
            ),
        )
        assertFalse(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.UNKNOWN,
                callerNumber = "+639171234567",
                listedNumbers = listOf("09171234567"),
            ),
        )
    }

    @Test
    fun unknownNeverAutoAnswersASavedContact() {
        // IMP-142: a saved Contact must not be treated as an unknown number.
        assertFalse(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.UNKNOWN,
                callerNumber = "+15551234567",
                inContacts = true,
            ),
        )
        // Positively not in Contacts: admitted (even with no group rule).
        assertTrue(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.UNKNOWN,
                callerNumber = "+15551234567",
                inContacts = false,
            ),
        )
        // No Contacts check possible (null): plain not-listed behaviour.
        assertTrue(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.UNKNOWN,
                callerNumber = "+15551234567",
                inContacts = null,
            ),
        )
        // Listing still excludes under UNKNOWN regardless of Contacts.
        assertFalse(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.UNKNOWN,
                callerNumber = "+15551234567",
                listedRules = listOf("5551234567"),
                inContacts = false,
            ),
        )
        // LISTED/ALL semantics are unchanged by the Contacts gate.
        assertTrue(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.ALL,
                callerNumber = "+15551234567",
                inContacts = true,
            ),
        )
        assertFalse(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.LISTED,
                callerNumber = "+15551234567",
                inContacts = true,
            ),
        )
    }

    @Test
    fun shortListedRulesNeverMatchEveryone() {
        // IMP-142: 1–6 digit rules used to substring-match every caller;
        // now they list nobody (rules need ≥7 digits). A 7-digit suffix
        // rule still matches its tail.
        for (rule in listOf("5", "55", "555", "911", "123456")) {
            assertFalse(
                shouldAutoAnswer(
                    enabled = true,
                    who = AnswerPolicyStore.AutoAnswerWho.LISTED,
                    callerNumber = "+15550001111",
                    listedRules = listOf(rule),
                ),
                "rule=$rule must not list this caller",
            )
        }
        assertTrue(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.LISTED,
                callerNumber = "+15550001111",
                listedRules = listOf("0001111"),
            ),
        )
        // …and under UNKNOWN a short fragment no longer excludes anyone.
        assertTrue(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.UNKNOWN,
                callerNumber = "+15550001111",
                listedRules = listOf("555"),
            ),
        )
    }

    @Test
    fun whoIdsAndLabelsAreStable() {
        assertEquals("unknown", AnswerPolicyStore.AutoAnswerWho.UNKNOWN.id)
        assertEquals("listed", AnswerPolicyStore.AutoAnswerWho.LISTED.id)
        assertEquals("all", AnswerPolicyStore.AutoAnswerWho.ALL.id)
        assertEquals("none", AnswerPolicyStore.AutoAnswerWho.NONE.id)
        assertEquals("No one (always ring)", AnswerPolicyStore.AutoAnswerWho.NONE.label)
    }

    // IMP-180 (verify): contact-group rules — "Not in Contacts" admits
    // known-absent callers under UNKNOWN/LISTED; Favorites count as
    // listed; NONE/always-mine/withheld never admit by group.
    @Test
    fun contactGroupRules() {
        val notInContacts = AnswerPolicyStore.ContactGroupRule.NOT_IN_CONTACTS
        val favorites = AnswerPolicyStore.ContactGroupRule.FAVORITES
        // IDs/labels are stable (persisted in prefs).
        assertEquals("not_in_contacts", notInContacts.id)
        assertEquals("Not in Contacts", notInContacts.label)
        assertEquals("favorites", favorites.id)
        assertEquals("Favorites", favorites.label)
        // Not in Contacts: positively absent admits under LISTED/UNKNOWN.
        assertTrue(shouldAutoAnswer(enabled = true, who = AnswerPolicyStore.AutoAnswerWho.LISTED,
            callerNumber = "+15551234567", groupRules = setOf(notInContacts), inContacts = false))
        assertTrue(shouldAutoAnswer(enabled = true, who = AnswerPolicyStore.AutoAnswerWho.UNKNOWN,
            callerNumber = "+15551234567", groupRules = setOf(notInContacts), inContacts = false))
        // …but only when positively absent: saved contact or unknown check never admits by group.
        assertFalse(shouldAutoAnswer(enabled = true, who = AnswerPolicyStore.AutoAnswerWho.LISTED,
            callerNumber = "+15551234567", groupRules = setOf(notInContacts), inContacts = true))
        assertFalse(shouldAutoAnswer(enabled = true, who = AnswerPolicyStore.AutoAnswerWho.LISTED,
            callerNumber = "+15551234567", groupRules = setOf(notInContacts), inContacts = null))
        // Favorites count as listed (LISTED admits; UNKNOWN then excludes as listed).
        assertTrue(shouldAutoAnswer(enabled = true, who = AnswerPolicyStore.AutoAnswerWho.LISTED,
            callerNumber = "+15551234567", groupRules = setOf(favorites), isFavorite = true))
        assertFalse(shouldAutoAnswer(enabled = true, who = AnswerPolicyStore.AutoAnswerWho.LISTED,
            callerNumber = "+15551234567", groupRules = setOf(favorites), isFavorite = false))
        assertFalse(shouldAutoAnswer(enabled = true, who = AnswerPolicyStore.AutoAnswerWho.UNKNOWN,
            callerNumber = "+15551234567", groupRules = setOf(favorites), isFavorite = true))
        // NONE never admits by group; always-mine and withheld beat every group rule.
        assertFalse(shouldAutoAnswer(enabled = true, who = AnswerPolicyStore.AutoAnswerWho.NONE,
            callerNumber = "+15551234567", groupRules = setOf(notInContacts, favorites),
            inContacts = false, isFavorite = true))
        assertFalse(shouldAutoAnswer(enabled = true, who = AnswerPolicyStore.AutoAnswerWho.LISTED,
            callerNumber = "+15551234567", alwaysMine = listOf("+15551234567"),
            groupRules = setOf(notInContacts, favorites), inContacts = false, isFavorite = true))
        assertFalse(shouldAutoAnswer(enabled = true, who = AnswerPolicyStore.AutoAnswerWho.LISTED,
            callerNumber = null, groupRules = setOf(notInContacts, favorites),
            inContacts = false, isFavorite = true))
    }
}
