package com.example.shiina.core.proactive

import java.time.ZoneId
import kotlin.math.exp
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Whether a contact is a person or a group (group members are not recorded individually). */
@Serializable
enum class ContactType(val wire: String) {
    @SerialName("person") Person("person"),
    @SerialName("group") Group("group");

    companion object {
        fun ofWire(s: String?): ContactType? = entries.firstOrNull { it.wire == s }
    }
}

/** Relationship to the user (a fixed set); groups use the same set (family group, work group, classmate group). */
@Serializable
enum class ContactRelation(val wire: String) {
    @SerialName("family") Family("family"),
    /** Partner: counts as a sensitive inference; the model may only give it when "sensitive inferences" is on. */
    @SerialName("partner") Partner("partner"),
    @SerialName("friend") Friend("friend"),
    @SerialName("colleague") Colleague("colleague"),
    @SerialName("classmate") Classmate("classmate"),
    @SerialName("other") Other("other"),
    @SerialName("unknown") Unknown("unknown");

    companion object {
        fun ofWire(s: String?): ContactRelation? = entries.firstOrNull { it.wire == s }
    }
}

/**
 * An accumulated contact (a person or a group). [id] is computed by [ContactIdentity], [name] is the most recent usable display name from notification titles,
 * neither comes from the model; the model only votes on type and relationship. Votes are counted per day: [typeVotes] and [relationVotes] record on which days (epoch days, ascending) each value was voted,
 * the same value on the same day counting as one vote (ten messages in a day are still one vote). [days] is on which days it appeared. No message raw text is stored, and no per-day counts either.
 * [topics] are linked topic ids: linked mechanically by "which topic this conversation's notifications were put into", not given by the model.
 * [userRelation] is set by the user and always overrides the vote count.
 */
@Serializable
data class ObservedContact(
    val id: String,
    val packageName: String,
    val name: String,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val typeVotes: Map<ContactType, List<Long>> = emptyMap(),
    val relationVotes: Map<ContactRelation, List<Long>> = emptyMap(),
    val days: List<Long> = emptyList(),
    val topics: List<String> = emptyList(),
    val userRelation: ContactRelation? = null,
) {
    /** Sensitive: someone voted "partner", or the user set partner themselves. */
    val sensitive: Boolean get() = userRelation == ContactRelation.Partner || ContactRelation.Partner in relationVotes

    /** Type: the most-voted (ties go to the most recently voted); treated as a person when there are no votes yet. */
    val type: ContactType
        get() = typeVotes.entries.maxWithOrNull(compareBy({ it.value.size }, { it.value.lastOrNull() ?: Long.MIN_VALUE }))?.key
            ?: ContactType.Person

    /**
     * Displayed relationship: the user's own setting when present; otherwise the most-voted kind, shown only when it was voted on at least [LearnTuning.RELATION_MIN_DAYS] distinct days
     * and it exceeds half of all relationship votes (votes for "unknown" count in the total) too; otherwise [ContactRelation.Unknown].
     */
    val relation: ContactRelation
        get() {
            userRelation?.let { return it }
            val total = relationVotes.values.sumOf { it.size }
            val top = relationVotes.entries.maxByOrNull { it.value.size } ?: return ContactRelation.Unknown
            return if (top.value.size >= LearnTuning.RELATION_MIN_DAYS && top.value.size * 2 > total) top.key else ContactRelation.Unknown
        }

    /** Whether the displayed relationship was set by the user (otherwise it is a guess). */
    val userSet: Boolean get() = userRelation != null

    /** Counts as established only when it appeared on at least [LearnTuning.CONTACT_ESTABLISHED_DAYS] distinct days. */
    val established: Boolean get() = days.size >= LearnTuning.CONTACT_ESTABLISHED_DAYS

    /** Strength: the number of distinct days it appeared. */
    val strength: Double get() = days.size.toDouble()

    /** Retention: as for topics, exp(-dt / S), S = [LearnTuning.STABILITY_DAYS] days x (1 + strength). */
    fun retention(nowMs: Long): Double {
        val dtDays = (nowMs - lastSeenMs).coerceAtLeast(0L).toDouble() / LearnTuning.DAY_MS
        return exp(-dtDays / (LearnTuning.STABILITY_DAYS * (1 + strength)))
    }

    fun score(nowMs: Long): Double = strength * retention(nowMs)
}

/** What a persisted contact looks like: other people's display names, type and relationship votes, days, linked topics; [blocked] holds the ids of deleted "never record again" identities (ids only). */
@Serializable
data class ContactPoolData(
    val version: Int = 1,
    val contacts: List<ObservedContact> = emptyList(),
    val blocked: List<String> = emptyList(),
)

/** One validated contact classification: cites several notifications in this batch ([events] are indices), saying who sent them (type) and their relationship to the user. No name. */
data class ContactSignal(val events: List<Int>, val type: ContactType, val relation: ContactRelation)

/** Why a contact classification was dropped (for counting, no content). */
enum class ContactDrop {
    /** Beyond [LearnTuning.CONTACTS_MAX]. */
    OverLimit,
    /** Not an object, or type missing / unrecognized. */
    Malformed,
    /** A cited notification id is not in this batch: the whole entry is dropped (counted once per entry). */
    UnknownId,
    /** No valid notification id at all. */
    NoIds,
    /** "Infer contacts and relationships" is off (at request time or at use time). */
    Off,
    /** A cited notification yields no identity, or no usable display name could be given when first seen. */
    NoIdentity,
    /** The user deleted this contact ("never record again"). */
    Blocked,
}

/**
 * Contact pool: pure logic, not thread-safe (use it on ProactiveRuntime's serial coroutine).
 * Who is one contact is decided by [ContactIdentity]; the model only votes on type and relationship; relationships are always treated as guesses unless the user set one.
 * Type (person or group) is computed from the notification's format when that format says so clearly ([LearnEvent.group], see [NoticeShapes]); the model's vote is only used when it does not.
 * No timers: maintain once when digest results are used, or when a page is opened ([maintain]).
 */
class ContactPool(data: ContactPoolData = ContactPoolData()) {
    private val contacts = LinkedHashMap<String, ObservedContact>().apply { data.contacts.forEach { put(it.id, it) } }
    private val blocked = LinkedHashSet(data.blocked)

    fun data(): ContactPoolData = ContactPoolData(contacts = contacts.values.toList(), blocked = blocked.toList())

    fun all(): List<ObservedContact> = contacts.values.toList()

    operator fun get(id: String): ObservedContact? = contacts[id]

    val blockedCount: Int get() = blocked.size

    data class Applied(val accepted: Int, val dropped: Map<ContactDrop, Int>, val changed: Boolean)

    /**
     * Applies one batch's contact classifications to the pool. [events] is this batch in its current form (titles still present); identities are computed by [strategy].
     * A classification citing notifications that fall on several identities votes for each identity. When "sensitive inferences" is off ([allowSensitive] false), "partner" counts as unknown.
     * [topicsByEvent] is the topics each notification in this batch was put into: a contact's notifications carry their topic onto the contact (mechanically, not given by the model).
     *
     * One reply records at most one day per contact, and at most one vote per type and relationship: classifications landing on the same identity are combined, recorded on the day the newest cited notification was posted.
     * So a batch spanning midnight cannot satisfy the two days needed to display a relationship from one judgment alone. The day is taken from when notifications were posted, not the judgment day.
     */
    fun apply(
        events: List<LearnEvent>,
        signals: List<ContactSignal>,
        topicsByEvent: Map<Int, Set<String>>,
        nowMs: Long,
        zone: ZoneId,
        allowSensitive: Boolean = false,
        strategy: ContactIdStrategy = LearnTuning.CONTACT_ID,
    ): Applied {
        // A title that is the speaker, not the conversation name (a group chat with no conversation name) cannot identify which conversation it is: do not record.
        val ids = events.map { if (it.titleIsSpeaker) null else ContactIdentity.of(it.packageName, it.key, it.title, strategy) }
        // The "never record again" list may still hold ids computed by the old algorithm (carrying the notification key): when this notification under the old algorithm is exactly one of them, also record its current id.
        // Otherwise, after the algorithm change, a contact the user deleted quietly returns.
        // The list growing this way also counts as a change: it must be persisted. Otherwise one process restart later, when the notification key has changed again, the old id no longer matches and the deleted contact returns.
        var carried = false
        if (strategy != ContactIdStrategy.KeyAndTitle) events.forEachIndexed { i, e ->
            val now = ids[i]?.id ?: return@forEachIndexed
            if (now in blocked) return@forEachIndexed
            // A contact already exists under the current id (the user-kept entry carried over, or newly recorded after a key change): do not carry it over. Carried over, it would be both in the list
            // and on the page: left on the page yet never changing and unexplained. The user can delete it again if unwanted; this time it is recorded by conversation name, which also survives key changes.
            if (now in contacts) return@forEachIndexed
            val before = ContactIdentity.of(e.packageName, e.key, e.title, ContactIdStrategy.KeyAndTitle)?.id
            // Replace with the current id, do not add another: the old one is dead afterwards (the current id survives key changes too); keeping both would
            // make one deletion occupy two list slots, and with the list full, a new entry would evict another not-yet-carried-over deletion.
            if (before != null && before in blocked) { blocked.remove(before); block(now); carried = true }
        }
        // Display name: this batch's newest usable one for this conversation; fall back to the old one when absent; do not record when none can be given at first sight.
        fun nameOf(id: String): String? = events.indices.filter { ids[it]?.id == id }.sortedBy { events[it].postedAtMs }
            .mapNotNull { ids[it]?.name }.lastOrNull()
        val dropped = LinkedHashMap<ContactDrop, Int>()
        fun drop(d: ContactDrop) { dropped[d] = (dropped[d] ?: 0) + 1 }
        // Each identity's cited notifications (indices) in this round, and the types and relations voted.
        class Cite {
            val cited = LinkedHashSet<Int>()
            val types = LinkedHashSet<ContactType>()
            val relations = LinkedHashSet<ContactRelation>()
        }
        val cites = LinkedHashMap<String, Cite>()
        var accepted = 0
        for (s in signals) {
            val cited = s.events.distinct().filter { it in events.indices }
            val relation = if (!allowSensitive && s.relation == ContactRelation.Partner) ContactRelation.Unknown else s.relation
            var used = false
            for ((id, idx) in cited.groupBy { ids[it]?.id }) {
                if (id == null) { drop(ContactDrop.NoIdentity); continue }
                if (id in blocked) { drop(ContactDrop.Blocked); continue }
                if (id !in contacts && nameOf(id) == null) { drop(ContactDrop.NoIdentity); continue }
                val c = cites.getOrPut(id) { Cite() }
                c.cited += idx
                // Person or group: when the notification format says so clearly (all cited items agree) use that, not the model; only use the model's when unclear.
                c.types += knownType(idx.map { events[it].group }) ?: s.type
                c.relations += relation
                used = true
            }
            if (used) accepted++
        }
        var changed = false
        for ((id, cite) in cites) {
            val name = nameOf(id)
            val first = cite.cited.minOf { events[it].postedAtMs }.coerceAtMost(nowMs)
            val seen = cite.cited.maxOf { events[it].postedAtMs }.coerceAtMost(nowMs)
            val day = listOf(TopicPool.dayOf(seen, zone))
            val c = contacts[id] ?: ObservedContact(id, events[cite.cited.first()].packageName, name!!, firstSeenMs = first, lastSeenMs = seen)
            contacts[id] = c.copy(
                name = name ?: c.name,
                firstSeenMs = minOf(c.firstSeenMs, first),
                lastSeenMs = maxOf(c.lastSeenMs, seen),
                days = addDays(c.days, day),
                typeVotes = cite.types.fold(c.typeVotes) { votes, type -> vote(votes, type, day) },
                relationVotes = cite.relations.fold(c.relationVotes) { votes, relation -> vote(votes, relation, day) },
            )
            changed = true
        }
        // Link topics to contacts: this batch's notifications belonging to a contact (now in the pool) carry the topics they were put into.
        for ((i, topicIds) in topicsByEvent) {
            val id = ids.getOrNull(i)?.id ?: continue
            val c = contacts[id] ?: continue
            val next = (c.topics - topicIds + topicIds).takeLast(LearnTuning.CONTACT_TOPICS)
            if (next != c.topics) { contacts[id] = c.copy(topics = next); changed = true }
        }
        return Applied(accepted, dropped, changed || carried)
    }

    /**
     * Maintains: drops links pointing at no-longer-existing topics (skipped when [liveTopics] is null: the topic pool could not be read); drops retention below [LearnTuning.FORGET_BELOW] (never ones with a user-set relationship);
     * over [LearnTuning.CONTACT_CAP] contacts, drops the lowest strength x retention (likewise never user-set relationships). Returns true when anything changed.
     */
    fun maintain(nowMs: Long, liveTopics: Set<String>?): Boolean {
        var changed = liveTopics != null && forgetTopicsWhere { it !in liveTopics }
        val auto = contacts.values.filter { it.userRelation == null }
        auto.filter { it.retention(nowMs) < LearnTuning.FORGET_BELOW }.forEach { contacts.remove(it.id); changed = true }
        if (contacts.size > LearnTuning.CONTACT_CAP) {
            contacts.values.filter { it.userRelation == null }.sortedBy { it.score(nowMs) }
                .take(contacts.size - LearnTuning.CONTACT_CAP).forEach { contacts.remove(it.id); changed = true }
        }
        return changed
    }

    /** Topic [from] was merged by the user into [into]: links to it now link to that one (kept in place; when both are linked only one remains). Returns true when anything changed. */
    fun remapTopic(from: String, into: String): Boolean {
        var changed = false
        for (c in contacts.values.toList()) {
            if (from !in c.topics) continue
            contacts[c.id] = c.copy(topics = c.topics.map { if (it == from) into else it }.distinct())
            changed = true
        }
        return changed
    }

    /** A topic was deleted: contacts no longer link to it. Returns true when anything changed. */
    fun forgetTopics(ids: Set<String>): Boolean = ids.isNotEmpty() && forgetTopicsWhere { it in ids }

    private fun forgetTopicsWhere(gone: (String) -> Boolean): Boolean {
        var changed = false
        for (c in contacts.values.toList()) {
            if (c.topics.none(gone)) continue
            contacts[c.id] = c.copy(topics = c.topics.filterNot(gone))
            changed = true
        }
        return changed
    }

    /** Sets the relationship; null hands it back to guessing by votes. */
    fun setRelation(id: String, relation: ContactRelation?): Boolean {
        val c = contacts[id] ?: return false
        if (c.userRelation == relation) return false
        contacts[id] = c.copy(userRelation = relation)
        return true
    }

    /**
     * The user deletes one: the same conversation is never recorded again afterwards (id only). When deleting an entry stored under the old algorithm (backfilling a deletion that was never persisted),
     * its current-algorithm id is also recorded -- same-named entries will merge into one next ([adoptIdentities]), and it must not return by riding the algorithm change.
     */
    fun delete(id: String, strategy: ContactIdStrategy = LearnTuning.CONTACT_ID): Boolean {
        val c = contacts.remove(id) ?: return false
        block(id)
        if (fromAnOlderStrategy(id)) ContactIdentity.ofStored(c.packageName, c.name, strategy)?.let(::block)
        return true
    }

    /**
     * Backfills a recorded deletion ([id] is the contact deleted then): if still present delete as usual; if gone, still record [id] in "never record again".
     * Absence happens: old entries were converted to current identities ([adoptIdentities]) without persisting, then the user deleted the converted entry, also unpersisted,
     * and the process died -- next read still gets the pre-conversion file, which has no such id. Merely skipping would convert identities again and the deleted contact would return.
     * Returns true when anything changed.
     */
    fun forget(id: String, strategy: ContactIdStrategy = LearnTuning.CONTACT_ID): Boolean {
        if (delete(id, strategy)) return true
        if (id in blocked) return false
        block(id)
        return true
    }

    private fun block(id: String) {
        blocked.remove(id)
        blocked += id
        while (blocked.size > LearnTuning.CONTACT_BLOCKED_CAP) blocked.remove(blocked.first())
    }

    /**
     * Converts contacts stored under the old algorithm (carrying the notification key) to current identities ([strategy], conversation name only): same names in one app merge into one entry.
     * Formerly the same group stored one extra entry per key change; here they are merged back. Entries whose current identity cannot be computed (empty name) are kept as-is, awaiting forgetting.
     * When merging: days and type/relation votes take the union; name and user-set relationship come from the most recently seen entry, falling back to the other entry's when it has none;
     * all linked topics are kept (newest ones when over the cap). Current identities on the "never record again" list are not kept.
     * Does nothing when everything is already in current identities. Returns true when anything changed. Call only after recorded deletions have been backfilled (those deletions record old ids).
     */
    fun adoptIdentities(strategy: ContactIdStrategy = LearnTuning.CONTACT_ID): Boolean {
        if (strategy != ContactIdStrategy.Title || contacts.keys.none(::fromAnOlderStrategy)) return false
        val out = LinkedHashMap<String, ObservedContact>()
        for (c in contacts.values) {
            val id = if (fromAnOlderStrategy(c.id)) ContactIdentity.ofStored(c.packageName, c.name, strategy) ?: c.id else c.id
            if (id in blocked) continue
            val moved = if (id == c.id) c else c.copy(id = id)
            out[id] = out[id]?.let { merge(it, moved) } ?: moved
        }
        contacts.clear()
        contacts.putAll(out)
        return true
    }

    /** Re-allows formerly deleted contacts (all at once). */
    fun allowAgain(): Boolean {
        if (blocked.isEmpty()) return false
        blocked.clear()
        return true
    }

    /** Clears everything: this is a fresh start, nothing is recorded in "never record again". */
    fun clear(): Boolean {
        if (contacts.isEmpty()) return false
        contacts.clear()
        return true
    }

    /** Clears one app's: likewise nothing is recorded in "never record again". */
    fun clearApp(packageName: String): Boolean = contacts.values.removeAll { it.packageName == packageName }

    /**
     * "Sensitive inferences" was turned off with deletion selected: removes "partner" votes (user-set ones are untouched; those are not inferences). Returns true when anything changed.
     */
    fun deleteSensitive(): Boolean {
        var changed = false
        for (c in contacts.values.toList()) {
            if (ContactRelation.Partner !in c.relationVotes) continue
            contacts[c.id] = c.copy(relationVotes = c.relationVotes - ContactRelation.Partner)
            changed = true
        }
        return changed
    }

    companion object {
        /** The type when several notifications all say group (or all say direct message); null when any is unclear or they disagree. */
        private fun knownType(groups: List<Boolean?>): ContactType? = when {
            groups.isEmpty() || groups.any { it == null } -> null
            groups.all { it == true } -> ContactType.Group
            groups.none { it == true } -> ContactType.Person
            else -> null
        }

        // An id from the old algorithm (key plus title, the only one ever used in shipped versions): its letter plus a hex hash segment. Compared character by character, no regex.
        private fun fromAnOlderStrategy(id: String): Boolean {
            val prefix = ContactIdStrategy.KeyAndTitle.prefix
            return id.length == prefix.length + NoticeDedup.ID_HEX && id.startsWith(prefix) &&
                id.drop(prefix.length).all { it in '0'..'9' || it in 'a'..'f' }
        }

        /** Two entries that are actually the same contact: merge into one (rules in [adoptIdentities]). Uses [a]'s id and app. */
        private fun merge(a: ObservedContact, b: ObservedContact): ObservedContact {
            val (older, newer) = if (b.lastSeenMs >= a.lastSeenMs) a to b else b to a
            fun <K> votes(x: Map<K, List<Long>>, y: Map<K, List<Long>>): Map<K, List<Long>> =
                (x.keys + y.keys).associateWith { addDays(x[it].orEmpty(), y[it].orEmpty()) }
            return a.copy(
                name = newer.name,
                firstSeenMs = minOf(a.firstSeenMs, b.firstSeenMs),
                lastSeenMs = maxOf(a.lastSeenMs, b.lastSeenMs),
                typeVotes = votes(a.typeVotes, b.typeVotes),
                relationVotes = votes(a.relationVotes, b.relationVotes),
                days = addDays(a.days, b.days),
                // Over the cap keep the newest: topics linked on both sides are positioned by the newer entry (same rule as refreshing links normally).
                topics = (older.topics - newer.topics.toSet() + newer.topics).distinct().takeLast(LearnTuning.CONTACT_TOPICS),
                userRelation = newer.userRelation ?: older.userRelation,
            )
        }

        private fun addDays(old: List<Long>, days: List<Long>): List<Long> =
            (old + days).toSortedSet().toList().takeLast(LearnTuning.CONTACT_DAYS)

        /** One value counts once per day: the votes are the days it was voted on. */
        private fun <T> vote(votes: Map<T, List<Long>>, value: T, days: List<Long>): Map<T, List<Long>> {
            val out = LinkedHashMap(votes)
            out[value] = addDays(votes[value].orEmpty(), days)
            return out
        }
    }
}
