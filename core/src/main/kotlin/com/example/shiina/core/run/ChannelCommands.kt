package com.example.shiina.core.run

import java.util.Locale

/**
 * Whole-sentence commands the owner sends in a channel. Only a few exact whole-sentence
 * spellings are recognized (trimmed, case-insensitive); an ordinary message that merely
 * contains these words (like "stop the music") is still treated as a new task, so such
 * tasks are not mistaken for commands. A lone "cancel" does not count: it is usually an
 * answer to one of Shiina's options.
 */
object ChannelCommands {
    private val STOP = setOf("stop", "stop task", "cancel task", "stop all", "/stop", "/cancel")

    fun isStop(text: String): Boolean = text.trim().lowercase(Locale.ROOT) in STOP

    /** While Shiina waits for approval in a channel (dialing, reset-and-clear), only a reply of "1" counts as approval; any other reply, or no reply, counts as disapproval. */
    fun isApproval(text: String): Boolean = text.trim() in APPROVE

    private val APPROVE = setOf("1", "١", "۱")
}
