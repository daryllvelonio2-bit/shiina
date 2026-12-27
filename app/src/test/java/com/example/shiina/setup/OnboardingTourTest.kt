package com.example.shiina.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-200 app aliases over the pure `:core` rules. The full rule tests
 * live in `:core` (`SamplePromptsTest`); this checks the app shell
 * delegates (same objects, same answers) instead of forking them.
 */
class OnboardingTourTest {

    @Test
    fun tourStepsAdvanceAndClamp() {
        assertEquals(1, OnboardingTour.nextStep(0))
        assertEquals(OnboardingTour.steps.lastIndex, OnboardingTour.nextStep(OnboardingTour.steps.lastIndex))
        assertTrue(OnboardingTour.isLast(OnboardingTour.steps.lastIndex))
        assertFalse(OnboardingTour.isLast(0))
    }

    @Test
    fun samplePromptsHideHelloAfterModelConfigured() {
        val before = SamplePrompts.visible(modelConfigured = false, dismissed = emptySet())
        assertTrue(before.any { it.key == "hello" })
        val after = SamplePrompts.visible(modelConfigured = true, dismissed = emptySet())
        assertTrue(after.none { it.key == "hello" })
        assertTrue(after.isNotEmpty())
    }

    @Test
    fun dismissedPromptsStayHidden() {
        val visible = SamplePrompts.visible(modelConfigured = false, dismissed = setOf("hello", "photo"))
        assertTrue(visible.none { it.key == "hello" || it.key == "photo" })
    }

    @Test
    fun categoriesAndGroupingDelegateToCore() {
        assertEquals(
            listOf("Control an app", "Browse & summarize", "Run in Linux sandbox", "Schedule a check"),
            SamplePrompts.categories,
        )
        val grouped = SamplePrompts.byCategory(SamplePrompts.all)
        assertEquals(SamplePrompts.categories, grouped.map { it.first }.take(4))
        assertTrue(SamplePrompts.needsModelHint(modelConfigured = false))
        assertFalse(SamplePrompts.needsModelHint(modelConfigured = true))
    }

    @Test
    fun tapGuidesToSetupWithoutModel() {
        assertEquals(
            com.example.shiina.core.chat.SamplePrompts.TapAction.GUIDE_TO_MODEL_SETUP,
            SamplePrompts.onTap(modelConfigured = false),
        )
        assertEquals(
            com.example.shiina.core.chat.SamplePrompts.TapAction.FILL_COMPOSER,
            SamplePrompts.onTap(modelConfigured = true),
        )
    }
}
