package com.example.shiina.core.safety.gate

import com.example.shiina.core.cap.root.ROOT_CONFIRM_APP
import com.example.shiina.core.model.takeWhole

/**
 * Text on confirmation cards and notifications (plain-text rules). All fields are model-written: used as plain text only (no markup is parsed);
 * newlines and line separators collapse to spaces; control characters, zero-width characters and text-direction controls are removed;
 * the middle dot and colons in fields are replaced with other symbols, so fake fields like "· Amount:" cannot be assembled.
 *
 * Wording normally comes from host string resources; here fixed English is used to describe what is handed to the host's notification channel (same approach as ResultDelivery);
 * the host assembles notifications/cards from this and never splices model fields itself. P31 (core; ConfirmationCopy plain subset).
 */
object ConfirmationCopy {
    /** Characters of content shown in the collapsed line. */
    const val CONTENT_MAX = 60
    /** Max characters of content shown in the expanded card and notification (matches the limit at declaration time). */
    const val DETAIL_MAX = 200
    /** Note on the confirmation card: only the action declared here needs your approval, and only for this once. */
    const val NOTE = "Only the action shown here is approved, once."

    fun actionLabel(action: IrrevAction): String = when (action) {
        IrrevAction.send -> "Send"
        IrrevAction.pay -> "Pay"
        IrrevAction.delete -> "Delete"
        IrrevAction.order -> "Order"
        IrrevAction.submit -> "Submit"
        IrrevAction.other -> "Action"
    }

    /** A root command lives in no app: the card title says root command, the "where" field says the whole phone, and the full command is shown (only things that change something are asked about). */
    private fun root(r: ConfirmationRequest) = r.app == ROOT_CONFIRM_APP

    fun title(r: ConfirmationRequest): String =
        if (root(r)) "Confirm root command" else "Confirm ${actionLabel(r.action)}"

    /** The collapsed line: "In <app name> · Target:<who> · Content:<first 60 chars> · Amount:<how much>"; empty fields are omitted. */
    fun body(r: ConfirmationRequest, appName: String): String =
        fields(r, appName, CONTENT_MAX).joinToString(" · ")

    /** The expanded card/notification body: one field per line, content shown in full (at most 200 chars). */
    fun detail(r: ConfirmationRequest, appName: String): String =
        fields(r, appName, if (root(r)) Int.MAX_VALUE else DETAIL_MAX).joinToString("\n")

    private fun fields(r: ConfirmationRequest, appName: String, contentMax: Int): List<String> {
        val content = plain(r.content).let { if (it.length > contentMax) it.takeWhole(contentMax) + "…" else it }
        return listOfNotNull(
            "In ${if (root(r)) "the whole phone" else plain(appName)}",
            plain(r.target).takeIf { it.isNotEmpty() }?.let { "Target: $it" },
            content.takeIf { it.isNotEmpty() }?.let { "Content: $it" },
            r.amount?.let(::plain)?.takeIf { it.isNotEmpty() }?.let { "Amount: $it" },
        )
    }

    private val INVISIBLE = Regex("[\\u061C\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2069\\uFEFF]")
    private val SPACES = Regex("[\\s\\u2028\\u2029\\u0085\\u00A0\\u3000]+")

    private fun plain(s: String): String = s.replace(INVISIBLE, "").replace(SPACES, " ")
        .filterNot { Character.isISOControl(it) }
        .replace('·', '/').replace(':', '∶').replace('\uFF1A', '∶')
        .trim()
}
