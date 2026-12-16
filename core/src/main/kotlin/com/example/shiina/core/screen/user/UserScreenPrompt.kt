package com.example.shiina.core.screen.user

import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.screen.observation.Untrusted
import com.example.shiina.core.prompt.Feedback
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * How a sentence carrying a user screen is written for the model, only here. Kept separate from gallery images (attachments, files as usual):
 * - the user's sentence itself is written "the user just captured the screen they are looking at (App, time), with no accompanying words / accompanying words: ..." (when screenshots are forbidden, say honestly that none was captured);
 * - the on-screen text and id are another stretch of context ([detail]), with the rule for guessing intent from the screen added when there are no accompanying words;
 * - screens from earlier turns remain as a single line ([earlier]): app, time and the first few on-screen words; look them up by id to see them again.
 */
object UserScreenPrompt {
    /** How many opening characters of that screen earlier turns keep. */
    const val GIST_CHARS = 40

    private val TIME = DateTimeFormatter.ofPattern("MMM d HH:mm", Locale.ENGLISH)

    fun time(at: Long, zone: ZoneId): String = TIME.format(Instant.ofEpochMilli(at).atZone(zone))

    /** The user's sentence: a null [screen] means the screenshot is already gone. */
    fun said(id: String, screen: UserScreen?, words: String, zone: ZoneId): String {
        if (screen == null) return listOf(Feedback.format("user_screen.missing", "id" to id), words).filter(String::isNotBlank).joinToString("\n")
        val vars = arrayOf("app" to screen.app, "time" to time(screen.takenAt, zone), "words" to words)
        return when {
            screen.blocked && words.isEmpty() -> Feedback.format("user_screen.blocked", *vars)
            screen.blocked -> Feedback.format("user_screen.blocked_with_words", *vars)
            words.isEmpty() -> Feedback.format("user_screen.sent", *vars)
            else -> Feedback.format("user_screen.sent_with_words", *vars)
        }
    }

    /**
     * This screen's detail (the context body): id, app, time, on-screen text (wrapped in an untrusted marker: on-screen text is written by someone else or by an app);
     * when [noWords] append the rule for guessing intent from the screen, when [askVision] say that an unseen picture can be asked to the vision model. A screenshot-forbidden page only says how to reply when nothing was captured.
     */
    fun detail(screen: UserScreen, noWords: Boolean, askVision: Boolean, zone: ZoneId): String {
        if (screen.blocked) return Feedback["user_screen.blocked_reply"]
        val lines = if (screen.lines.isEmpty()) Feedback["user_screen.no_text"]
            else Untrusted.wrap(screen.lines.joinToString("\n") { "(${it.x},${it.y}) ${it.text}" })
        val head = Feedback.format(
            "user_screen.detail", "id" to screen.id, "app" to screen.app,
            "package" to (screen.packageName?.takeIf { it != screen.app }?.let { "($it)" }.orEmpty()),
            "time" to time(screen.takenAt, zone), "lines" to lines,
        )
        return listOfNotNull(head, Feedback["user_screen.ask_vision"].takeIf { askVision }, Feedback["user_screen.no_words"].takeIf { noWords })
            .joinToString("\n\n")
    }

    /** Collapse one earlier-turn screen into a line; when its screenshot is already gone, only say so. */
    fun earlier(id: String, screen: UserScreen?, zone: ZoneId): String {
        if (screen == null) return Feedback.format("user_screen.missing", "id" to id)
        val vars = arrayOf("id" to id, "app" to screen.app, "time" to time(screen.takenAt, zone))
        if (screen.blocked) return Feedback.format("user_screen.earlier_blocked", *vars)
        val gist = gist(screen) ?: return Feedback.format("user_screen.earlier_blank", *vars)
        return Feedback.format("user_screen.earlier", *vars, "gist" to gist)
    }

    /** The opening words on screen (skipping very short fragments), for the earlier-turns line; null when there is no text. */
    fun gist(screen: UserScreen): String? {
        val text = screen.lines.map { it.text }.filter { it.length >= 2 }.joinToString(" ").ifEmpty { return null }
        return if (text.length <= GIST_CHARS) text else text.takeWhole(GIST_CHARS) + "…"
    }

    /** What the user said in an earlier turn: its screen line is replaced with [earlier], accompanying words appended after (one line). Returned unchanged when it carries no screen. */
    fun collapse(text: String, lookup: (String) -> UserScreen?, zone: ZoneId): String {
        val p = UserScreenMessage.parse(text)
        if (!p.hasScreen) return text
        return (p.screens.map { earlier(it, lookup(it), zone) } + p.words.replace('\n', ' ')).filter(String::isNotBlank).joinToString(" ")
    }
}
