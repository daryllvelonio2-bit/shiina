package com.example.shiina.core.proactive

import com.example.shiina.core.learn.memory.SensitiveFilter
import java.text.Normalizer

/**
 * Shared handling for text derived from learning that is persisted (sentences, topic names, contact display names). URLs, tracking numbers, and phone numbers are kept as-is:
 * those are exactly what the user will look for later; only login credentials are blocked ([sensitive]).
 */
internal object LearnText {
    fun nfkc(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC)

    /**
     * Whether derived persistent text (sentences, topic names, contact display names) passes the sensitive-information gate: beyond the main program's [SensitiveFilter],
     * also check the login-credential forms it does not recognize ([authCode]). A hit drops the whole entry. [full] is the cleaned, untruncated whole text.
     */
    fun sensitive(full: String): Boolean = SensitiveFilter.hit(full) != null || authCode(nfkc(full))

    // The character set does not start with a colon ("[:" might be read as the start of a named character class in Android's regex engine); the colon goes later.
    /**
     * Before a digest's one-sentence overview is persisted: cleaned to one line; a sentence failing the sensitive gate is dropped whole (null); capped at the length limit
     * (mainly [LearnTuning.BRIEF_MAX_CJK] for CJK text, otherwise [LearnTuning.BRIEF_MAX]). Empty is null.
     */
    fun brief(raw: String): String? {
        val full = NoticeFilter.clean(raw, 1_000)
        if (full.isEmpty() || sensitive(full)) return null
        val max = if (mostlyCjk(full)) LearnTuning.BRIEF_MAX_CJK else LearnTuning.BRIEF_MAX
        // Counted in characters (code points), not UTF-16 units: fifty CJK characters are fifty.
        val end = if (full.codePointCount(0, full.length) <= max) full.length else full.offsetByCodePoints(0, max)
        return full.substring(0, end).trim().ifEmpty { null }
    }

    /** CJK characters (Han, kana, Hangul) make up 30 percent or more of the text. */
    private fun mostlyCjk(s: String): Boolean {
        var cjk = 0
        var total = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (!Character.isWhitespace(cp)) {
                total++
                val script = Character.UnicodeScript.of(cp)
                if (script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA ||
                    script == Character.UnicodeScript.KATAKANA || script == Character.UnicodeScript.HANGUL) cjk++
            }
            i += Character.charCount(cp)
        }
        return total > 0 && cjk * 10 >= total * 3
    }

    // Digits are always written \p{Nd} (decimal digits of various scripts; same meaning on desktop JVM and Android), never \d; whitespace only space and tab
    // (text arrives already cleaned to one line). No ignore-case (on JVM that defaults to ASCII only): lowercase the whole text first; word lists are all lowercase.
    private const val CODE = "(?:[a-z]{1,3}-)?\\p{Nd}{4,}|\\p{Nd}{3}[ -]\\p{Nd}{3,4}"
    private const val GAP = "[ \t:?=,()\\[\"']{0,4}(?:(?:is|was|are|es|e)[ \t]*[:]?[ \t]*)?"
    // After a password-class word, alphanumerics may follow ("password abc12345"), but a digit is required: otherwise any following word in a Latin-alphabet language would count.
    private const val SECRET = "(?=[a-z0-9]*\\p{Nd})[a-z0-9]{4,}"

    // Names for "codes used to sign in or confirm identity" that [SensitiveFilter] does not recognize. Only this class: pickup codes, redemption codes, invite codes, postal codes and the like are not credentials and are not here.
    private const val AUTH_WORDS =
        "login code|sign-in code|verification code|auth code|authentication code|confirmation code|confirm code|security code|one-time code|otp|registration code|sign-up code|binding code|approval code|transaction code|withdrawal code|" +
            "login passcode|sign-in passcode|auth passcode|security passcode|confirmation passcode|registration passcode|binding passcode|" +
            "auth number|security number|confirmation number|pin code|passcode|" +
            "auth code|security code|confirmation code|verification code|login code|sign-in code|" +
            "c[oó]digo de (?:verificaci[oó]n|verificação|seguridad|segurança|confirmaci[oó]n|confirmação|acceso|acesso)|" +
            "код (?:подтверждения|проверки|доступа|авторизации|для входа)|проверочный код|" +
            "kode (?:verifikasi|otp|keamanan|konfirmasi|login|masuk)|" +
            "رمز التحقق|رمز التأكيد|رمز الدخول|کد تایید|کد تأیید|کد ورود"
    // How "password" is written in forms and languages [SensitiveFilter] does not recognize.
    private const val PASSWORD_WORDS =
        "password|one-time password|passcode|pin password|contraseña|senha|пароль|kata sandi|كلمة المرور|رمز عبور"
    private val AUTH_THEN_CODE = Regex("(?:$AUTH_WORDS)$GAP(?:$CODE)")
    private val PASSWORD_THEN_SECRET = Regex("(?:$PASSWORD_WORDS)$GAP$SECRET")
    private val CODE_THEN_AUTH =
        Regex("(?<!\\p{Nd})\\p{Nd}{4,}[ \t]+(?:is|are|was|were)(?:[ \t]+(?:your|the|my))?[ \t]+(?:$AUTH_WORDS|$PASSWORD_WORDS)")
    private val SPACES = Regex("[ \t]+")

    // In English, a bare "code": if the preceding word says it is not a credential (zip code, error code...), it does not count. With a colon, equals sign, or "is" in between, 4 digits count;
    // separated by spaces only, 5+ digits are required -- 4-digit ones are mostly years ("... of Code 2026").
    private val ENGLISH_CODE = Regex(
        "(?<![a-z])codes?(?![a-z])(?:[ \t]*(?:[:=]|(?:is|was)(?![a-z])[ \t]*[:]?)[ \t]*(?:$CODE)" +
            "|[ \t]{1,2}(?:(?:[a-z]{1,3}-)?\\p{Nd}{5,}|\\p{Nd}{3}[ -]\\p{Nd}{3,4}))",
    )
    private val CODE_IS_YOUR = Regex("(?<!\\p{Nd})\\p{Nd}{4,} is (?:your|the) (?:[a-z-]+ ){0,3}?code(?![a-z])")
    private val NOT_AUTH = setOf(
        "zip", "postal", "post", "area", "country", "dial", "error", "status", "exit", "return", "response", "http",
        "promo", "promotion", "coupon", "discount", "voucher", "invite", "invitation", "referral",
        "pickup", "collection", "tracking", "booking", "reservation", "order", "product", "item", "model",
        "qr", "bar", "source", "color", "colour", "dress", "course", "class", "room", "gate", "door",
    )

    /**
     * Does it look like it carries a login credential: "login code 482913", "482913 is your login code", "Your code is 482913" and the like -- a credential name right next to
     * a code of 4+ digits (only a very short connector allowed between). [nfkc] is width-normalized text. This is only the literally checkable part, not a guarantee.
     */
    fun authCode(nfkc: String): Boolean {
        val t = nfkc.lowercase()
        if (AUTH_THEN_CODE.containsMatchIn(t) || PASSWORD_THEN_SECRET.containsMatchIn(t) || CODE_THEN_AUTH.containsMatchIn(t)) return true
        // A code with spaces between its digits ("login code 4 8 2 9 1 3"): remove whitespace and check again. Only for "code" names: the password rule recognizes alphanumerics after it,
        // removing whitespace would merge the following whole sentence into one word ("senha alterada em 12 de ..."); English "code" also looks at the preceding word and cannot be merged.
        val compact = SPACES.replace(t, "")
        if (AUTH_THEN_CODE.containsMatchIn(compact)) return true
        if (ENGLISH_CODE.findAll(t).any { wordBefore(t, it.range.first) !in NOT_AUTH }) return true
        return CODE_IS_YOUR.findAll(t).any { m ->
            val at = m.value.lastIndexOf("code")
            wordBefore(t, m.range.first + at) !in NOT_AUTH
        }
    }

    /** The English word immediately before [index] (separated by spaces or hyphens); empty string when there is none. */
    private fun wordBefore(s: String, index: Int): String {
        var end = index
        while (end > 0 && (s[end - 1] == ' ' || s[end - 1] == '-' || s[end - 1] == '\t')) end--
        var start = end
        while (start > 0 && s[start - 1] in 'a'..'z') start--
        return s.substring(start, end)
    }
}
