package com.example.shiina.core.proactive

import com.example.shiina.core.learn.memory.SensitiveFilter

/**
 * How a contact's identity is computed. Uses [Title]; the other two are kept only so ids previously computed with them can still be recognized (stored contacts, the "never record again" list).
 *
 * Why not the notification key: the key is set by the posting app itself and is not guaranteed one-per-conversation. Both kinds have been seen on real devices: some apps use one fixed key per conversation;
 * some apps' notification ids increment upward, so the same group gets a new key after a while. For untested apps there is no way to know which kind it is, so the key is not used to identify conversations.
 */
enum class ContactIdStrategy(val prefix: String) {
    /** Notification key only (no longer used): requires one key per conversation, which does not hold. */
    Key("k"),
    /**
     * Conversation name only (currently used): within one app, the same name is the same contact. The name is the notification's conversation name with the unread count removed
     * (conversation-style group chats use the system-provided conversation name, see [NoticeShapes]).
     * Cost: two conversations with exactly the same name inside one app merge into one; a stranger changing their nickname to a contact's also merges in.
     * Contacts enter tasks with only a name and relationship, no message content, so this cost is acceptable. When the user changes the other party's remark name, it counts as a new contact from scratch.
     */
    Title("t"),
    /** Both key and conversation name (formerly used): a key change makes another contact, see above. */
    KeyAndTitle("b"),
}

/**
 * A contact's identity is computed by us, not named by the model: only (package name, notification key, title), one pure function.
 * The id is the first few hex digits of a SHA-256 (the same method as [NoticeDedup.idOf]), prefixed with the strategy letter: the id contains no name and the key cannot be derived from it,
 * and when the strategy changes, old ids (including those in "never record again") cannot collide with new ones.
 *
 * Known limitation: group members are not recorded individually; one group is one "group"-type contact. Apps that do not use the system conversation style and carry varying things in the title
 * (formats other than the unread count recognized here) still split one conversation apart: add support format by format as they appear ([withoutUnreadCount]).
 */
object ContactIdentity {
    /** The computed identity; [name] is this notification's display name (cleaned, past the sensitive gate), null when none can be given. */
    data class Identity(val id: String, val name: String?)

    // Seen on real devices: some apps' titles are "group name (2 new messages)"; when the count changes the title changes. Larger counts are also written as "99+" or "99 or more".
    private val UNREAD_COUNT = Regex("\\s*\\(\\s*[0-9]+\\+?\\s*(?:new messages|messages|unread(?: messages)?|items?)\\s*\\)$")
    // Formerly-recognized format (without "99+"): only used to recompute old ids; do not change.
    private val LEGACY_UNREAD_COUNT = Regex("\\s*\\(\\s*[0-9]+\\s*(?:new messages|messages|unread(?: messages)?|items?)\\s*\\)$")

    /**
     * Removes the unread count at the end of a title ("(2 new messages)" and the like): it is not part of the name. Without removal, every additional unread message in the same conversation becomes another contact,
     * never accumulating enough days, and one the user deleted returns with a different count. Only a trailing "(n new messages)" form is recognized; parentheses and digits elsewhere in the name are untouched.
     */
    internal fun withoutUnreadCount(cleanTitle: String): String = UNREAD_COUNT.replace(cleanTitle, "")

    /**
     * Conversation name: cleaned, trailing unread count removed, capped at [LearnTuning.CONTACT_NAME_MAX]. Display name and identity both come from this one string --
     * a stored contact has only its display name, from which the same identity as a new notification must be computable (merging old entries relies on this, see [ContactPool.adoptIdentities]).
     */
    internal fun conversationName(title: String): String =
        NoticeFilter.cap(withoutUnreadCount(NoticeFilter.clean(title, 1_000)), LearnTuning.CONTACT_NAME_MAX).trim()

    // Seen on real devices: some apps' conversation names end with a parenthesized number ("group name (1,234)"); the number changes over time for the same group.
    private val TRAILING_COUNT = Regex("\\s*\\(\\s*[0-9][0-9,.]*\\+?\\s*\\)$")

    /**
     * The name used to recognize conversations: cleaned and unread-count-stripped like [conversationName], then the trailing parenthesized number is also removed, then truncated; comparison is case-, width-, and whitespace-insensitive.
     * That number stays in the display name (it may be part of the name, "project group (2)"); it is just not used to split conversations: using it would make each change of number another contact for the same group.
     * Cost: "project group (2)" and "project group (3)" merge into one.
     * Remove the number before truncating: the other way round, when name plus number just exceeds the cap, the parenthesis gets cut in half and is unrecognizable, so a number change still yields another contact.
     * Stored display names were truncated with the number still attached: when name plus number fits under the cap, computing from it matches computing from the notification; when the name itself exceeds the cap it also matches
     * (the same leading stretch is cut out). Only the in-between case differs (name fits, name plus number does not): the display name's parenthesis was cut in half. Previously stored entries of this kind
     * do not merge onto the new notification's entry when identities change; they stay until they are forgotten.
     */
    internal fun identityName(title: String): String {
        val full = withoutUnreadCount(NoticeFilter.clean(title, 1_000))
        return TopicPool.normalize(NoticeFilter.cap(TRAILING_COUNT.replace(full, ""), LearnTuning.CONTACT_NAME_MAX).trim())
    }

    /** Null when no identity can be computed (empty conversation name under a name-based strategy). */
    fun of(packageName: String, key: String, title: String, strategy: ContactIdStrategy = LearnTuning.CONTACT_ID): Identity? {
        val name = displayName(title)
        val material = when (strategy) {
            ContactIdStrategy.Key -> key
            ContactIdStrategy.Title -> identityName(title).ifEmpty { return null }
            // The old algorithm kept as-is: ids computed with it still exist in the "never record" list.
            ContactIdStrategy.KeyAndTitle -> key + "\n" +
                TopicPool.normalize(LEGACY_UNREAD_COUNT.replace(NoticeFilter.clean(title, LearnTuning.TITLE_MAX), "")).ifEmpty { return null }
        }
        return Identity(strategy.prefix + NoticeDedup.idOf("contact\u0000$packageName\u0000$material"), name)
    }

    /** Which id a stored contact should have under [strategy]: only the display name is available, so only the name-only strategy can compute one. */
    internal fun ofStored(packageName: String, name: String, strategy: ContactIdStrategy = LearnTuning.CONTACT_ID): String? =
        if (strategy == ContactIdStrategy.Title) of(packageName, "", name, strategy)?.id else null

    /**
     * Display name: cleaned the way notification text is, capped at [LearnTuning.CONTACT_NAME_MAX]. Empty is null; failing [SensitiveFilter]
     * (login credentials and the like) is also null (checked against the whole untruncated text). A sender displayed only as a phone number is still recorded; the number is its name.
     */
    fun displayName(title: String): String? {
        val full = withoutUnreadCount(NoticeFilter.clean(title, 1_000))
        if (full.isEmpty()) return null
        if (LearnText.sensitive(full)) return null
        return conversationName(title).ifEmpty { null }
    }
}
