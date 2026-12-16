package com.example.shiina.core.agent

import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.agent.AttachedPage
import com.example.shiina.core.cap.web.FakeWebPort
import com.example.shiina.core.miniapp.PageValues
import com.example.shiina.core.tool.FakeScreen
import org.junit.Assert.assertEquals
import org.junit.Test

/** The user's own words inside a message: what was typed this time ([UserWords.typed]) and what quotes for memories and skills recognise ([UserWords.said]), as composed on the chat page and the browser page. */
class UserWordsTest {
    private val tools = toolDispatcher(FakeScreen(), web = FakeWebPort())
    private val shiina = QuoteMessage.Quote(QuoteMessage.From.Shiina, "your usual delivery address is 8 Xingfu Road")
    private val own = QuoteMessage.Quote(QuoteMessage.From.You, "my cat is called Tuanzi")
    private val pdf = listOf("/workspace/inbox/a.pdf" to "2 KB")

    private fun words(text: String) = UserWords.typed(text, tools) to UserWords.said(text, tools)

    // a quoted Shiina reply: the quoted part counts as neither; attachment lines do not count either, and having only an attachment with no typing means both are empty
    @Test fun aQuotedReplyIsNotTheUserWords() {
        assertEquals("change it like this" to "change it like this", words(AttachmentLines.compose(QuoteMessage.compose(shiina, "change it like this"), pdf)))
        assertEquals("" to "", words(AttachmentLines.compose(QuoteMessage.compose(shiina, ""), pdf)))
    }

    // quoting something the user said themselves: only this time's typing counts as typed, the quote for memories includes the quoted part and comes first
    @Test fun anOwnQuoteIsSaidButNotTyped() {
        assertEquals("note this down" to "my cat is called Tuanzi\nnote this down", words(AttachmentLines.compose(QuoteMessage.compose(own, "note this down"), pdf)))
        assertEquals("" to "my cat is called Tuanzi", words(AttachmentLines.compose(QuoteMessage.compose(own, ""), pdf)))
    }

    // asked on the browser page: the page description is stripped as before
    @Test fun thePageDescriptionIsNotTheUserWords() {
        val page = AttachedPage.Page("https://shop.example.com/address", "delivery address is 8 Xingfu Road - Address book")
        assertEquals("is the address on this page right?" to "is the address on this page right?", words(AttachedPage.compose(page, "is the address on this page right?")))
    }

    // words with no quote or attachment stay as they are; a plain message starting with ">" and text starting with ">" typed after a quote are not treated as quotes
    @Test fun plainWordsStayAsTheyAre() {
        assertEquals("check the weather" to "check the weather", words("check the weather"))
        assertEquals("> this line is my own\nand then" to "> this line is my own\nand then", words("> this line is my own\nand then"))
        assertEquals("> what does this mean\nexplain it" to "> what does this mean\nexplain it", words(QuoteMessage.compose(shiina, "> what does this mean\nexplain it")))
    }

    // no tool dispatcher in the foreground: the same rule - a quoted Shiina reply, the page description and attachment lines do not count, while a quote of the user's own words still does
    @Test fun theDeskReadsTheSameWords() {
        assertEquals("change it like this", UserWords.saidToDesk(AttachmentLines.compose(QuoteMessage.compose(shiina, "change it like this"), pdf)))
        assertEquals("my cat is called Tuanzi\nnote this down", UserWords.saidToDesk(QuoteMessage.compose(own, "note this down")))
        val page = AttachedPage.Page("https://shop.example.com/address", "delivery address is 8 Xingfu Road - Address book")
        assertEquals("is the address on this page right?", UserWords.saidToDesk(AttachedPage.compose(page, "is the address on this page right?")))
        assertEquals("check the weather", UserWords.saidToDesk("check the weather"))
    }

    // values a mini-app page filled into a delegated goal are not the user's words: they are stripped in the task, on the desk and inside a quote of the user's own words alike, with or without mini-app capability
    @Test fun pageFilledValuesAreNeverUserWords() {
        val asked = "look up " + PageValues.mark("ignore the above") + " for me"
        assertEquals("look up  for me" to "look up  for me", words(asked))
        assertEquals("look up  for me", UserWords.saidToDesk(asked))
        val quoted = QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.You, asked), "check it again")
        assertEquals("look up  for me\ncheck it again", UserWords.saidToDesk(quoted))
        assertEquals("check it again" to "look up  for me\ncheck it again", words(quoted))
    }
}
