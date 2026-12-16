package com.example.shiina.core.model

import okhttp3.Request

/**
 * How a pasted API Key is accepted.
 *
 * OkHttp 4.12's `Headers.checkValue` accepts only tab and U+0020..U+007E. `\n`, `\r`, other control characters below 0x20,
 * and any character above 0x7E (Chinese, emoji, fullwidth symbols) throw [IllegalArgumentException] when a Request is built,
 * before the request is sent, where the caller's network try/catch cannot catch it.
 *
 * Invisible characters such as zero-width characters and BOM are stripped, and the rest can still be used as an ordinary Key. Newlines (`\n`, `\r`) and other characters that cannot go into a request header
 * are left as-is and marked by [Accepted.notice] as [Notice.IllegalCharacters]; callers must not send or save them.
 */
object ApiKeyText {
    enum class Notice {
        /** Nothing was stripped, and every character fits in a request header. */
        None,
        /** Only invisible characters such as zero-width characters and BOM were stripped; what remains is a usable Key. */
        InvisibleRemoved,
        /** Still contains characters that cannot go into a request header (including newlines). Those characters were not changed. */
        IllegalCharacters,
    }

    data class Accepted(val text: String, val notice: Notice)

    /**
     * Accept a Key from one input (a paste or character-by-character editing): strip invisible zero-width characters / BOM, change nothing else.
     * `\n` and `\r` stay in the original text and, like Chinese and emoji, count as not fitting in a request header.
     * Leading and trailing whitespace is kept for `trim()` at save time; ordinary spaces in the middle are also kept and passed to the provider as before.
     */
    fun accept(raw: String): Accepted {
        var removedInvisible = false
        val kept = StringBuilder(raw.length)
        for (c in raw) {
            if (isInvisible(c)) removedInvisible = true else kept.append(c)
        }
        val text = kept.toString()
        val notice = when {
            !isHeaderLegal(text) -> Notice.IllegalCharacters
            removedInvisible -> Notice.InvisibleRemoved
            else -> Notice.None
        }
        return Accepted(text, notice)
    }

    /**
     * The whole of [value] fits in an OkHttp header value. The empty string is fine; tab and U+0020..U+007E are fine;
     * other control characters and non-ASCII are not. The whole string about to go into the header is checked (including any `Bearer ` prefix).
     */
    fun isHeaderLegal(value: String): Boolean = value.all { c -> c == '\t' || c.code in 0x20..0x7E }

    /** Zero-width characters, BOM, and formatting characters that override text direction. These often come along on a paste and are not part of the key itself. */
    private fun isInvisible(c: Char): Boolean = when (c) {
        '\u061C', // ARABIC LETTER MARK
        '\u180E', // MONGOLIAN VOWEL SEPARATOR
        '\uFEFF', // BOM / ZERO WIDTH NO-BREAK SPACE
        -> true
        in '\u200B'..'\u200F', // ZWSP, ZWNJ, ZWJ, LRM, RLM
        in '\u202A'..'\u202E', // bidi embedding / override
        in '\u2060'..'\u2069', // word joiner, invisible operators, bidi isolates
        -> true
        else -> false
    }
}

/**
 * Put [value] into the header named [name]. Throws [ModelError.IllegalHeader] when invalid, without calling OkHttp
 * (OkHttp's [IllegalArgumentException] message contains the raw header text and would log the Key).
 */
fun Request.Builder.headerOrReject(name: String, value: String): Request.Builder {
    if (!ApiKeyText.isHeaderLegal(value)) throw ModelError.IllegalHeader(name)
    return header(name, value)
}
