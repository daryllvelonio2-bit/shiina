package com.example.shiina.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M25 — the row trailing-width rule (upstream `RowTrailingWidthTest`, which is an instrumented
 * Compose test upstream). Shiina's `:app` has no Compose UI-test dependency (and this change adds
 * no dependencies), so the same two cases are pinned against the pure width rule [rowTrailingWidths]
 * that [RowSlots] measures with:
 *
 *  - a short title next to a long value must leave the value all the width it asks for, and
 *  - a long title next to a long value must cap the value at 52% of the row and keep the title
 *    at least 40% of it (never squeezing the title out).
 */
class RowTrailingWidthTest {

    /** 360dp row, 16dp padding on both sides, no icon: the width the slots share. */
    private val rowWidth = 328
    private val gap = 14

    @Test fun shortTitleLeavesTheValueAllTheRoomItNeeds() {
        val valueNeed = 96 // "0.1.62 available" at the value style
        val titleNeed = 60 // "About Shiina"
        val slots = rowTrailingWidths(rowWidth, gap, titleNeed, valueNeed)
        assertEquals("the value must keep every character it asks for", valueNeed, slots.trailing)
        assertEquals("the title takes the rest", rowWidth - valueNeed - gap, slots.title)
        assertTrue("the title still fits beside the value", slots.title >= titleNeed)
    }

    @Test fun longTitleAndLongValueEachGiveWay() {
        val titleNeed = 320 // a long settings title that does not fit beside the value
        val valueNeed = 240
        val slots = rowTrailingWidths(rowWidth, gap, titleNeed, valueNeed)
        assertTrue("the value must not take more than half the row: ${slots.trailing} / $rowWidth", slots.trailing <= rowWidth * 0.52f)
        assertTrue("the title must not be squeezed out: ${slots.title} / $rowWidth", slots.title >= rowWidth * 0.4f)
        assertEquals("both slots and the gap fill the row", rowWidth, slots.trailing + gap + slots.title)
    }

    @Test fun emptyTrailingTakesNoSpaceOrGap() {
        val slots = rowTrailingWidths(rowWidth, gap, titleNeed = 100, trailNeed = 0)
        assertEquals(0, slots.trailing)
        assertEquals("an empty trailing slot leaves the whole row to the title", rowWidth, slots.title)
    }

    @Test fun chevronOnlyTrailingKeepsItsGap() {
        val slots = rowTrailingWidths(rowWidth, gap, titleNeed = 100, trailNeed = 16)
        assertEquals(16, slots.trailing)
        assertEquals(rowWidth - 16 - gap, slots.title)
    }
}