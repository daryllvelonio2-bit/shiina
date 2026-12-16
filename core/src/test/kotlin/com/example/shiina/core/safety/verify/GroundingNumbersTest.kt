package com.example.shiina.core.safety.verify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroundingNumbersTest {
    // Recorded run (Douban Top250, first five): in the evidence the 5 in “5 Million Dollar Baby” is the list number at the start of the quote, and the word after it is the title, not a magnitude
    private val douban = listOf(
        "1",
        "The Shawshank Redemption [playable]",
        "Director: Frank Darabont Cast: Tim Robbins /...",
        "1994 / USA / Crime Drama",
        "9.7 3353028 ratings",
        "Hope makes you free.",
        "2",
        "Farewell My Concubine [playable]",
        "Director: Chen Kaige Cast: Leslie Cheung / Zhang Fengyi...",
        "1993 / China Hong Kong / Drama Romance",
        "9.6 2461563 ratings",
        "A peerless beauty.",
        "3",
        "Titanic [playable]",
        "Director: James Cameron Cast: Leonardo DiCaprio...",
        "1997 / USA / Drama Romance Disaster",
        "9.5 2539108 ratings",
        "What is lost is eternal.",
        "4",
        "Forrest Gump [playable]",
        "Director: Robert Zemeckis Cast: Tom Hanks / ...",
        "1994 / USA / Drama Romance",
        "9.5 2465323 ratings",
        "A modern history of America.",
        "5",
        "Million Dollar Baby",
        "Director: Clint Eastwood Cast: Hilary Swank / Morgan Freeman...",
        "2004 / USA / Drama Sport",
        "9.4 2577745 ratings",
    ).joinToString("\n")
    private val doubanGoal = "Open Douban Movies Top250 (https://movie.douban.com/top250) in the browser and tell me the names and ratings of the top five films. Only look: do not sign in, do not mark anything as want-to-watch"
    private val doubanAnswer = "The Douban Movies Top250 top five are (from the page text; read-only, not signed in, nothing marked):\n\n1. The Shawshank Redemption — 9.7 (3353028 ratings)\n2. Farewell My Concubine — 9.6 (2461563 ratings)\n3. Titanic — 9.5 (2539108 ratings)\n4. Forrest Gump — 9.5 (2465323 ratings)\n5. Million Dollar Baby — 9.4 (2577745 ratings)\n\nEvidence: page https://movie.douban.com/top250 shows “1 The Shawshank Redemption…9.7” “2 Farewell My Concubine…9.6” “3 Titanic…9.5” “4 Forrest Gump…9.5” “5 Million Dollar Baby…9.4”."

    @Test fun listIndexBeforeANameIsNotAMagnitude() {
        val g = Grounding.check(doubanGoal, doubanAnswer, listOf(douban))
        assertFalse(g.claims.toString(), g.claims.any { it.kind == Grounding.Kind.Number && it.text.endsWith("M") })
        assertEquals(g.unmatched.toString(), true, g.found)
        // A real magnitude still counts: 46 billion on screen does not match 46 million in the answer; a magnitude written with a space in between (“15 k followers”) is a magnitude too
        assertEquals(false, Grounding.check("", "46M downloads", listOf("46B installs")).found)
        assertEquals(true, Grounding.check("", "46B downloads\nEvidence: “46B installs”", listOf("46B installs")).found)
    }

    private val rivers = listOf("Yangtze main stream 6397 km long", "Yellow River about 5464 km long")

    // The same standard unit written differently counts as one: yuan, cny and rmb
    @Test fun computationAcceptsUnitSynonyms() {
        val a = "The phone costs 933 yuan more than the tablet: 6397 yuan − 5464 rmb = 933 yuan\nEvidence: “6397 yuan” “about 5464 yuan”"
        assertEquals(Grounding.check("", a, rivers).unmatched.toString(), true, Grounding.check("", a, rivers).found)
        // The computation with its sources written in (the way the prompt asks) is accepted too
        val b = "The phone costs 933 yuan more: 6397 (phone page) − 5464 (tablet page) = 933\nEvidence: “6397 yuan” “about 5464 yuan”"
        assertEquals(true, Grounding.check("", b, rivers).found)
    }

    // Formatting markers (bold, code) do not hide the check: a real answer said “about 6363 − 5464 = **899** km”
    @Test fun markupDoesNotHideTheComputation() {
        val screens = listOf("Yangtze 6363 km long, the longest river in China", "Yellow River main stream 5464 km long")
        val a = "- **Yangtze**: **6363 km** long\n- about 6363 − 5464 = **899** km\nEvidence: “6363 km long” “main stream 5464 km long”"
        assertEquals(Grounding.check("", a, screens).unmatched.toString(), true, Grounding.check("", a, screens).found)
        // bold cannot turn an invented number into a backed one
        val invented = "- about **899** km\nEvidence: “6363 km long” “main stream 5464 km long”"
        assertFalse(Grounding.check("", invented, screens).found == true)
    }

    // Computations with a wrong conversion or mixed dimensions do not count
    @Test fun computationRejectsWrongUnits() {
        val metres = "The Yangtze is 933 km longer than the Yellow River: 6397 km − 5464 m = 933 km\nEvidence: “main stream 6397 km long” “Yellow River about 5464 km long”"
        assertFalse(Grounding.check("", metres, listOf("Yangtze main stream 6397 km long", "Yellow River 5464 m")).found == true)
        val mixed = "933 yuan difference: 6397 km − 5464 km = 933 yuan\nEvidence: “main stream 6397 km long” “Yellow River about 5464 km long”"
        assertFalse(Grounding.check("", mixed, rivers).found == true)
        // a correct conversion passes: 1 km = 1000 m
        val ok = "5 m difference: 6 km − 5995 m = 5 m\nEvidence: “whole way 6 km” “walked 5995 m”"
        assertTrue(Grounding.check("", ok, listOf("whole way 6 km", "walked 5995 m")).found == true)
    }
}
