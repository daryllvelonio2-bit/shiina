package com.example.shiina.core.chat

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The empty chat's example rule, pinned without a phone: scene spread, topping up, and scene-less entries. */
class EmptyIdeasTest {
    private data class Chip(val key: String, val scene: String? = null)

    @Test fun wantsADifferentSceneEachTime() {
        val library = listOf(
            Chip("food-1", "food"), Chip("food-2", "food"), Chip("shop", "shop"), Chip("go", "go"),
        )
        val picked = EmptyIdeas.pick(library, Random(1), 3, { it.scene }) { error("the library fills the list") }
        assertEquals(3, picked.size)
        assertEquals(3, picked.mapNotNull { it.scene }.toSet().size)
    }

    @Test fun repeatsASceneOnlyWhenNothingElseIsLeft() {
        val library = listOf(Chip("a", "food"), Chip("b", "food"))
        val picked = EmptyIdeas.pick(library, Random(2), 3, { it.scene }) { emptyList() }
        assertEquals(2, picked.size)
        assertEquals(2, picked.map { it.key }.toSet().size)
    }

    @Test fun fillerTopsUpTheRestInRandomOrder() {
        val library = listOf(Chip("a", "food"))
        val filler = listOf(Chip("maps"), Chip("camera"), Chip("sms"), Chip("dark"))
        val picked = EmptyIdeas.pick(library, Random(0), 3, { it.scene }) { filler }
        assertEquals(3, picked.size)
        // The library entry comes first; the two filler entries are distinct and from the filler.
        assertEquals("a", picked.first().key)
        assertEquals(2, picked.drop(1).map { it.key }.toSet().size)
        assertTrue(picked.drop(1).all { it in filler })
    }

    @Test fun sceneLessEntriesDoNotBlockEachOther() {
        val library = listOf(Chip("x"), Chip("y"), Chip("z"))
        val picked = EmptyIdeas.pick(library, Random(3), 3, { it.scene }) { emptyList() }
        assertEquals(3, picked.size)
    }

    @Test fun nothingToOfferIsAnEmptyList() {
        assertEquals(0, EmptyIdeas.pick(emptyList<Chip>(), Random(4), 3, { it.scene }) { emptyList() }.size)
    }
}