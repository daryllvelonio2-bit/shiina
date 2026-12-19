package com.example.shiina.chat

import android.content.Intent
import java.net.URLDecoder

/**
 * Luna -> Shiina prompt bridge over adb intents, so the external Luna agent
 * can ask Shiina to do something and then read the run back from
 * `files/runs/<id>/events.jsonl` (see tools/luna-ask.sh).
 *
 * From the host:
 *   adb shell am start -a com.example.shiina.action.PROMPT \
 *     -n com.example.shiina/.MainActivity --es prompt "do X"
 * Auto-sends by default; `--ez send false` (or `--es send false`) only fills
 * the draft. The same prompt as a deep link:
 *   adb shell am start -a android.intent.action.VIEW -d "shiina://prompt?text=do%20X"
 * Note: `adb shell` re-splits arguments on the device, so a raw multi-word
 * --es prompt arrives truncated at the first space. Quote it for the device
 * shell (single quotes), or prefer the percent-encoded deep link above
 * (what tools/luna-ask.sh sends).
 *
 * MainActivity is already exported (launcher/share-in), so this adds no new
 * trust surface beyond the existing ACTION_SEND entry; a prompt that
 * arrives is treated like text the user pasted into chat.
 */
object LunaBridge {
    const val ACTION_PROMPT = "com.example.shiina.action.PROMPT"
    const val EXTRA_PROMPT = "prompt"
    const val EXTRA_SEND = "send"
    const val HOST = "prompt"
    const val MAX_PROMPT_CHARS = 4000

    data class Prompt(val text: String, val send: Boolean)

    /** Intent adapter (device only; [parse] is the pure, JVM-testable core). */
    fun promptOf(intent: Intent): Prompt? {
        val sendFlag = when {
            intent.hasExtra(EXTRA_SEND) && intent.getStringExtra(EXTRA_SEND) != null ->
                intent.getStringExtra(EXTRA_SEND)
            intent.hasExtra(EXTRA_SEND) -> intent.getBooleanExtra(EXTRA_SEND, true).toString()
            else -> null
        }
        return parse(
            action = intent.action,
            prompt = intent.getStringExtra(EXTRA_PROMPT),
            text = intent.getStringExtra(Intent.EXTRA_TEXT),
            sendFlag = sendFlag,
            dataString = intent.dataString,
        )
    }

    /**
     * The prompt an intent carries, or null when it is not a Luna prompt,
     * the ACTION_PROMPT extras are blank, or the deep link is not
     * `shiina://prompt?...`. [sendFlag] null/"true"/"1" sends; "false"/"0"
     * only fills the draft.
     */
    fun parse(action: String?, prompt: String?, text: String?, sendFlag: String?, dataString: String?): Prompt? {
        val send = sendFlag?.trim()?.lowercase() !in setOf("false", "0")
        if (action == ACTION_PROMPT) {
            val body = (prompt ?: text)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return Prompt(body.take(MAX_PROMPT_CHARS), send)
        }
        return parseDeepLink(dataString, send)
    }

    /** `shiina://prompt?text=<prompt>` (or `?prompt=`), `&send=false` to fill only. */
    fun parseDeepLink(dataString: String?, sendDefault: Boolean = true): Prompt? {
        val uri = dataString?.trim().takeIf { !it.isNullOrEmpty() } ?: return null
        val schemeEnd = uri.indexOf("://")
        if (schemeEnd < 0 || !uri.substring(0, schemeEnd).equals("shiina", ignoreCase = true)) return null
        val rest = uri.substring(schemeEnd + 3)
        val host = rest.substringBefore('?').substringBefore('/').lowercase()
        if (host != HOST) return null
        val query = rest.substringAfter('?', missingDelimiterValue = "")
        val params = query.split('&').filter { it.isNotEmpty() }.associate { pair ->
            val key = pair.substringBefore('=')
            val value = pair.substringAfter('=', missingDelimiterValue = "")
            key to runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
        }
        val body = (params["text"] ?: params["prompt"])?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val send = params["send"]?.trim()?.lowercase()?.let { it !in setOf("false", "0") } ?: sendDefault
        return Prompt(body.take(MAX_PROMPT_CHARS), send)
    }
}
