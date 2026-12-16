package com.example.shiina.core.proactive

/**
 * Normalizes a chat notification into the form everything downstream recognizes: [NoticeRecord.title] is the conversation name (person or group), [NoticeRecord.sender] is who is speaking in a group,
 * [NoticeRecord.text] is only the message itself, [NoticeRecord.group] says whether it is a group. The unread count is not content and is removed. Pure function, run once after cleaning
 * ([NoticeFilter.sanitize]) and before entering the inbox; triage, reminders, digests, and contacts all use the normalized form afterwards.
 *
 * For conversation-style notifications (any app): conversation name and group-ness follow the system ([styled]), regardless of which app it is.
 *
 * For ones not using the system conversation style, a few chat apps squeeze "which conversation, who said it, which message number" into the title and body; those are split here per each app's format.
 * Only apps whose formats have been seen on a real device are split; other apps are not guessed at -- a wrong guess would split a non-chat notification into a spurious "speaker".
 *
 * Each app's format (structure only, not content):
 * - QQ group: seen on a real device, title "group name (13 new messages)", body "someone: that message".
 * - QQ direct message: **never seen on a real device**, guessed from "title is the other person, body has no 'someone: ' prefix".
 * - WeChat direct message: seen on a real device, title is the other person, body "[3]someone: that message", and "someone" is the title.
 * - WeChat group: **never seen on a real device**, guessed from "title is the group name, the 'someone' in the body is not the title".
 * The two guessed formats need real-device verification; before that, a wrong split mislabels that item's speaker and group/direct status.
 * Conversation-style notifications and other apps' notifications are left untouched. If an app changes its format, or an unseen format appears, anything unsplittable is left as-is, never guessed.
 *
 * Known misjudgment: in a direct message, the other person's message itself looking like "time: tomorrow" (QQ direct-message bodies have no prefix) will be taken as a group member named "time" speaking.
 * This only affects whose name that item displays under, not which conversation it counts toward.
 */
object NoticeShapes {
    private val QQ = setOf("com.tencent.mobileqq", "com.tencent.tim", "com.tencent.qqlite", "com.tencent.mobileqqi")
    private const val WECHAT = "com.tencent.mm"

    /** WeChat body prefix "[3 messages]" (bracketed unread count). */
    private val UNREAD_PREFIX = Regex("^\\[[0-9]+[^\\]]*\\]\\s*")
    /** "someone: that message": name is short and contains no colon. */
    private val SAID = Regex("^([^:]{1,40}): (.+)$")

    fun apply(r: NoticeRecord): NoticeRecord = when {
        // Conversation-style ones already distinguish who said what; rename the conversation to the system-provided one.
        r.conversation || r.messages.isNotEmpty() -> styled(r)
        r.packageName in QQ -> chat(r, ContactIdentity.withoutUnreadCount(r.title), r.text, privateWithoutPrefix = true)
        r.packageName == WECHAT -> chat(r, r.title, UNREAD_PREFIX.replace(r.text, ""), privateWithoutPrefix = false)
        else -> r
    }

    /**
     * Conversation-style group chat: the system writes the notification title as "conversation name: speaker" (speaker from the newest message), with the conversation name in a separate field.
     * Using the title as the conversation name would make every speaker in the same group another "conversation". When a conversation name exists, use it as the title and put the title's speaker into [NoticeRecord.sender]
     * (so the line used in reminders and triage carries who said it).
     *
     * Group-ness: whatever the system says; when the system did not say and a conversation name exists, treat as group (in the old format only group chats got a conversation name). System says no but a conversation name exists is undetectable --
     * the old format sets only the conversation name without saying group, and the new format can also name direct messages -- leave it for the model to judge, do not hard-call it a direct message.
     *
     * No conversation name: a direct message's title is already the other person, leave it. A group chat's (the system says group) title is the newest message's speaker, which cannot identify the conversation; note it.
     */
    private fun styled(r: NoticeRecord): NoticeRecord {
        val name = r.conversationTitle?.trim().orEmpty()
        if (name.isEmpty()) return if (r.group == true) r.copy(titleIsSpeaker = true) else r
        val rest = r.title.trim().removePrefix(name).trimStart()
        val speaker = if (rest.startsWith(":")) rest.drop(1).trim() else ""
        // A speaker equal to the conversation name (a direct message named after the other person) is not recorded separately, same as in [chat].
        return r.copy(title = name, sender = speaker.takeIf { it.isNotEmpty() && it != name }, group = if (r.group == false) null else true)
    }

    /**
     * [title] and [text] have the unread count removed. When the body is "someone: that message": if someone is the title it is a direct message, otherwise someone in a group.
     * When the body does not look like that: apps with [privateWithoutPrefix] (QQ) count as direct messages; otherwise undetectable.
     */
    private fun chat(r: NoticeRecord, title: String, text: String, privateWithoutPrefix: Boolean): NoticeRecord {
        val m = if (title.isBlank()) null else SAID.matchEntire(text)
        val name = m?.groupValues?.get(1)?.trim().orEmpty()
        return when {
            m == null || name.isEmpty() -> r.copy(title = title, text = text, sender = null, group = if (privateWithoutPrefix && title.isNotBlank()) false else null)
            name == title.trim() -> r.copy(title = title, text = m.groupValues[2].trim(), sender = null, group = false)
            else -> r.copy(title = title, text = m.groupValues[2].trim(), sender = name, group = true)
        }
    }
}
