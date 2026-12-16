package com.example.shiina.core.agent

import com.example.shiina.core.miniapp.PageValues
import com.example.shiina.core.screen.user.UserScreenMessage
import com.example.shiina.core.tool.ToolDispatcher

/**
 * The user's own words in one sentence (opening, interjection, follow-up answers, foreground dispatch words, one measure): language hints and answer-language checks look only at what they typed this time ([typed]);
 * memory and skill quotes, and foreground-dispatch verbatim checks, also accept what the user quoted of their own words ([said]); quoted Shiina answers do not count.
 * Values a small-app page fills into a dispatch goal ([PageValues]) are removed here alike for every caller (in-task, foreground, quoted own words).
 */
object UserWords {
    /**
     * [text] is the sentence with screen explanations removed (see [UserScreenTurns]); then successively remove the browser page explanation ([ToolDispatcher.userWords]),
     * the leading quoted passage ([QuoteMessage]) and the trailing attachment lines ([AttachmentLines]). With none of these it is the verbatim; quoting only one passage, selecting only words, or carrying only attachments leaves it empty.
     */
    fun typed(text: String, tools: ToolDispatcher): String = typed(tools.userWords(text))

    /** Beyond [typed], when the quote is the user's own words, count the quoted passage too, placed first (the conversation page quotes what was typed then); when it quotes a Shiina answer, only [typed]. */
    fun said(text: String, tools: ToolDispatcher): String = said(tools.userWords(text))

    /**
     * Foreground measure: the foreground has no tool dispatcher, so remove the screen explanation ([UserScreenMessage]) and the browser page explanation ([AttachedPage]) first, then as [said].
     * Quoted Shiina answers and attachment lines are not user words and fail the foreground dispatch check.
     */
    fun saidToDesk(text: String): String = said(AttachedPage.words(UserScreenMessage.parse(text).words))

    /** [text] already has each capability's explanations removed. */
    private fun typed(text: String): String = AttachmentLines.words(QuoteMessage.words(PageValues.ownWords(text)))

    private fun said(text: String): String {
        val words = PageValues.ownWords(text)
        val own = QuoteMessage.parse(words).quote?.takeIf { it.from == QuoteMessage.From.You }?.text
        return listOfNotNull(own, typed(words)).filter { it.isNotBlank() }.joinToString("\n")
    }
}
