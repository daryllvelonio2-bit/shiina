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
        assertTrue(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.LISTED,
                callerNumber = "+1 555 0100 999",
                listedRules = rules,
            ),
        )
        assertTrue(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.LISTED,
                callerNumber = "+442071234567",
                listedRules = rules,
            ),
        )
        assertFalse(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.LISTED,
                callerNumber = "+15550001111",
                listedRules = rules,
            ),
        )
        // A blank rule must not match everybody via contains("").
        assertFalse(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.LISTED,
                callerNumber = "+15550001111",
                listedRules = listOf(""),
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
}
