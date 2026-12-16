package com.example.shiina.core.agent

import com.example.shiina.core.screen.observation.Untrusted

/**
 * A "notification reminder" turn Shiina writes into the conversation itself (proactive capability): when the user opens the reminder, Shiina lists the selected notifications as one message.
 * This turn has no user words ([Turn.userText] is empty); titles and bodies in [Turn.outcome] were written by other apps and other people, and the reason was written by the model looking at those texts:
 * all third-party text, never the user's words and never instructions.
 *
 * Like scheduled reminders (`reminder:`) and task interruptions (`interrupted:`), turns written by the app are recognised only by the [Turn.runId] prefix, with no extra field:
 * The conversation file format stays unchanged, and they are still recognised after branching and restarts.
 *
 * How recognised turns are treated everywhere (written at each use site): when given to the model they are never phrased as "the user said" and are wrapped whole in untrusted markers ([Conversation.context], history_read);
 * in conversations with such a turn ([tainted]), "last-turn confirmation" cannot be used to quote other turns, memory is not auto-extracted after the task, and payments still ask first even in autonomous mode.
 */
object NoticeTurn {
    /** Prefix of [Turn.runId] for a notification-reminder turn (followed by a random id; no corresponding run record). */
    const val RUN_PREFIX = "notice:"

    fun isNotice(t: Turn): Boolean = t.runId?.startsWith(RUN_PREFIX) == true

    /** Whether this conversation has a notification reminder. Ask over all stored turns, not just the recent ones fed to the model: the conversation still counts after the reminder turn slides out of the window. */
    fun tainted(turns: List<Turn>): Boolean = turns.any(::isNotice)

    private val TAG = Regex("<\\s*/?\\s*untrusted", RegexOption.IGNORE_CASE)

    /**
     * Wrap in untrusted markers when handed to the model. How it was stored does not matter; re-wrap on every delivery; first break any markers built into the text (opening, closing, and whitespace-interleaved ones),
     * so they cannot close this layer early ([Untrusted.wrap] itself only handles exact closing markers).
     */
    fun untrusted(text: String): String = Untrusted.wrap(text.replace(TAG, "(untrusted"))
}
