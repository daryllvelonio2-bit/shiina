package com.example.shiina.core.screen.observation

import com.example.shiina.core.model.takeWhole

/**
 * The fixed marker wrapped around untrusted content (web bodies and script results, network responses, other AIs' answers, channel messages) when handed to the model.
 * Wrap it only once, where the capability creates the observation and writes the tool result; later trimming and compression do not wrap again; the marker's meaning is explained once in the system prompt.
 * Escape any end marker inside the body so the body cannot close this layer early. The ledger records the original text without the marker.
 */
object Untrusted {
    const val OPEN = "<untrusted>"
    const val CLOSE = "</untrusted>"
    const val OVERHEAD = 2 + OPEN.length + CLOSE.length

    /**
     * Any-case closing tag inside a body, with optional whitespace around
     * the slash forms an attacker can write ("</UNTRUSTED>", "< / untrusted >").
     * Escaped case-insensitively (IMP-160): the exact-case replace let an
     * uppercase "</UNTRUSTED>" close the layer early.
     */
    private val CLOSE_ANY = Regex("<\\s*/\\s*untrusted\\s*>", RegexOption.IGNORE_CASE)

    /** Escape every closing-tag spelling in [text] so the body cannot close this layer. */
    fun escape(text: String): String = CLOSE_ANY.replace(text) { m ->
        "<\\/untrusted>"
    }

    /** Wrap it in the marker; empty text is returned as-is. */
    fun wrap(text: String): String = if (text.isEmpty()) text else "$OPEN\n" + escape(text) + "\n$CLOSE"

    /** Wrap it in a marker carrying its source, `<untrusted source="...">` (for things like mini-app query results); empty text is returned as-is. */
    fun wrap(text: String, source: String): String =
        if (text.isEmpty()) text else "<untrusted source=\"${source.replace("\"", "&quot;")}\">\n" + escape(text) + "\n$CLOSE"

    /** The whole wrapped field must still satisfy the tool's declared length cap; if the cut falls inside an emoji, back off one step. */
    fun wrapWithin(text: String, maxChars: Int): String {
        require(maxChars >= OVERHEAD)
        val escaped = escape(text)
        return if (escaped.isEmpty()) escaped else "$OPEN\n${escaped.takeWhole(maxChars - OVERHEAD)}\n$CLOSE"
    }
}
