package com.example.shiina.tasks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure half of [BlanksEngine] (P90): parsing, distinct
 * fields, fill-or-nothing, cursor offsets and the plain rendering. The
 * engine does no I/O, so nothing here needs Android.
 */
class BlanksEngineTest {

    @Test
    fun parseFindsDistinctFieldsInFirstSeenOrder() {
        val parsed = BlanksEngine.parse("Book {{city}} on {{date}}, then {{city}} again")
        assertEquals(listOf("city", "date"), parsed.fields)
        assertEquals(2, parsed.distinctCount)
        assertFalse(parsed.overLimit)
        assertEquals(3, parsed.occurrences.size)
        assertEquals(listOf(0, 1, 0), parsed.occurrences.map { it.fieldIndex })
    }

    @Test
    fun parseTrimsSpacedNamesAndSharesTheTrimmedField() {
        val parsed = BlanksEngine.parse("Hi {{ name }} / {{name}}")
        assertEquals(listOf("name"), parsed.fields)
        assertEquals(2, parsed.occurrences.size)
    }

    @Test
    fun parseIgnoresBlankMalformedAndOverlongMarkers() {
        // {{ }} is blank after trim; {{unclosed has no close; the 41-char name
        // exceeds the {1,40} marker regex, so none of them is a blank.
        val template = "A {{ }} B {{unclosed C {{" + "x".repeat(41) + "}} D {{ok}}"
        assertEquals(listOf("ok"), BlanksEngine.fields(template))
    }

    @Test
    fun validNameAppliesLengthAndCharacterRules() {
        assertTrue(BlanksEngine.validName("city"))
        assertTrue(BlanksEngine.validName("  city  "))
        assertTrue(BlanksEngine.validName("x".repeat(40)))
        assertFalse(BlanksEngine.validName(""))
        assertFalse(BlanksEngine.validName("   "))
        assertFalse(BlanksEngine.validName("x".repeat(41)))
        assertFalse(BlanksEngine.validName("a{b"))
        assertFalse(BlanksEngine.validName("a}b"))
        assertFalse(BlanksEngine.validName("a\nb"))
    }

    @Test
    fun twelfthDistinctFieldIsAllowedThirteenthIsOverLimit() {
        val atLimit = (1..12).joinToString(" ") { "{{f$it}}" }
        val overLimit = (1..13).joinToString(" ") { "{{f$it}}" }
        assertFalse(BlanksEngine.parse(atLimit).overLimit)
        assertTrue(BlanksEngine.parse(overLimit).overLimit)
        assertEquals(13, BlanksEngine.parse(overLimit).distinctCount)
    }

    @Test
    fun fillSubstitutesTrimmedValuesForEveryOccurrence() {
        val filled = BlanksEngine.fill(
            "Book {{city}} on {{date}}, then {{city}} again",
            mapOf("city" to "  Manila ", "date" to "Friday"),
        )
        assertEquals("Book Manila on Friday, then Manila again", filled)
    }

    @Test
    fun fillReturnsNullInsteadOfAPartialResult() {
        assertNull(BlanksEngine.fill("{{a}} and {{b}}", mapOf("a" to "1")))
        assertNull(BlanksEngine.fill("{{a}} and {{b}}", mapOf("a" to "1", "b" to "  ")))
        assertNull(BlanksEngine.fill("{{a}}", emptyMap()))
    }

    @Test
    fun fillReturnsNullWhenOverTheFieldLimitEvenWithAllValues() {
        val template = (1..13).joinToString(" ") { "{{f$it}}" }
        val values = (1..13).associate { "f$it" to "v$it" }
        assertNull(BlanksEngine.fill(template, values))
    }

    @Test
    fun fillWithoutBlanksReturnsTheTemplateUnchanged() {
        assertEquals("no blanks here", BlanksEngine.fill("no blanks here", emptyMap()))
        assertFalse(BlanksEngine.hasBlanks("no blanks here"))
        assertTrue(BlanksEngine.hasBlanks("one {{here}}"))
    }

    @Test
    fun fillNeverMutatesTheTemplateString() {
        val template = "Hi {{name}}"
        BlanksEngine.fill(template, mapOf("name" to "Ana"))
        assertEquals("Hi {{name}}", template)
    }

    @Test
    fun cursorOffsetForFieldPointsAtTheFilledValueStart() {
        val template = "Book {{city}} on {{date}}"
        val values = mapOf("city" to "Manila", "date" to "Friday")
        // "Book " (5) then Manila starts; "Book Manila on " (15) then Friday.
        assertEquals(5, BlanksEngine.cursorOffsetForField(template, values, 0))
        assertEquals(15, BlanksEngine.cursorOffsetForField(template, values, 1))
    }

    @Test
    fun cursorOffsetForFieldIsMinusOneWhenAnEarlierValueIsMissing() {
        val template = "Book {{city}} on {{date}}"
        assertEquals(-1, BlanksEngine.cursorOffsetForField(template, mapOf("date" to "Friday"), 1))
        assertEquals(-1, BlanksEngine.cursorOffsetForField(template, mapOf("city" to "Manila"), 5))
        assertEquals(-1, BlanksEngine.cursorOffsetForField("no blanks", emptyMap(), 0))
    }

    @Test
    fun templateCursorForFieldPointsAtTheMarker() {
        val template = "Book {{city}} on {{date}}"
        assertEquals(5, BlanksEngine.templateCursorForField(template, 0))
        assertEquals(17, BlanksEngine.templateCursorForField(template, 1))
        assertEquals(-1, BlanksEngine.templateCursorForField(template, 9))
    }

    @Test
    fun plainRendersBlanksAsBracketedNames() {
        assertEquals(
            "Book [city] on [date], then [city] again",
            BlanksEngine.plain("Book {{city}} on {{date}}, then {{city}} again"),
        )
        assertEquals("nothing", BlanksEngine.plain("nothing"))
    }

    // IMP-103: Fill (row tap) only drafts; Run (fill-for-run) executes.
    // A blank filled text never runs, even from the Run action.
    @Test
    fun resolveFillOutcomeSplitsDraftFromRunNow() {
        assertEquals(FillOutcome.DraftOnly, resolveFillOutcome(fillForRun = false, filledText = "Book Manila"))
        assertEquals(FillOutcome.RunNow, resolveFillOutcome(fillForRun = true, filledText = "Book Manila"))
        assertEquals(FillOutcome.DraftOnly, resolveFillOutcome(fillForRun = true, filledText = "  "))
    }

    // IMP-167: inline tab-jumping. Ranges are the full {{marker}} span;
    // stepping uses the caret end forward / caret start backward so a
    // caret sitting on a blank's edge moves to the neighbouring blank.
    @Test
    fun nextBlankStepsForwardAndWraps() {
        val text = "Book {{city}} on {{date}}"
        // "Book " (0..4), {{city}} (5..12), " on " then {{date}} (17..24).
        assertEquals(5..12, BlanksEngine.nextBlank(text, caret = 0, wrap = true))
        assertEquals(17..24, BlanksEngine.nextBlank(text, caret = 5, wrap = true))
        assertEquals(5..12, BlanksEngine.nextBlank(text, caret = 17, wrap = true))
        assertEquals(null, BlanksEngine.nextBlank(text, caret = 17, wrap = false))
        assertEquals(null, BlanksEngine.nextBlank("no blanks", caret = 0, wrap = true))
        assertEquals(null, BlanksEngine.nextBlank("", caret = 0, wrap = true))
    }

    @Test
    fun prevBlankStepsBackwardAndWraps() {
        val text = "Book {{city}} on {{date}}"
        assertEquals(17..24, BlanksEngine.prevBlank(text, caret = text.length, wrap = true))
        assertEquals(5..12, BlanksEngine.prevBlank(text, caret = 17, wrap = true))
        assertEquals(17..24, BlanksEngine.prevBlank(text, caret = 5, wrap = true))
        assertEquals(null, BlanksEngine.prevBlank(text, caret = 5, wrap = false))
        assertEquals(null, BlanksEngine.prevBlank("no blanks", caret = 3, wrap = true))
    }

    @Test
    fun nextAndPrevBlankClampOutOfRangeCarets() {
        val text = "{{a}} and {{b}}"
        assertEquals(0..4, BlanksEngine.nextBlank(text, caret = -10, wrap = false))
        assertEquals(10..14, BlanksEngine.prevBlank(text, caret = 999, wrap = false))
        assertEquals(null, BlanksEngine.nextBlank(text, caret = 999, wrap = false))
        assertEquals(null, BlanksEngine.prevBlank(text, caret = -10, wrap = false))
    }
}
