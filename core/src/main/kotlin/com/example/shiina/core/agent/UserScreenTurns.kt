package com.example.shiina.core.agent

import com.example.shiina.core.model.Part
import com.example.shiina.core.screen.user.UserScreen
import com.example.shiina.core.screen.user.UserScreenMessage
import com.example.shiina.core.screen.user.UserScreenPrompt
import com.example.shiina.core.screen.user.UserScreenSource
import kotlinx.coroutines.CancellationException
import java.time.ZoneId

/**
 * Screens the user sent within a task: read out the explanation and screenshot, turn the sentence carrying a screen into the form given to the model (see [UserScreenPrompt]).
 * This sentence's screen (opening words, interjection) is given in full: that sentence, the screenshot (when [seesImages]), details; earlier turns keep only one line.
 * With no [source] (this entry point has no user screens) that line passes through unchanged.
 */
internal class UserScreenTurns(
    private val source: UserScreenSource?,
    private val zone: ZoneId,
    private val seesImages: Boolean,
    /** When a vision model can be asked (view_user_screen plus a vision model, main model cannot see images), say so in the details. */
    private val canAskVision: Boolean,
    private val image: (ByteArray) -> Part,
    /** The one screen given in full in this sentence (recorded in the evidence ledger). */
    private val seen: (UserScreen) -> Unit = {},
) {
    /**
     * The converted sentence: [said] is what the user said (verbatim for the model), [images] attached inside it, [details] the details following immediately (source -> body);
     * [words] is what the user typed themself (memory quotes, intent judgement, language hints and answer-language checks look only at it).
     */
    class Rendered(val said: String, val images: List<Part>, val details: List<Pair<String, String>>, val words: String)

    private val cache = HashMap<String, UserScreen?>()

    /** Turn a sentence carrying a screen into the form given to the model; null when it carries none. */
    suspend fun render(raw: String): Rendered? {
        val p = UserScreenMessage.parse(raw)
        if (!p.hasScreen) return null
        val screens = p.screens.map { it to load(it) }
        screens.forEach { (_, s) -> s?.let(seen) }
        val said = screens.mapIndexed { i, (id, s) -> UserScreenPrompt.said(id, s, if (i == screens.lastIndex) p.words else "", zone) }
            .joinToString("\n")
        val images = if (!seesImages) emptyList() else screens.mapNotNull { (id, s) ->
            if (s == null || s.blocked) null else read { source?.image(id) }?.let(image)
        }
        val details = screens.mapNotNull { (_, s) ->
            s?.let { "user's screen · ${it.app}" to UserScreenPrompt.detail(it, p.words.isEmpty(), canAskVision && !it.blocked, zone) }
        }
        return Rendered(said, images, details, p.words)
    }

    /** What the user said in earlier turns (verbatim and interjections): the screen line collapses into a one-line explanation. */
    suspend fun collapse(turns: List<Turn>): List<Turn> {
        if (turns.none { t -> UserScreenMessage.has(t.userText) || t.steers.any(UserScreenMessage::has) }) return turns
        turns.flatMap { listOf(it.userText) + it.steers }.flatMap { UserScreenMessage.parse(it).screens }.distinct().forEach { load(it) }
        fun one(text: String) = UserScreenPrompt.collapse(text, { cache[it] }, zone)
        return turns.map { t -> t.copy(userText = one(t.userText), steers = t.steers.map(::one)) }
    }

    /** When an answer carries a screen (the capsule double-tapped while Shiina asked you): turn it into a passage of text; to see the screenshot use the look-back tool. */
    suspend fun asText(raw: String): String {
        val r = render(raw) ?: return raw
        return (listOf(r.said) + r.details.map { it.second }).joinToString("\n\n")
    }

    private suspend fun load(id: String): UserScreen? = cache.getOrPut(id) { read { source?.screen(id) } }

    private inline fun <T> read(block: () -> T?): T? =
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
}
