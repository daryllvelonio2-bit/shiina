package com.example.shiina.core.safety.gate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyPolicies190Test {
    private val policies = SafetyPolicies(
        listOf(
            SafetyRule("com.google.android.gm", null, SafetyRuleAction.ALWAYS_ASK),
            SafetyRule("com.google.android.keep", null, SafetyRuleAction.AUTO_ALLOW),
            SafetyRule("*", "pay", SafetyRuleAction.AUTO_ALLOW),
        ),
    )

    @Test fun resolutionByAppAndAction() {
        assertEquals(SafetyRuleAction.ALWAYS_ASK, policies.resolve("com.google.android.gm", "send"))
        assertEquals(SafetyRuleAction.AUTO_ALLOW, policies.resolve("com.google.android.keep", "send"))
        assertEquals(SafetyRuleAction.DEFAULT, SafetyPolicies.EMPTY.resolve("com.example.any", "send"))
        // An exact app+action rule beats a per-app rule.
        val layered = SafetyPolicies(
            listOf(
                SafetyRule("com.example.app", null, SafetyRuleAction.ALWAYS_ASK),
                SafetyRule("com.example.app", "send", SafetyRuleAction.AUTO_ALLOW),
            ),
        )
        assertEquals(SafetyRuleAction.AUTO_ALLOW, layered.resolve("com.example.app", "send"))
        assertEquals(SafetyRuleAction.ALWAYS_ASK, layered.resolve("com.example.app", "delete"))
    }

    @Test fun paymentAndIrreversibleNeverAutoAllowed() {
        assertFalse(policies.autoAllows("com.google.android.keep", "pay", payment = true, irreversible = true))
        assertFalse(policies.autoAllows("com.google.android.keep", "delete", payment = false, irreversible = true))
        assertTrue(policies.autoAllows("com.google.android.keep", "send", payment = false, irreversible = false))
        assertFalse(policies.autoAllows("com.other.app", "pay", payment = true, irreversible = false))
    }

    @Test fun lineCodecRoundTrips() {
        val text = policies.encode()
        assertEquals(policies, SafetyPolicies.parse(text))
        assertEquals(SafetyPolicies.EMPTY, SafetyPolicies.parse(null))
        assertEquals(SafetyPolicies.EMPTY, SafetyPolicies.parse("garbage line"))
        val decoded = SafetyPolicies.codecDecode(SafetyPolicies.codecEncode(policies))
        assertEquals(policies, decoded)
    }

    // IMP-190 verify: DEFAULT rules survive the line codec (explicit reset
    // to global mode) and win by specificity over broader rules; on a
    // specificity tie the last declared rule wins.
    @Test fun defaultRulesSurviveCodecAndWinBySpecificity() {
        val withDefault = SafetyPolicies(
            listOf(
                SafetyRule("com.gmail", null, SafetyRuleAction.DENY),
                SafetyRule("com.gmail", "send", SafetyRuleAction.DEFAULT),
            ),
        )
        assertEquals(SafetyRuleAction.DEFAULT, withDefault.resolve("com.gmail", "send"))
        assertEquals(SafetyRuleAction.DENY, withDefault.resolve("com.gmail", "delete"))
        assertEquals(withDefault, SafetyPolicies.parse(withDefault.encode()))
        val tied = SafetyPolicies(
            listOf(
                SafetyRule("com.gmail", null, SafetyRuleAction.DENY),
                SafetyRule("com.gmail", null, SafetyRuleAction.ALWAYS_ASK),
            ),
        )
        assertEquals(SafetyRuleAction.ALWAYS_ASK, tied.resolve("com.gmail", "send"))
    }

    @Test fun denyResolvesBySpecificityAndRoundTrips() {
        val withDeny = SafetyPolicies(
            listOf(
                SafetyRule("com.bank", null, SafetyRuleAction.DENY),
                SafetyRule("com.bank", "send", SafetyRuleAction.ALWAYS_ASK),
                SafetyRule("com.notes", null, SafetyRuleAction.AUTO_ALLOW),
            ),
        )
        assertTrue(withDeny.deny("com.bank", "delete"))
        assertFalse(withDeny.deny("com.bank", "send"))
        assertEquals(SafetyRuleAction.ALWAYS_ASK, withDeny.resolve("com.bank", "send"))
        assertFalse(withDeny.deny("com.notes", "send"))
        assertEquals(withDeny, SafetyPolicies.parse(withDeny.encode()))
        assertTrue(SafetyPolicies.codecDecode(SafetyPolicies.codecEncode(withDeny)).deny("com.bank", "pay"))
    }
}
