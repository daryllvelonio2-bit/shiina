package com.example.shiina.core.export

import com.example.shiina.core.run.record.Redactor

/**
 * IMP-195 — redaction for the one-click diagnostics bundle (.zip). Pure:
 * no Android imports, so it is unit-testable on the JVM.
 *
 * Layers, in order:
 *  1. [Redactor.evidence] — the trace-path redactor: known key shapes
 *     (sk-/xai-/Google/GitHub/Telegram-bot/Bearer) plus one-time codes
 *     (digit runs near a code word). Because `evidence` runs `text`
 *     first, Telegram-bot-shaped values are covered here too; step 2
 *     repeats that pattern defensively.
 *  2. A quote-tolerant key/value pass (`"token": "…"`, `token=…`,
 *     `bot_token: …`, `otp: …`) — `SecretScan.redact` requires a bare
 *     marker before its separator, so JSON-colon pairs slip through
 *     it; the app-local `ExportRedactor` (exporting/) has the JSON-safe
 *     shape but is app-module only. This pass closes that gap for
 *     bundle bodies (diag log JSON, run traces, self-check output).
 *  3. JWTs. Bare bot-token shape.
 *
 * The mask is `[redacted]` so bundle bodies read consistently with the
 * `[REDACTED]` markers produced by `SecretScan.redact` upstream.
 */
object BundleRedactor {

    const val MASK = "[redacted]"

    /** Quote-tolerant key-value pairs: optional quote between the key name and its separator. */
    private val KEY_VALUE = Regex(
        """(?i)\b(api[_-]?key|apikey|password|passwd|passcode|secret[_-]?key|client[_-]?secret|access[_-]?token|refresh[_-]?token|auth[_-]?token|id[_-]?token|bot[_-]?token|token|secret|otp|pwd|authorization)["']?(\s*[:=]\s*)("[^"]*"|'[^']*'|[^\s,;'"\)}\]]+)"""
    )

    private val JWT = Regex("""\beyJ[A-Za-z0-9_\-]{8,}\.[A-Za-z0-9_\-]{8,}\.[A-Za-z0-9_\-]{4,}""")

    /** Telegram bot token shape (`<bot_id>:AA…`), kept for values `evidence`/`text` miss. */
    private val BOT_TOKEN = Regex("""\b\d{8,16}:[A-Za-z0-9_\-]{30,}""")

    fun redact(text: String): String {
        var out = Redactor.evidence(text)
        out = KEY_VALUE.replace(out) { m ->
            // Keep the matched key + separator; drop any value characters.
            m.value.substring(0, m.value.length - m.groupValues[3].length) + MASK
        }
        out = JWT.replace(out, MASK)
        out = BOT_TOKEN.replace(out, MASK)
        out = Redactor.evidence(out)
        return out
    }
}
