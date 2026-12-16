package com.example.shiina.core.run

import java.security.SecureRandom
import kotlin.random.Random
import kotlin.random.asKotlinRandom

/**
 * Pairing codes and pairing commands shared by every messaging channel (one copy
 * instead of one per channel):
 * - Codes: [length] characters drawn uniformly from [ALPHABET] (the easily
 *   confused I, O, 0 and 1 are excluded); Discord and Slack use 6, Telegram uses
 *   9 (the code rides a /start deep link).
 * - Discord, Slack: the settings page tells the owner to DM [command]
 *   ("!pair code"); on receipt "!pair", "/pair" and "pair" with or without the
 *   code are all recognised ([matches]). After pairing, such commands
 *   ([isPairingCommand]) are not treated as tasks.
 * - Telegram: the deep link is `t.me/<bot>?start=code`, so the bot receives
 *   "/start code" ([startPayload]); after pairing, "/start" echoes are also not
 *   treated as tasks ([isStartCommand]).
 */
object ChannelPairing {
    const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    /** Command prefix the settings page teaches the owner to send. */
    const val COMMAND = "!pair"
    /** Code length: Discord and Slack are typed by hand (6); Telegram rides the deep link (9). */
    const val CODE_LENGTH = 6
    const val TELEGRAM_CODE_LENGTH = 9
    const val START = "/start"

    /** Prefixes still treated as pairing commands after pairing (not tasks): the taught one and the slash form. */
    private val COMMAND_PREFIXES = listOf("$COMMAND ", "/pair ")
    /** Unsigned form also accepted when receiving a code. */
    private const val BARE_PREFIX = "pair "

    fun generate(length: Int = CODE_LENGTH, random: Random = SecureRandom().asKotlinRandom()): String =
        buildString(length) { repeat(length) { append(ALPHABET[random.nextInt(ALPHABET.length)]) } }

    /** The command shown in the settings page and copied for the owner. */
    fun command(code: String): String = "$COMMAND $code"

    fun isPairingCommand(text: String): Boolean {
        val t = text.trim()
        return COMMAND_PREFIXES.any { t.startsWith(it, ignoreCase = true) }
    }

    /** The pairing code in one message: strips the command prefix ("!pair", "/pair", "pair"); no prefix means the whole text; empty is null. */
    fun parse(text: String): String? {
        val t = text.trim()
        if (t.isEmpty()) return null
        val prefix = (COMMAND_PREFIXES + BARE_PREFIX).firstOrNull { t.startsWith(it, ignoreCase = true) }
        return if (prefix == null) t else t.substring(prefix.length).trim()
    }

    /** Whether this message carries [expected] (case-insensitive). */
    fun matches(text: String, expected: String): Boolean {
        if (expected.isBlank()) return false
        return parse(text)?.equals(expected.trim(), ignoreCase = true) == true
    }

    /** The code inside a Telegram "/start code" (or "/start@bot code"); null when the text is not /start or carries no code. */
    fun startPayload(text: String): String? {
        val trimmed = text.trim()
        if (!trimmed.startsWith(START)) return null
        val parts = trimmed.split(Regex("\\s+"), limit = 2)
        val cmd = parts[0]
        if (cmd != START && !cmd.startsWith("$START@")) return null
        return parts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** A Telegram "/start" received after pairing (with or without a code) is the pairing echo, not a task. */
    fun isStartCommand(text: String): Boolean = startPayload(text) != null || text == START
}
