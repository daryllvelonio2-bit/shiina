package com.example.shiina.core.safety.verify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * Three ways the fallback wrongly rejects a correct answer (verbatim utterances and read page text from device recordings), and a counterexample for each: evidence only proves what it can prove, wrong answers are always blocked.
 * - Run clock: the task or evidence says "tomorrow", "Tuesday"; the day the clock converts it to;
 * - Simple arithmetic: the answer spells out the expression (a operator b = c), with a and b both matched in the evidence; rounding when it explicitly says approximate (about, ≈);
 * - Truncation: the answer itself omits part of a quote with …, while the on-screen line is complete; that is not truncation.
 */
class GroundingRecordedRunsTest {
    /** The day the recording verified: 2026-10-24, a Saturday. */
    private val today = LocalDate.of(2026, 10, 24)

    private val beijingPage = listOf(
        "updated 18:00 | data source: National Meteorological Center",
        "Over the weekend (Oct 24 and 25), rain continues in many places along China's eastern coast, with heavier rain today; precipitation also increases in the eastern Northwest and North China.",
        "Oct 25 (tomorrow) light rain 12℃/9℃ <3",
        "Oct 26 (following day) cloudy turning sunny 16℃/6℃ <3",
    ).joinToString("\n")
    private val beijingGoal = "look up tomorrow's Beijing weather on the web and tell me the high and low temperatures"
    private val beijingAnswer = "Tomorrow (2026-10-25, Sunday) Beijing weather found.\n\n- Weather: light rain\n- High: 12℃\n- Low: 9℃\n\n" +
        "Basis: the China Weather 7-day forecast page for Beijing, the \"Oct 25 (tomorrow)\" row shows \"light rain 12℃/9℃ <3\", updated 18:00, source: National Meteorological Center."

    // Measured web-weather-beijing: the page only says "Oct 25 (tomorrow)"; the answer's converted "2026-10-25" was treated as a date that could not be found
    @Test fun dateResolvedFromRunClockIsKnown() {
        val without = Grounding.check(beijingGoal, beijingAnswer, listOf(beijingPage))
        assertEquals(false, without.found)
        assertEquals(listOf("2026-10-25"), without.unmatched.map { it.text })
        assertEquals(true, Grounding.check(beijingGoal, beijingAnswer, listOf(beijingPage), today).found)
        // web-weather-three-cities: writing it with the year, "2026-10-25", works the same way
        val cities = "China Weather (weather.com.cn) tomorrow (2026-10-25) high temperatures for three cities:\n\n• Beijing: high 12℃ (tomorrow light rain, 12℃/9℃)\n\n" +
            "Basis: the China Weather 7-day forecast page, Beijing shows \"Oct 25 (tomorrow) light rain 12℃/9℃\"."
        assertEquals(true, Grounding.check("look up Beijing's high temperature tomorrow on the web", cities, listOf(beijingPage), today).found)
        // The page says "Tuesday": Tuesday is 2026-10-27
        val week = "Oct 27 (Tuesday) sunny 16℃/2℃ <3"
        assertEquals(true, Grounding.check("Beijing Tuesday weather", "Tuesday (2026-10-27) Beijing sunny, high: 16℃\nBasis: \"sunny 16℃/2℃\"", listOf(week), today).found)
    }

    @Test fun clockOnlyVouchesForRelativeDaysTheEvidenceMentions() {
        fun unmatched(answer: String, page: String = beijingPage, goal: String = beijingGoal) =
            Grounding.check(goal, answer, listOf(page), today).unmatched.map { it.text }
        // "Tuesday" appears only in the answer: neither the task nor the page says Tuesday, so the clock does not vouch for it
        assertEquals(listOf("2026-10-27"), unmatched("Tuesday (2026-10-27) Beijing sunny, high: 12℃\nBasis: \"light rain 12℃/9℃ <3\""))
        // The task and page speak of tomorrow (the 25th) and the following day (the 26th): the 27th is wrong
        assertEquals(listOf("2026-10-27"), unmatched(beijingAnswer.replace("2026-10-25", "2026-10-27"), beijingPage + "\nOct 29 light rain 2026-10-29"))
        // No relative wording in the task or page: a date within a week is not vouched for by the clock either
        val plainPage = "Oct 25 light rain 12℃/9℃ <3"
        assertEquals(listOf("2026-10-25"), unmatched("tomorrow (2026-10-25) Beijing light rain, high: 12℃\nBasis: \"light rain 12℃/9℃ <3\"", plainPage, "Beijing weather"))
        // A date the answer says it read from the page (in a quote, in the basis) is not vouched for by the clock
        assertTrue("2026-10-25" in unmatched("tomorrow Beijing \"2026-10-25 light rain\", high: 12℃\nBasis: \"light rain 12℃/9℃ <3\""))
        assertEquals(listOf("2026-10-25"), unmatched("tomorrow (2026-10-25) Beijing light rain, high: 12℃\nBasis: the page shows 2026-10-25 light rain 12℃/9℃"))
        // Times are never vouched for by the clock
        assertEquals(listOf("10:27"), unmatched("today 10:27 update, tomorrow light rain, high: 12℃\nBasis: \"light rain 12℃/9℃ <3\""))
        // A far-off date
        assertEquals(listOf("2026-11-05"), unmatched(beijingAnswer.replace("2026-10-25", "2026-11-05")))
        // The clock vouches for dates, not numbers: an invented temperature is still blocked
        assertEquals(listOf("31"), unmatched(beijingAnswer.replace("High: 12℃", "High: 31℃")))
    }

    private val riverPages = listOf(
        "The Yangtze is a river of China's Pacific drainage basin, flowing into the East China Sea; total length 6363 km [16] (other sources say 6236 km, 6380 km, 6397 km, 6403 km, or over 6300 km [66]). It is the longest river in China and Asia.",
        "The Yellow River is a major river in northern China, flowing into the Bohai Sea at Kenli, Dongying; total length about 5464 km [51], basin area about 794,700 km2.",
        "web_navigate: URL https://baike.example.com/cj, page title \"Yangtze (Pacific drainage river in China)_Encyclopedia\"",
        "web_navigate: URL https://baike.example.com/hh, page title \"Yellow River (river in northern China draining alone into the Bohai Sea)_Encyclopedia\"",
    )
    private val riverGoal = "look up the total lengths of the Yangtze and the Yellow River on the web and tell me which is longer and by roughly how many km"
    private fun riverAnswer(diff: String) = "Found the total lengths of both the Yangtze and the Yellow River in the encyclopedia entry bodies:\n\n" +
        "- Yangtze: total length 6363 km (the entry also notes other figures: 6236, 6380, 6397, 6403, over 6300 km).\n- Yellow River: total length about 5464 km.\n\n" +
        "Comparison: the Yangtze is longer, $diff.\n\n" +
        "Basis: the Baidu Baike entry \"Yangtze (Pacific drainage river in China)\" body \"total length 6363 km\"; the \"Yellow River (river in northern China draining alone into the Bohai Sea)\" entry body \"total length about 5464 km\"."

    // Measured web-rivers-length-compare: the difference 899 = 6363 − 5464 is of course not on screen. Only an explicit expression with both operands matched in the evidence counts
    @Test fun explicitComputationOfGroundedNumbersIsGrounded() {
        assertEquals(true, Grounding.check(riverGoal, riverAnswer("6363−5464=899 km"), riverPages).found)
        assertEquals(true, Grounding.check(riverGoal, riverAnswer("6363 km - 5464 km = 899 km"), riverPages).found)
        // Only an explicit approximation (≈, = about) rounds by the trailing zero
        assertEquals(true, Grounding.check(riverGoal, riverAnswer("6363−5464≈900 km"), riverPages).found)
        assertEquals(true, Grounding.check(riverGoal, riverAnswer("6363−5464= about 900 km"), riverPages).found)
        // Percentages: the result of ÷ is rounded to the written decimal places
        assertEquals(true, Grounding.check(riverGoal, riverAnswer("6363÷5464=116.5%"), riverPages).found)
        // A difference of prices
        val prices = listOf("Phone ¥1999", "Earbuds ¥299")
        assertEquals(true, Grounding.check("compare prices", "Phone ¥1999, Earbuds ¥299, ¥1999 − ¥299 = ¥1700\nBasis: \"Phone ¥1999\"", prices).found)
        // A single number with an explicit approximation, rounded to the written precision, equals the number in the evidence
        assertEquals(emptyList<String>(), Grounding.check("how much", "the price is about 2000 yuan\nBasis: \"price 1999 yuan\"", listOf("price 1999 yuan")).unmatched.map { it.text })
    }

    @Test fun inventedNumberIsStillRejected() {
        fun unmatched(goal: String, answer: String, screens: List<String>) = Grounding.check(goal, answer, screens).unmatched.map { it.text }
        // No expression written: the difference is simply "not on screen"
        assertEquals(listOf("899"), unmatched(riverGoal, riverAnswer("longer than the Yellow River by about 899 km"), riverPages))
        assertEquals(listOf("1234"), unmatched(riverGoal, riverAnswer("longer than the Yellow River by 1234 km"), riverPages))
        // The expression is wrong
        assertEquals(listOf("999"), unmatched(riverGoal, riverAnswer("6363−5464=999 km"), riverPages))
        // An approximation must not be so coarse it matches a wide range: 1000 is more than a tenth away from 899
        assertEquals(listOf("1000"), unmatched(riverGoal, riverAnswer("6363−5464≈1000 km"), riverPages))
        // Operands are not in the evidence
        assertEquals(listOf("5063", "1300"), unmatched(riverGoal, riverAnswer("6363−5063=1300 km"), riverPages))
        // Exactly the difference of two prices, but no expression written: words like "total" or "difference" are not evidence
        val prices = listOf("Phone ¥1999", "Earbuds ¥299")
        assertEquals(listOf("1700"), unmatched("compare prices", "Phone ¥1999, Earbuds ¥299, total ¥1700\nBasis: \"Phone ¥1999\"", prices))
        assertEquals(listOf("1700"), unmatched("compare prices", "Phone ¥1999, Earbuds ¥299, tablet ¥1700\nBasis: \"Phone ¥1999\"", prices))
        // Invented percentages: 96% is not 100%, nor 40%
        assertTrue("100" in unmatched("battery level", "Battery: 100%\nBasis: \"battery 96%\"", listOf("battery 96%")))
        assertTrue("40" in unmatched("battery level", "Battery 96%, about 40% used\nBasis: \"battery 96%\"", listOf("battery 96%")))
        // No approximation said: 1999 yuan is not 2000 yuan
        assertEquals(listOf("2000"), unmatched("how much", "price 2000 yuan\nBasis: \"price 1999 yuan\"", listOf("price 1999 yuan")))
        // A result computed from numbers given in the task must still be read on screen (calculator task: the screen has the expression, not the result)
        assertEquals(listOf("3950.6"), unmatched("use the calculator to compute 98765 divided by 25", "98765÷25=3950.6\nBasis: calculator screen \"98765÷25\"", listOf("98765÷25")))
    }

    // Measured web-rivers-length-compare: an 899 inside an image URL's hash on the page was taken as an on-screen number
    @Test fun numbersOnScreenMustBeWholeTokens() {
        val hash = "https://bkimg.cdn.bcebos.com/smart/d50735fae6cd7b899e51bc8a177c55a7d933c895a038-bkimg-process,v_1"
        val answer = riverAnswer("longer than the Yellow River by about 899 km")
        assertEquals(listOf("899"), Grounding.check(riverGoal, answer, riverPages + hash).unmatched.map { it.text })
        assertEquals(emptyList<String>(), Grounding.check(riverGoal, answer, riverPages + "The Yangtze is longer than the Yellow River by about 899 km").unmatched.map { it.text })
        // Numbers inside ids, version numbers glued to letters do not count; units written glued (128GB), decimals and thousands separators still count
        assertEquals(false, Grounding.check("the id", "the id is 899\nBasis: \"order\"", listOf("order a3f899c")).found)
        assertEquals(true, Grounding.check("how much storage", "Storage: 128GB\nBasis: \"storage 128GB\"", listOf("storage 128GB")).found)
        assertEquals(true, Grounding.check("price", "Price: 1,299.50 yuan\nBasis: \"price\"", listOf("price ¥1,299.50")).found)
        // An id glued inside letters is compared as one whole word: G7541 matches, invented G9999 is blocked
        assertEquals(emptyList<String>(), Grounding.check("train number", "Train: G7541\nBasis: \"book G7541\"", listOf("book G7541 departing Shanghai Hongqiao 05:52")).unmatched.map { it.text })
        assertEquals(listOf("G9999"), Grounding.check("train number", "Train G9999 departing 05:52\nBasis: \"book G7541\"", listOf("book G7541 departing Shanghai Hongqiao 05:52")).unmatched.map { it.text })
        // Dates too: the 20261025 in a URL is not 2026-10-25
        assertEquals(listOf("2026-10-25"), Grounding.check("which day", "the date is 2026-10-25\nBasis: \"image\"", listOf("image https://x.cn/p/img20261025b.jpg")).unmatched.map { it.text })
    }

    // Numbers in the task are known by value: the task says 1000.0, the answer says 1000; not treated as a value to find on screen
    @Test fun goalNumbersAreKnownByValue() {
        assertEquals(true, Grounding.check("use the calculator to compute 1000.0 divided by 8", "1000 divided by 8 equals 125.0\nBasis: calculator screen \"125\"", listOf("125")).found)
    }

    private val trainRows = listOf(
        "book G7541 departing Shanghai Hongqiao 05:52, arriving Hangzhou East 06:51, same-day arrival, duration 00:59 ticket",
        "book G1321 departing Shanghai Hongqiao 06:07, arriving Hangzhou East 06:56, same-day arrival, duration 00:49 ticket",
        "book G7331 departing Shanghai Hongqiao 06:13, arriving Hangzhou East 07:07, same-day arrival, duration 00:54 ticket",
    ).joinToString("\n")
    private val trainAnswer = "Tomorrow's (2026-10-25) high-speed trains from Shanghai to Hangzhou:\n\n| G7541 | Shanghai Hongqiao 05:52 | Hangzhou East 06:51 |\n| G1321 | Shanghai Hongqiao 06:07 | Hangzhou East 06:56 |\n\n" +
        "Basis: the 12306 official remaining-tickets page result list, each row shows \"book G7541 departing Shanghai Hongqiao 05:52, arriving Hangzhou East 06:51…\" \"book G1321 departing Shanghai Hongqiao 06:07, arriving Hangzhou East 06:56…\" and other train information."

    // Measured web-12306-trains: the answer itself omitted the second half of the quote with …, while those screen rows are complete; it was judged as basis truncation
    @Test fun agentEllipsisOnCompleteLineIsNotTruncation() {
        assertFalse(Grounding.builtOnTruncated(trainAnswer, listOf(trainRows)))
        val pass = Verification(Verdict.Pass, listOf(CriterionCheck("list at least three train numbers", "met", "book G7541 departing Shanghai Hongqiao 05:52")), "on screen")
        assertEquals(Verdict.Pass, Verifier.backstop(pass, "look up tomorrow's high-speed trains from Shanghai to Hangzhou on 12306", trainAnswer, listOf(trainRows), imageSent = false, today).verdict)
    }

    @Test fun truncatedScreenLineIsStillTruncation() {
        // The screen line itself is truncated (ends with …) and the answer's quote runs right up to the cut: only part was seen
        val cut = "book G7541 departing Shanghai Hongqiao 05:52, arriving Hangzhou East 06:51…\nbook G1321 departing Shanghai Hongqiao 06:07, arriving Hangzhou East 06:56…"
        assertTrue(Grounding.builtOnTruncated(trainAnswer, listOf(cut)))
        // The quote starts with … and the first half of the screen line is cut off
        assertTrue(Grounding.builtOnTruncated("the title is \"…arriving Hangzhou East, same-day arrival\"", listOf("…arriving Hangzhou East, same-day arrival")))
        assertFalse(Grounding.builtOnTruncated("the title is \"…arriving Hangzhou East, same-day arrival\"", listOf(trainRows)))
    }

    // ---------- Literal checks only: a correct answer is not blocked for its writing style (device recording emu-web-smoke-2), wrong ones still are ----------

    private val doubanRows = listOf("1", "The Shawshank Redemption", "9.7 3353059 ratings", "4", "Forrest Gump", "9.5 2465343 ratings",
        "5", "Spirited Away", "9.4 2577773 ratings").joinToString("\n")

    // Measured web-douban-top-five: with the next line's list number removed, "9.5" and the next line's "Spirited Away" were joined into "9.5S"; the read date written in the basis was taken as a date to verify
    @Test fun answerLinesAreNotJoinedAndBasisProseIsNotAClaim() {
        val a = "Top five:\n\n1. The Shawshank Redemption — rating 9.7\n4. Forrest Gump — rating 9.5\n5. Spirited Away — rating 9.4\n\n" +
            "Basis: page body \"1 The Shawshank Redemption … 9.7 3353059 ratings\" \"4 Forrest Gump … 9.5 2465343 ratings\" \"5 Spirited Away … 9.4 2577773 ratings\" (movie.douban.com/top250, read 2026-10-24)."
        val g = Grounding.check("the top five of Douban Top250 with names and ratings", a, listOf(doubanRows), today)
        assertEquals(g.unmatched.toString(), true, g.found)
        assertFalse(g.claims.toString(), g.claims.any { Regex("9\\.5\\p{L}").containsMatchIn(it.text) && it.kind == Grounding.Kind.Number })
        // Quotes in the basis are still verified: invented counts and misquoted titles are blocked
        assertEquals(false, Grounding.check("Douban top five", a.replace("2577773 ratings", "2577999 ratings"), listOf(doubanRows), today).found)
        assertEquals(false, Grounding.check("Douban top five", a.replace("\"5 Spirited Away", "\"5 Castle in the Sky"), listOf(doubanRows), today).found)
    }

    // Measured web-rivers-length-compare: "Yellow River: total length about 5464 km (entry body \"…\")" was taken as a "label: value", demanding the whole passage on screen
    @Test fun unquotedLabelValuesAreNotLiteralClaims() {
        val a = "- Yellow River: total length about 5464 km (entry body \"total length about 5464 km [51], basin area about 794,700 km2\")\nBasis: Yellow River entry \"total length about 5464 km [51], basin area about 794,700 km2\""
        assertEquals(true, Grounding.check(riverGoal, a, riverPages).found)
        assertEquals(listOf("5465"), Grounding.check(riverGoal, a.replaceFirst("5464 km", "5465 km"), riverPages).unmatched.map { it.text })
    }

    // Measured web-github-trending-top: "today +N" uses N in place of a number the answer itself wrote; it is not on-screen text
    @Test fun quoteThatNamesTheAnswersOwnWordingIsNotAScreenClaim() {
        val page = listOf("## cloudflare / security-audit-skill", "JavaScript 43,250 2,699 Built by", "2,271 stars today")
        val a = "1. cloudflare / security-audit-skill — 43,250 stars (today +2,271)\nNote: \"today +N\" is the number of stars added today.\nBasis: \"2,271 stars today\""
        assertEquals(true, Grounding.check("GitHub Trending top three", a, page).found)
        // The answer no longer has the matching number: the quote must still be on screen; an invented quote is blocked too
        assertEquals(false, Grounding.check("GitHub Trending top three", a.replace("(today +2,271)", ""), page).found)
        assertEquals(false, Grounding.check("GitHub Trending top three", a.replace("\"today +N\"", "\"Top N\""), page).found)
    }

    // Measured settings-android-version: the screen splits it over two lines and the digits glued inside letters in the quote (AQ3A) are not taken as a separate number
    @Test fun basisQuoteAcrossTwoLinesOfOneEntryLocates() {
        val about = listOf("Current App:com.android.settings\nAndroid version\n15 AQ3A.240829.003")
        val a = "The Android version is Android 15 (build number AQ3A.240829.003).\nBasis: the About phone page shows \"Android version: 15 AQ3A.240829.003\""
        assertEquals(true, Grounding.check("Android version", a, about).found)
        // The pieces of a quote must be in one place: split across two reads does not count as located
        val split = listOf("Current App:com.android.settings\nAndroid version\n16", "15 AQ3A.240829.003")
        assertEquals(false, Grounding.check("Android version", a, split).found)
    }
}
