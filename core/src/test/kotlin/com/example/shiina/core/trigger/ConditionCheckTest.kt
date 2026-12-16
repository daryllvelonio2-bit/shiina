package com.example.shiina.core.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** P240: condition-check outcome parsing + afterCheck fire/cooldown/baseline rules + history carry-over. */
class ConditionCheckTest {

    private fun def(
        conditionGoal: String? = "price dropped",
        notifyWhen: ConditionNotify = ConditionNotify.BecomesMet,
        cooldownMs: Long? = null,
        lastConditionMet: Boolean? = null,
        lastFiredAtMs: Long? = null,
        baselineValue: String? = null,
        baselineAtMs: Long? = null,
        reminderText: String? = null,
    ) = TriggerDefinition(
        id = "t1", threadId = "c1", goal = "goal", nextAtMs = 60_000,
        conditionGoal = conditionGoal, notifyWhen = notifyWhen, cooldownMs = cooldownMs,
        lastConditionMet = lastConditionMet, lastFiredAtMs = lastFiredAtMs,
        baselineValue = baselineValue, baselineAtMs = baselineAtMs, reminderText = reminderText,
    )

    // ---- ConditionOutcome.parse ----

    @Test fun parseValidMetWithValue() {
        val out = ConditionOutcome.parse("{\"met\":true,\"evidence\":\"ok\",\"value\":\"  ¥620  \"}")
        val checked = out as ConditionOutcome.Checked
        assertTrue(checked.met)
        assertEquals("ok", checked.evidence)
        assertEquals("¥620", checked.value)
    }

    @Test fun parseFencedJson() {
        val out = ConditionOutcome.parse("```json\n{\"met\":false}\n```")
        assertEquals(ConditionOutcome.Checked(false, null, null), out)
    }

    @Test fun parseMissingMetIsError() {
        assertTrue(ConditionOutcome.parse("{\"evidence\":\"x\"}") is ConditionOutcome.Error)
    }

    @Test fun parseStringMetIsError() {
        assertTrue(ConditionOutcome.parse("{\"met\":\"true\"}") is ConditionOutcome.Error)
    }

    @Test fun parseGarbageIsError() {
        assertTrue(ConditionOutcome.parse("not json at all") is ConditionOutcome.Error)
        assertTrue(ConditionOutcome.parse("") is ConditionOutcome.Error)
    }

    @Test fun parseNumericAndBooleanValuesBecomeText() {
        val num = ConditionOutcome.parse("{\"met\":true,\"value\":620}") as ConditionOutcome.Checked
        assertEquals("620", num.value)
        val bool = ConditionOutcome.parse("{\"met\":false,\"value\":true}") as ConditionOutcome.Checked
        assertEquals("true", bool.value)
    }

    @Test fun parseNullValueIsNull() {
        val out = ConditionOutcome.parse("{\"met\":true,\"value\":null}") as ConditionOutcome.Checked
        assertNull(out.value)
    }

    @Test fun parseValueWhitespaceCollapsedAndFormatCharsRemoved() {
        val out = ConditionOutcome.parse("{\"met\":true,\"value\":\"a\\n\\tb\\u200Bc\"}") as ConditionOutcome.Checked
        assertEquals("a bc", out.value)
    }

    @Test fun parseValueBlankBecomesNull() {
        val out = ConditionOutcome.parse("{\"met\":true,\"value\":\"   \"}") as ConditionOutcome.Checked
        assertNull(out.value)
    }

    @Test fun parseValueAndEvidenceTruncatedByCodePoints() {
        val long = "x".repeat(100)
        val out = ConditionOutcome.parse("{\"met\":true,\"value\":\"$long\",\"evidence\":\"${"e".repeat(600)}\"}")
            as ConditionOutcome.Checked
        assertEquals(ConditionOutcome.VALUE_MAX, out.value!!.length)
        assertEquals(500, out.evidence!!.length)
    }

    @Test fun notifyOfWire() {
        assertEquals(ConditionNotify.BecomesMet, ConditionNotify.ofWire("becomes_met"))
        assertEquals(ConditionNotify.EachTimeMet, ConditionNotify.ofWire("each_time_met"))
        assertNull(ConditionNotify.ofWire("bogus"))
    }

    // ---- afterCheck ----

    @Test fun firstMetFiresAndSeedsBaseline() {
        val d = def().afterCheck(ConditionOutcome.Checked(true, "ev", "v1"), nowMs = 120_000)
        assertTrue(d.fire)
        assertNull(d.reason)
        assertEquals(true, d.next.lastConditionMet)
        assertEquals(120_000L, d.next.lastFiredAtMs)
        assertEquals("v1", d.next.baselineValue)
        assertEquals(120_000L, d.next.baselineAtMs)
        assertEquals("v1", d.next.lastValue)
    }

    @Test fun alreadyMetIsUnchangedForBecomesMet() {
        val before = def(lastConditionMet = true, lastFiredAtMs = 50_000, baselineValue = "v0", baselineAtMs = 5)
        val d = before.afterCheck(ConditionOutcome.Checked(true, "ev"), nowMs = 120_000)
        assertFalse(d.fire)
        assertEquals(CONDITION_UNCHANGED, d.reason)
        assertEquals(true, d.next.lastConditionMet)
        assertEquals(50_000L, d.next.lastFiredAtMs)
        assertEquals("v0", d.next.baselineValue)
    }

    @Test fun eachTimeMetFiresAgain() {
        val before = def(notifyWhen = ConditionNotify.EachTimeMet, lastConditionMet = true, lastFiredAtMs = 60_000)
        val d = before.afterCheck(ConditionOutcome.Checked(true, null), nowMs = 120_000)
        assertTrue(d.fire)
        assertEquals(120_000L, d.next.lastFiredAtMs)
    }

    @Test fun notMetRecordsReasonAndSeedsBaseline() {
        val d = def().afterCheck(ConditionOutcome.Checked(false, null, "v9"), nowMs = 10_000)
        assertFalse(d.fire)
        assertEquals(CONDITION_NOT_MET, d.reason)
        assertEquals(false, d.next.lastConditionMet)
        assertEquals("v9", d.next.baselineValue)
        assertEquals(10_000L, d.next.baselineAtMs)
        assertEquals("v9", d.next.lastValue)
    }

    @Test fun cooldownBlocksButKeepsState() {
        val before = def(
            notifyWhen = ConditionNotify.EachTimeMet, cooldownMs = 60_000,
            lastConditionMet = true, lastFiredAtMs = 100_000, baselineValue = "v0", baselineAtMs = 5,
        )
        val d = before.afterCheck(ConditionOutcome.Checked(true, null, "v1"), nowMs = 120_000)
        assertFalse(d.fire)
        assertEquals(CONDITION_COOLDOWN, d.reason)
        assertEquals(100_000L, d.next.lastFiredAtMs)
        assertEquals(true, d.next.lastConditionMet)
        assertEquals("v0", d.next.baselineValue)
        assertEquals("v1", d.next.lastValue)
    }

    @Test fun cooldownExpiredFires() {
        val before = def(
            notifyWhen = ConditionNotify.EachTimeMet, cooldownMs = 60_000,
            lastConditionMet = true, lastFiredAtMs = 100_000,
        )
        val d = before.afterCheck(ConditionOutcome.Checked(true, null), nowMs = 170_000)
        assertTrue(d.fire)
        assertEquals(170_000L, d.next.lastFiredAtMs)
    }

    @Test fun slotBeforeLastFiredDoesNotMoveLastFiredBack() {
        val before = def(lastFiredAtMs = 100_000)
        val d = before.afterCheck(ConditionOutcome.Checked(true, null), nowMs = 100_000, slotMs = 50_000)
        assertTrue(d.fire)
        assertEquals(100_000L, d.next.lastFiredAtMs)
    }

    @Test fun clockRollbackEndsCooling() {
        val before = def(
            notifyWhen = ConditionNotify.EachTimeMet, cooldownMs = 60_000,
            lastConditionMet = true, lastFiredAtMs = 100_000,
        )
        val d = before.afterCheck(ConditionOutcome.Checked(true, null), nowMs = 50_000)
        assertTrue(d.fire)
        assertEquals(50_000L, d.next.lastFiredAtMs)
    }

    @Test fun fireWithoutValueKeepsBaseline() {
        val before = def(baselineValue = "v0", baselineAtMs = 5)
        val d = before.afterCheck(ConditionOutcome.Checked(true, null), nowMs = 10_000)
        assertTrue(d.fire)
        assertEquals("v0", d.next.baselineValue)
        assertEquals(5L, d.next.baselineAtMs)
        assertNull(d.next.lastValue)
    }

    // ---- revertFire ----

    @Test fun revertFireRestoresBeforeState() {
        val before = def(baselineValue = "v0", baselineAtMs = 5, lastFiredAtMs = 7, lastConditionMet = true)
        val fired = before.afterCheck(ConditionOutcome.Checked(true, null, "v1"), nowMs = 20_000).next
        val reverted = fired.revertFire(before)
        assertEquals(false, reverted.lastConditionMet)
        assertEquals(7L, reverted.lastFiredAtMs)
        assertEquals("v0", reverted.baselineValue)
        assertEquals(5L, reverted.baselineAtMs)
    }

    @Test fun revertFireKeepsSeededBaselineWhenBeforeHadNone() {
        val before = def()
        val fired = before.afterCheck(ConditionOutcome.Checked(true, null, "v9"), nowMs = 20_000).next
        val reverted = fired.revertFire(before)
        assertEquals("v9", reverted.baselineValue)
        assertEquals(20_000L, reverted.baselineAtMs)
    }

    // ---- withConditionHistoryFrom ----

    @Test fun historyKeptWhenRuleUnchanged() {
        val prev = def(
            lastConditionMet = true, lastFiredAtMs = 4, baselineValue = "b", baselineAtMs = 3,
            cooldownMs = 1_000,
        ).copy(lastValue = "a")
        val edited = def(cooldownMs = 1_000).withConditionHistoryFrom(prev)
        assertEquals(true, edited.lastConditionMet)
        assertEquals("a", edited.lastValue)
        assertEquals("b", edited.baselineValue)
        assertEquals(3L, edited.baselineAtMs)
        assertEquals(4L, edited.lastFiredAtMs)
    }

    @Test fun historyDroppedWhenConditionChanges() {
        val prev = def(
            lastConditionMet = true, lastFiredAtMs = 4, baselineValue = "b", baselineAtMs = 3,
            cooldownMs = 1_000,
        ).copy(lastValue = "a")
        val edited = def(conditionGoal = "other condition", cooldownMs = 1_000).withConditionHistoryFrom(prev)
        assertNull(edited.lastConditionMet)
        assertNull(edited.lastValue)
        assertNull(edited.baselineValue)
        assertNull(edited.baselineAtMs)
        assertNull(edited.lastFiredAtMs)
    }

    // ---- conditionCheckGoal ----

    @Test fun checkGoalNullWithoutCondition() {
        assertNull(def(conditionGoal = null).conditionCheckGoal(ZoneId.of("UTC")))
    }

    @Test fun checkGoalWithoutBaselineAsksForSeedValue() {
        val goal = def().conditionCheckGoal(ZoneId.of("UTC"))!!
        assertTrue(goal.contains("price dropped"))
        assertTrue(goal.contains("No baseline yet"))
        assertTrue(goal.contains("\"met\":true or false"))
    }

    @Test fun checkGoalWithBaselineShowsValueAndTime() {
        val goal = def(baselineValue = "v0", baselineAtMs = 0).conditionCheckGoal(ZoneId.of("UTC"))!!
        assertTrue(goal.contains("Baseline (value when"))
        assertTrue(goal.contains("v0"))
        assertTrue(goal.contains("1970-01-01T00:00:00Z"))
    }
}
