package com.example.shiina.core.run.record

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import com.example.shiina.core.tool.Verb

/**
 * Redaction for run records: text typed into password fields and API-Key-shaped strings are all recorded as `***`.
 * When the caller is unsure whether the target is a password field, treat it as one (better to record less).
 */
object Redactor {
    const val MASK = "***"

    private val SK_KEY = Regex("""\bsk-[A-Za-z0-9_\-]{16,}""")
    private val BEARER = Regex("""\bBearer\s+[A-Za-z0-9._~+/=\-]{8,}""")
    private val GOOGLE_KEY = Regex("""\bAIza[0-9A-Za-z_\-]{30,}""")
    /** Google Google's new-format auth key: starts with `AQ.`, followed by a long run of base64url characters. */
    private val GOOGLE_AUTH_KEY = Regex("""\bAQ\.[0-9A-Za-z_\-]{20,}""")
    private val GITHUB_TOKEN = Regex("""\bgh[pousr]_[A-Za-z0-9]{20,}""")
    /** IMP-160: xAI API keys (`xai-...`, long base64url/alphanumeric run). */
    private val XAI_KEY = Regex("""\bxai-[A-Za-z0-9_\-]{16,}""")
    /** IMP-160: Telegram bot tokens (`<bot_id>:AA...`, id 8-12 digits, 35-char secret part). */
    private val TELEGRAM_BOT = Regex("""\b\d{8,16}:[A-Za-z0-9_\-]{30,}""")

    /** [secretField]:[secretField]: the port reports this input's target is a password field. */
    /** [verb]:[verb]: the action the called tool performs (null for an unknown tool). */
    fun args(verb: Verb?, argsJson: String, secretField: Boolean): String {
        if (verb == Verb.MemorySave || verb == Verb.MemoryEdit) return maskFields(argsJson, MEMORY_ARGS)
        if (verb == Verb.Script) return script(argsJson)
        if (verb == Verb.PhoneCommand) return maskFields(argsJson, setOf("command"))
        // The text filtered while reading notifications is mostly people's names and conversation names in those notifications: not recorded, same as the raw notification text
        if (verb == Verb.NoticesRead) return maskFields(argsJson, setOf("query"))
        if (verb == Verb.PhoneRun) return phoneRun(argsJson)
        if (verb != Verb.TypeText || !secretField) return text(argsJson)
        val o = try {
            Json.parseToJsonElement(argsJson) as? JsonObject
        } catch (e: SerializationException) {
            null
        } ?: return MASK // Unparseable: record nothing at all, rather lose information
        val masked = if ("text" in o) JsonObject(o + ("text" to JsonPrimitive(MASK))) else o
        return text(masked.toString())
    }

    /** Input in a conditional phone command may be a password; mask the whole field. */
    private fun phoneRun(argsJson: String): String {
        val o = try { Json.parseToJsonElement(argsJson) as? JsonObject } catch (e: SerializationException) { null } ?: return MASK
        val commands = o["commands"] as? JsonArray ?: return text(argsJson)
        val hidden = JsonArray(commands.map { command ->
            val item = command as? JsonObject ?: return@map command
            if ("text" !in item || item["op"] != JsonPrimitive("type")) item
            else JsonObject(item + ("text" to JsonPrimitive(MASK)))
        })
        return text(JsonObject(o + ("commands" to hidden)).toString())
    }

    /**
     * web_script web_script source: text the script must type may be written in any form (handed to shiina.type, stored in a variable first, concatenated),
     * which like type_text cannot be known to target a password field, so treat it as one throughout: every string literal in the source is masked, keeping only the quote kind (template strings keep the `${...}` positions).
     */
    private fun script(argsJson: String): String {
        val o = try { Json.parseToJsonElement(argsJson) as? JsonObject } catch (e: SerializationException) { null } ?: return MASK
        val code = (o["code"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return text(argsJson)
        val masked = STRING_LITERAL.replace(code) { m ->
            val q = m.value.first()
            val body = m.value.substring(1, m.value.length - 1)
            if (body.isEmpty()) m.value
            else if (q == '`') "`" + TEMPLATE_HOLE.findAll(body).joinToString("") { h -> MASK + STRING_LITERAL.replace(h.value) { "'$MASK'" } } + MASK + "`"
            else "$q$MASK$q"
        }
        return text(JsonObject(o + ("code" to JsonPrimitive(masked))).toString())
    }

    private val NOTICE_TEXT_FIELDS = setOf("chat", "sender", "text")

    /** Before a tool result enters the run record: memory content and notes written at hand-back are not recorded (ids and kinds still are). */
    fun result(verb: Verb?, content: JsonObject): JsonObject = when (verb) {
        Verb.MemorySearch -> (content["memories"] as? JsonArray)?.let { arr ->
            JsonObject(content + ("memories" to JsonArray(arr.map { m ->
                (m as? JsonObject)?.let { if ("content" in it) JsonObject(it + ("content" to JsonPrimitive(MASK))) else it } ?: JsonPrimitive(MASK)
            })))
        } ?: content
        // Raw notification text read and sentences written from it do not enter the run record (only two days are kept locally; do not keep them longer via records): time, app, and counts still are.
        Verb.NoticesRead -> JsonObject(content.mapValues { (k, v) ->
            if ((k == "items" || k == "notes") && v is JsonArray) JsonArray(v.map { item ->
                (item as? JsonObject)?.let { o -> JsonObject(o.mapValues { (f, x) -> if (f in NOTICE_TEXT_FIELDS) JsonPrimitive(MASK) else x }) } ?: JsonPrimitive(MASK)
            }) else v
        })
        // Content of a notification-reminder turn (history_read marks it notice) is raw notification text from another app: like notices_read it does not enter the run record
        // ((turn number, status, and time still do). Unmasked, looking that turn up again inside a task would leave the raw notification text in an exportable record
        Verb.HistoryRead -> noticeOutcomeMasked(content).let { top ->
            (top["turns"] as? JsonArray)?.let { arr ->
                JsonObject(top + ("turns" to JsonArray(arr.map { t -> (t as? JsonObject)?.let(::noticeOutcomeMasked) ?: t })))
            } ?: top
        }
        Verb.HandToUser -> if ("userNote" in content) JsonObject(content + ("userNote" to JsonPrimitive(MASK))) else content
        Verb.PhoneCommand -> if ("output" in content) JsonObject(content + ("output" to JsonPrimitive(MASK))) else content
        else -> content
    }

    private fun noticeOutcomeMasked(o: JsonObject): JsonObject =
        if ((o["notice"] as? JsonPrimitive)?.booleanOrNull == true && "outcome" in o) JsonObject(o + ("outcome" to JsonPrimitive(MASK))) else o

    private fun maskFields(argsJson: String, fields: Set<String>): String {
        val o = try {
            Json.parseToJsonElement(argsJson) as? JsonObject
        } catch (e: SerializationException) {
            null
        } ?: return MASK
        return text(JsonObject(o.mapValues { (k, v) -> if (k in fields) JsonPrimitive(MASK) else v }).toString())
    }

    private val STRING_LITERAL = Regex("""'(?:\\.|[^'\\])*'|"(?:\\.|[^"\\])*"|`(?:\\.|[^`\\])*`""")
    /** ${...} inside a template string: the expression is not a literal, its position is kept, and the surrounding text is masked. */
    private val TEMPLATE_HOLE = Regex("""\$\{[^}]*\}""")
    private val MEMORY_ARGS = setOf("content", "quote", "keywords")

    /**
     * Words for one-time codes and the like.
     * IMP-160: CJK labels count too — Chinese (验证码, 短信验证码, 动态码),
     * Japanese (認証コード, 確認コード), Korean (인증번호, 확인 코드) — so a
     * CJK OTP message masks its digits like an English one. The CJK
     * alternatives carry no word boundaries (CJK text has none); they are
     * matched as substrings.
     */
    private val CODE_WORD = Regex(
        """(?i:\b(?:verification|code|otp|passcode|pin|2fa|sms|password)\b)""" +
            """|验证码|短信验证码|动态码|校验码|认证码|認証コード|確認コード|ワンタイム|認定番号|인증번호|확인.?코드|인증.?코드"""
    )
    /** 4–8 4-8 digits, with an optional single space or hyphen between them ("4 8 2 9 1 3", "482-913"). */
    private val CODE_DIGITS = Regex(
        """(?<![\d.¥$€£₩₹])(?<!\d,)(?<![¥$€£₩₹] )\d(?:[ \-]?\d){3,7}(?!\d)(?!\.\d)(?!,\d{3}(?!\d))""" +
            // followed by a unit, a year, or a currency means a quantity, not a code
            """(?!\s*(?:years?|months?|days?|minutes?|hours?|seconds?|yuan|jin|items?|pieces?|people|times?|units?|meters?|metres?|kilometers?|kilometres?|grams?|kilograms?|tons?|degrees?|°C|°|%|‰|[¥$€£₩₹]|(?i:km|kg|mb|gb|kb|ms|cm|mm|mah|rmb|usd|cny|eur|gbp|krw|inr)\b|원|円|元))""",
    )
    /** At most a few characters between a code and such a word (either side counts). */
    private const val CODE_WINDOW = 24

    /**
     * Outbound trace data ([com.example.shiina.core.run.trace.TracePayload]) goes through it: besides [text]'s recognized keys, one-time codes are also masked -
     * 4-8 digit numbers with a "verification", "SMS", or "code"-like word within [CODE_WINDOW] characters before or after.
     * The evidence ledger (for verification, kept on this device) does not go through it: verification codes stay as-is, provable only when the user asks "what is the verification code".
     */
    fun evidence(s: String): String {
        val t = text(s)
        val words = CODE_WORD.findAll(t).map { it.range }.toList()
        if (words.isEmpty()) return t
        return CODE_DIGITS.replace(t) { m ->
            val near = words.any { w -> m.range.first - w.last in 1..CODE_WINDOW + 1 || w.first - m.range.last in 1..CODE_WINDOW + 1 }
            if (near) MASK else m.value
        }
    }

    fun text(s: String): String {
        var out = s
        for (re in listOf(SK_KEY, XAI_KEY, TELEGRAM_BOT, GOOGLE_KEY, GOOGLE_AUTH_KEY, GITHUB_TOKEN)) out = re.replace(out, MASK)
        return BEARER.replace(out, "Bearer $MASK")
    }

    // ---------- ---------- web network data ----------

    data class Network(val url: String?, val body: String?, val headers: Map<String, String>?)

    /**
     * Web network data (URL, response body, headers) always goes through it before leaving the network record: the same copy goes to the model, into verification evidence, and into the run record.
     * Query parameters, JSON/form fields, and header values whose names look like credentials are recorded as `***` (judged by word: author and keyword do not count);
     * OAuth a code and state in an OAuth redirect back are masked too; additionally JWTs, long mixed strings (upper+lowercase letters plus digits), and keys recognized by [text] are masked.
     */
    fun network(url: String? = null, body: String? = null, headers: Map<String, String>? = null): Network = Network(
        url = url?.let { values(maskUrl(it), slash = false) },
        body = body?.let { values(maskBody(it), slash = true) },
        headers = headers?.mapValues { (k, v) -> if (secretName(k)) MASK else values(v, slash = true) },
    )

    /**
     * Data read from the page by read scripts and site commands (JSON): the same rules as a network response body (credential-named fields, JWTs, long mixed strings, keys),
     * except long strings are not recognized across slashes (results often contain URLs; judge each path segment separately).
     */
    fun pageData(s: String): String = values(maskBody(s), slash = false)

    private val SECRET_WORDS = setOf(
        "token", "tokens", "secret", "password", "passwd", "pwd", "passcode", "session", "sessionid", "sessid", "sid",
        "auth", "authorization", "csrf", "xsrf", "signature", "sig", "otp", "cookie", "credential", "credentials",
        "apikey", "jwt", "bearer", "pin", "privatekey",
    )
    private val SECRET_COMPOUNDS = setOf("apikey", "accesskey", "secretkey", "privatekey", "clientsecret", "sessionkey", "authkey")
    private val CASE_BOUNDARY = Regex("(?<=[a-z0-9])(?=[A-Z])")
    private val WORD_SPLIT = Regex("[^A-Za-z0-9]+")

    /** Split the name into words (camelCase, underscores, hyphens) and look for a credential-like word. */
    internal fun secretName(name: String): Boolean {
        val words = name.split(WORD_SPLIT).flatMap { it.split(CASE_BOUNDARY) }.map { it.lowercase() }.filter { it.isNotEmpty() }
        return words.any { it in SECRET_WORDS } || words.joinToString("") in SECRET_COMPOUNDS
    }

    private val OAUTH_MARKERS = setOf("state", "redirect_uri", "client_id", "code_verifier")
    private val OAUTH_RESULTS = setOf("code", "state")

    /** a=b&c=d in a query string or fragment: values of credential-named fields are masked; OAuth-redirect-like ones (with state, etc., and carrying code or credentials) mask code and state too. [bareKey]: a bare key also counts as credentials. */
    private fun maskParams(q: String, bareKey: Boolean): String {
        val parts = q.split('&')
        val names = parts.map { it.substringBefore('=').lowercase() }
        val oauth = names.any { it in OAUTH_MARKERS } && (names.contains("code") || names.any { secretName(it) })
        return parts.joinToString("&") { p ->
            val eq = p.indexOf('=')
            if (eq <= 0) return@joinToString p
            val name = p.substring(0, eq)
            val n = name.lowercase()
            val hide = secretName(name) || (bareKey && n == "key") || (oauth && n in OAUTH_RESULTS)
            if (hide) "$name=$MASK" else p
        }
    }

    private fun maskUrl(u: String): String {
        val hash = u.indexOf('#')
        val beforeHash = if (hash >= 0) u.substring(0, hash) else u
        val fragment = if (hash >= 0) u.substring(hash + 1) else null
        val q = beforeHash.indexOf('?')
        val base = if (q >= 0) beforeHash.substring(0, q + 1) + maskParams(beforeHash.substring(q + 1), bareKey = true) else beforeHash
        return if (fragment == null) base else base + "#" + if ('=' in fragment) maskParams(fragment, bareKey = true) else fragment
    }

    private val JSON_PAIR = Regex(""""((?:[^"\\]|\\.){1,100})"(\s*:\s*)("(?:[^"\\]|\\.)*"|-?\d[\d.eE+\-]*|true|false|null)""")
    private val FORM = Regex("""^[^\s{}\[\]"<>]+=[^\s]*$""")

    private fun maskBody(b: String): String {
        if (FORM.matches(b)) return maskParams(b, bareKey = false)
        return JSON_PAIR.replace(b) { m ->
            if (secretName(m.groupValues[1])) "\"${m.groupValues[1]}\"${m.groupValues[2]}\"$MASK\"" else m.value
        }
    }

    private val JWT = Regex("""\beyJ[A-Za-z0-9_\-]{8,}\.[A-Za-z0-9_\-]{8,}\.[A-Za-z0-9_\-]{8,}""")
    private val LONG_WITH_SLASH = Regex("""[A-Za-z0-9_\-+/=]{32,}""")
    private val LONG = Regex("""[A-Za-z0-9_\-+=]{32,}""")

    /** JWTs, long mixed strings, and known-format keys in values. URLs are judged segment by segment, not across slashes. */
    private fun values(s: String, slash: Boolean): String {
        var out = JWT.replace(s, MASK)
        out = (if (slash) LONG_WITH_SLASH else LONG).replace(out) { m ->
            val v = m.value
            if (v.any(Char::isUpperCase) && v.any(Char::isLowerCase) && v.any(Char::isDigit)) MASK else v
        }
        return text(out)
    }
}
