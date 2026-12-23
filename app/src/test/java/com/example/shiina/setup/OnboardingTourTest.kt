package com.example.shiina.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
