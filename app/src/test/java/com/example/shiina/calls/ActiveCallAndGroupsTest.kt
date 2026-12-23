package com.example.shiina.calls

import android.telecom.Call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-179/180 pure-logic tests: active-call labels + contact-group answer rules. */
class ActiveCallAndGroupsTest {

    @Test fun stateLabelsAreHonest() {
        assertEquals("Ringing", CallStateHolder.stateLabel(Call.STATE_RINGING))
        assertEquals("Active", CallStateHolder.stateLabel(Call.STATE_ACTIVE))
        assertEquals("On hold", CallStateHolder.stateLabel(Call.STATE_HOLDING))
        assertEquals("Dialing", CallStateHolder.stateLabel(Call.STATE_DIALING))
        assertEquals("Ended", CallStateHolder.stateLabel(Call.STATE_DISCONNECTED))
        assertEquals("State 999", CallStateHolder.stateLabel(999))
    }

    @Test fun connectedDurationCountsFromConnectOnly() {
        val call = CallStateHolder.LiveCall(
            telecomId = "t1",
            number = "5551234",
            direction = "incoming",
            state = Call.STATE_ACTIVE,
            startedAtMillis = 1_000,
            connectedAtMillis = 5_000,
        )
        assertEquals(0L, CallStateHolder.connectedDurationSeconds(call, nowMs = 5_000))
        assertEquals(60L, CallStateHolder.connectedDurationSeconds(call, nowMs = 65_000))
        // Not connected yet: 0, never negative from startedAt.
        val ringing = call.copy(connectedAtMillis = null, state = Call.STATE_RINGING)
        assertEquals(0L, CallStateHolder.connectedDurationSeconds(ringing, nowMs = 65_000))
        assertEquals("01:00", CallStateHolder.durationLabel(60))
        assertEquals("1:00:05", CallStateHolder.durationLabel(3605))
        assertEquals("00:00", CallStateHolder.durationLabel(0))
    }

    @Test fun groupRulesGateAutoAnswer() {
        val caller = "5551234567"
        // No group rules: existing behaviour intact.
        assertTrue(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.ALL,
                callerNumber = caller,
                groupRules = emptySet(),
            ),
        )
        // FAVORITES rule blocks a non-favorite caller under LISTED.
        assertFalse(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.LISTED,
                callerNumber = caller,
                listedRules = emptyList(),
                groupRules = setOf(AnswerPolicyStore.ContactGroupRule.FAVORITES),
                isFavorite = false,
            ),
        )
        assertTrue(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.LISTED,
                callerNumber = caller,
                listedRules = emptyList(),
                groupRules = setOf(AnswerPolicyStore.ContactGroupRule.FAVORITES),
                isFavorite = true,
            ),
        )
        // NOT_IN_CONTACTS under UNKNOWN answers strangers, not contacts.
        assertTrue(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.UNKNOWN,
                callerNumber = caller,
                groupRules = setOf(AnswerPolicyStore.ContactGroupRule.NOT_IN_CONTACTS),
                inContacts = false,
            ),
        )
        assertFalse(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.UNKNOWN,
                callerNumber = caller,
                listedRules = listOf("5551234567"),
                groupRules = setOf(AnswerPolicyStore.ContactGroupRule.NOT_IN_CONTACTS),
                inContacts = true,
            ),
        )
        // Withheld numbers are never auto-answered under any group rule.
        assertFalse(
            shouldAutoAnswer(
                enabled = true,
                who = AnswerPolicyStore.AutoAnswerWho.ALL,
                callerNumber = null,
                groupRules = AnswerPolicyStore.ContactGroupRule.entries.toSet(),
                inContacts = false,
                isFavorite = true,
            ),
        )
    }

    @Test fun groupRuleIdsRoundTrip() {
        for (rule in AnswerPolicyStore.ContactGroupRule.entries) {
            assertEquals(rule, AnswerPolicyStore.ContactGroupRule.entries.first { it.id == rule.id })
        }
    }
}
