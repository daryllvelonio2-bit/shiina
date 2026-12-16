package com.example.shiina.core.agent

import com.example.shiina.core.learn.knowledge.GuideInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class GuideRecommenderTest {
    /** Each skill's description in the index is first truncated to 199 units: when the cut lands mid-emoji, back off one unit and never end on a lone surrogate. */
    @Test fun anIndexedDescriptionIsNotCutInsideAnEmoji() {
        val long = GuideInfo("skill", "s", "S", "d".repeat(198) + "🎉ed", emptyList(), emptyList(), emptyList())
        assertEquals("- skill:s(S):" + "d".repeat(198) + "…", GuideRecommender.skillLines(listOf(long), budget = 10_000))
    }
}
