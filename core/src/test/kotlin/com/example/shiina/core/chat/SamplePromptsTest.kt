package com.example.shiina.core.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-200 pure rules: the sample-prompts gallery and tour steps.
 * No Android, no composer — visibility, categories, dismiss, guidance.
 */
class SamplePromptsTest {

    @Test
    fun galleryCoversTheFourNamedCategories() {
        assertEquals(
            listOf("Control an app", "Browse & summarize", "Run in Linux sandbox", "Schedule a check"),
            SamplePrompts.categories,
        )
        val cats = SamplePrompts.all.map { it.category }.toSet()
        for (c in SamplePrompts.categories) assertTrue("missing category $c", c in cats)
        // Every chip previews a capability even before paid APIs: sending
        // needs a model, so every gallery prompt flags it.
        assertTrue(SamplePrompts.all.all { it.needsModelSetup })
        assertTrue(SamplePrompts.all.all { it.prompt.isNotBlank() && it.title.isNotBlank() })
    }

    @Test
    fun tourStepsAdvanceAndClamp() {
        assertEquals(1, SamplePrompts.nextStep(0))
        assertEquals(
            SamplePrompts.steps.lastIndex,
            SamplePrompts.nextStep(SamplePrompts.steps.lastIndex),
        )
        assertTrue(SamplePrompts.isLast(SamplePrompts.steps.lastIndex))
        assertFalse(SamplePrompts.isLast(0))
        assertTrue(SamplePrompts.steps.isNotEmpty())
        assertTrue(SamplePrompts.steps.all { it.title.isNotBlank() && it.body.isNotBlank() })
    }

    @Test
    fun helloHidesAfterModelConfiguredButGalleryStays() {
        val before = SamplePrompts.visible(modelConfigured = false, dismissed = emptySet())
        assertTrue(before.any { it.key == "hello" })
        val after = SamplePrompts.visible(modelConfigured = true, dismissed = emptySet())
        assertTrue(after.none { it.key == "hello" })
        // Capability previews stay visible after setup (not setup-only).
        assertTrue(after.any { it.category == "Control an app" })
        assertTrue(after.any { it.category == "Browse & summarize" })
        assertTrue(after.any { it.category == "Run in Linux sandbox" })
        assertTrue(after.any { it.category == "Schedule a check" })
    }

    @Test
    fun perCategoryCapKeepsOnePerGroupByDefault() {
        val visible = SamplePrompts.visible(modelConfigured = false, dismissed = emptySet())
        val counts = visible.groupingBy { it.category }.eachCount()
        assertTrue(counts.values.all { it == 1 })
        // Uncapped shows every non-dismissed prompt.
        val uncapped = SamplePrompts.visible(
            modelConfigured = false, dismissed = emptySet(), perCategory = 0,
        )
        assertEquals(SamplePrompts.all.size, uncapped.size)
    }

    @Test
    fun dismissedPromptsStayHidden() {
        val visible = SamplePrompts.visible(
            modelConfigured = false, dismissed = setOf("hello", "photo"),
        )
        assertTrue(visible.none { it.key == "hello" || it.key == "photo" })
        assertEquals("dismissed-hello", SamplePrompts.dismissedKey("hello"))
    }

    @Test
    fun byCategoryPreservesNamedOrder() {
        val grouped = SamplePrompts.byCategory(SamplePrompts.all)
        val names = grouped.map { it.first }
        // Named categories first, in declared order; "Chat" (unnamed) last.
        assertEquals(
            listOf("Control an app", "Browse & summarize", "Run in Linux sandbox", "Schedule a check", "Chat"),
            names,
        )
        assertTrue(grouped.all { it.second.isNotEmpty() })
    }

    @Test
    fun tapGuidesToSetupWithoutModelAndFillsWithOne() {
        assertEquals(
            SamplePrompts.TapAction.GUIDE_TO_MODEL_SETUP,
            SamplePrompts.onTap(modelConfigured = false),
        )
        assertEquals(
            SamplePrompts.TapAction.FILL_COMPOSER,
            SamplePrompts.onTap(modelConfigured = true),
        )
        assertTrue(SamplePrompts.needsModelHint(modelConfigured = false))
        assertFalse(SamplePrompts.needsModelHint(modelConfigured = true))
    }
}
