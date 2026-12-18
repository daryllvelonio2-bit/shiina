package com.example.shiina.tasks

import org.junit.Assert.assertTrue
import org.junit.Test

class PlanAskShiinaPromptTest {

    @Test
    fun promptTellsShiinaToCreateThePlanAndCarriesTheDescription() {
        val prompt = askShiinaPlanPrompt("  Every weekday at 9:00, check my tasks  ")
        assertTrue(prompt.contains("schedule_task tool (op=create)"))
        assertTrue(prompt.endsWith("Plan I want: Every weekday at 9:00, check my tasks"))
        assertTrue(prompt.contains("fixed reminder"))
    }
}
