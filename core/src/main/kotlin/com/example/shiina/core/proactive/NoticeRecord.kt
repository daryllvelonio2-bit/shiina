package com.example.shiina.core.proactive

/**
 * A local record of one notification. All text comes from the app that posted the notification (anyone can message the user), so treat it only as data:
 * do not parse links, do not treat it as instructions, do not render formatting. It is sanitized by [NoticeFilter.sanitize] before entering [NoticeInbox].
 *
 * [key] is the system notification key (which carries the app's own tag and may contain arbitrary characters); [postedAtMs] is the post time recorded by the system,
 * not a display time filled in by the app itself. The following fields are notification features used for filtering.
 */
data class NoticeRecord(
    val key: String,
    val packageName: String,
    val postedAtMs: Long,
    val title: String,
    val text: String,
    val messages: List<NoticeMessage> = emptyList(),
    /** A notification in conversation style (MessagingStyle). */
    val conversation: Boolean = false,
    val ongoing: Boolean = false,
    val groupSummary: Boolean = false,
    val foregroundService: Boolean = false,
    val clearable: Boolean = true,
    val category: String? = null,
    /**
     * Who said this line: only present when the notification itself puts "who" in the body and it is not the same as the conversation name (someone in a group).
     * Split out by [NoticeShapes] according to the app's format; null when it cannot be split out, for direct messages, and for non-chat notifications. For conversation-style notifications: when there is a conversation name, it is the speaker the system wrote in the title
     * (of the newest received message); see [messages] for each message's sender.
     */
    val sender: String? = null,
    /** Whether this is a group chat (true) or a direct message with one person (false); null when undetectable or not a chat. Also determined by [NoticeShapes]. */
    val group: Boolean? = null,
    /**
     * The conversation name (group name) the system separately provides for conversation-style notifications. When present, the system writes [title] as "conversation name: speaker" -- the speaker changes with every message,
     * so it cannot be used to identify the conversation. [NoticeShapes] replaces [title] with it; null for notifications without conversation style and for direct messages.
     */
    val conversationTitle: String? = null,
    /**
     * A conversation-style group chat where the system gave no conversation name: the system then writes [title] as the speaker of the newest message, not the conversation's name.
     * Using it to identify the conversation would make everyone in the group their own "conversation" and merge them with same-named direct messages; so such notifications record no contact (see [ContactPool.apply]).
     */
    val titleIsSpeaker: Boolean = false,
    /** The system says this notification makes no sound and does not pop up (importance below "default"); treated as audible when unknown. See [LiveUpdates]. */
    val silent: Boolean = false,
) {
    /** The one line shown to people and the model: in groups it carries who said it ("Zhang San: See you tomorrow"); otherwise it is just the body text. */
    val said: String get() = if (sender.isNullOrBlank()) text else "$sender: $text"
}

/** One message in conversation style; [sender] may be absent (sent by self, or not provided by the app). */
data class NoticeMessage(val sender: String?, val text: String, val atMs: Long)
