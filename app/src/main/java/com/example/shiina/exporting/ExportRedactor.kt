package com.example.shiina.exporting

/**
 * P222 — pure export redactor. No Android, no I/O, fully unit-testable.
 *
 * Always applied, regardless of [ExportOptions]:
 *  - host-supplied secret values (literal match, longest first; values
 *    shorter than 4 chars are ignored so short common words are not mangled),
 *  - `Authorization:` / `Bearer …` credentials,
 *  - `api_key=…`, `token: …`, `password=…`, `client_secret=…` style pairs,
 *  - `sk-…` API keys, JWTs (`eyJ….…​.…`), GitHub tokens, AWS access-key ids,
 *    Slack tokens.
 *
 * Only when `hidePii` is true: email addresses and phone numbers
 * (international `+…`, PH `09…`/`639…`, dashed `###-###-####`).
 */
object ExportRedactor {

    const val MASK = "***"

    private val AUTHORIZATION = Regex(
        """(?i)\b(authorization)(\s*[:=]\s*)("[^"]*"|'[^']*'|[^\s,;]+)"""
    )
    private val BEARER = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]{8,}""")
    private val KEY_VALUE = Regex(
        """(?i)\b(api[_-]?key|access[_-]?token|refresh[_-]?token|auth[_-]?token|id[_-]?token|token|secret|client[_-]?secret|password|passwd|pwd)(\s*[:=]\s*)("[^"]*"|'[^']*'|[^\s,;]+)"""
    )
    private val SK_KEY = Regex("""\bsk-(?:proj-|ant-|live-|test-)?[A-Za-z0-9_-]{8,}""")
    private val JWT = Regex("""\beyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{4,}""")
    private val GITHUB_TOKEN = Regex("""\b(?:ghp|gho|ghu|ghs|ghr|github_pat)_[A-Za-z0-9_]{8,}""")
    private val AWS_ACCESS_KEY = Regex("""\bAKIA[0-9A-Z]{16}\b""")
    private val SLACK_TOKEN = Regex("""\bxox[bpars]-[A-Za-z0-9-]{8,}""")

    private val EMAIL = Regex("""\b[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}\b""")
    private val PHONE_INTL = Regex("""\+\d[\d ()\-]{7,}\d""")
    private val PHONE_PH = Regex("""(?<!\d)(?:09|639)\d{9}(?!\d)""")
    private val PHONE_DASHED = Regex("""\b\d{3}[\- ]\d{3}[\- ]\d{4}\b""")

    fun redact(
        text: String,
        hidePii: Boolean = false,
        secretValues: Collection<String> = emptyList(),
    ): String {
        var out = text
        // 1) Host-supplied literal secrets, longest first so a short value
        //    cannot partially consume a longer one.
        secretValues
            .filter { it.length >= 4 }
            .sortedByDescending { it.length }
            .forEach { secret -> out = out.replace(secret, MASK) }
        // 2) Credential shapes.
        out = AUTHORIZATION.replace(out) { "${it.groupValues[1]}${it.groupValues[2]}$MASK" }
        out = BEARER.replace(out, "Bearer $MASK")
        out = KEY_VALUE.replace(out) { "${it.groupValues[1]}${it.groupValues[2]}$MASK" }
        out = SK_KEY.replace(out, MASK)
        out = JWT.replace(out, MASK)
        out = GITHUB_TOKEN.replace(out, MASK)
        out = AWS_ACCESS_KEY.replace(out, MASK)
        out = SLACK_TOKEN.replace(out, MASK)
        // 3) Optional PII.
        if (hidePii) {
            out = EMAIL.replace(out, MASK)
            out = PHONE_INTL.replace(out, MASK)
            out = PHONE_PH.replace(out, MASK)
            out = PHONE_DASHED.replace(out, MASK)
        }
        return out
    }

    /** Applies [redact] to every text-bearing field of each message. */
    fun redactMessages(
        messages: List<ExportMessage>,
        options: ExportOptions,
        secretValues: Collection<String> = emptyList(),
    ): List<ExportMessage> = messages.map { msg ->
        msg.copy(
            text = redact(msg.text, options.hidePii, secretValues),
            toolSteps = msg.toolSteps.map { redact(it, options.hidePii, secretValues) },
            attachmentNames = msg.attachmentNames.map { redact(it, options.hidePii, secretValues) },
            screenshotNames = msg.screenshotNames.map { redact(it, options.hidePii, secretValues) },
            model = msg.model?.let { redact(it, options.hidePii, secretValues) },
        )
    }
}
