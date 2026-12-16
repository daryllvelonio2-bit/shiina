package com.example.shiina.core.proactive

import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.math.exp
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Topic kinds (a fixed set; anything else the model gives is not recognized). */
@Serializable
enum class TopicKind(val wire: String) {
    /** Subjects that look like interests. */
    @SerialName("interest") Interest("interest"),
    /** Accounts, authors, and channels being followed. */
    @SerialName("follow") Follow("follow"),
    /** Things being watched or wanted to buy. */
    @SerialName("shopping") Shopping("shopping"),
    /** Services in use, subscriptions. */
    @SerialName("service") Service("service"),
    /** Recurring personal matters (deliveries, commuting, bills), category only, no amounts, tracking numbers, or addresses. */
    @SerialName("routine") Routine("routine");

    companion object {
        fun ofWire(s: String?): TopicKind? = entries.firstOrNull { it.wire == s }
    }
}

/**
 * An accumulated topic. [label] is a phrase the model learned from untrusted notification text (cleaned, validated), displayed as plain text only.
 * [evidence]: app package name -> the days (epoch days of the local date, ascending) this app corroborated it on; evidence counts by "app x day", not by item count.
 * Apps are always package names from our own batching, never from the model. [opened] and [dismissed] count how many notifications put here the user opened or dismissed.
 * No notification raw text is stored.
 */
@Serializable
data class ObservedTopic(
    val id: String,
    val kind: TopicKind,
    val label: String,
    val firstSeenMs: Long,
    val lastSeenMs: Long,
    val evidence: Map<String, List<Long>> = emptyMap(),
    val opened: Int = 0,
    val dismissed: Int = 0,
    /** Sensitive inferences (health, finance, religion, politics, sexual orientation): present only when the user turned on "sensitive inferences". */
    val sensitive: Boolean = false,
) {
    /** How many distinct "app x day" pieces of evidence there are. */
    val evidenceCount: Int get() = evidence.values.sumOf { it.size }

    /** On how many distinct days it appeared (regardless of app). */
    val days: Int get() = evidence.values.flatten().toSet().size

    /** How many apps corroborated it. */
    val apps: Int get() = evidence.size

    /** Counts as established only when it appeared on at least [LearnTuning.ESTABLISHED_DAYS] distinct days; appearing on one day only is still uncertain. */
    val established: Boolean get() = days >= LearnTuning.ESTABLISHED_DAYS

    /** Strength: evidence count, openings adding a little, dismissals subtracting a little, never below 0. */
    val strength: Double
        get() = (evidenceCount + LearnTuning.OPENED_BONUS * opened - LearnTuning.DISMISSED_PENALTY * dismissed).coerceAtLeast(0.0)

    /** Retention: exp(-dt / S), dt is time since last appearance, S = [LearnTuning.STABILITY_DAYS] days x (1 + strength). */
    fun retention(nowMs: Long): Double {
        val dtDays = (nowMs - lastSeenMs).coerceAtLeast(0L).toDouble() / LearnTuning.DAY_MS
        return exp(-dtDays / (LearnTuning.STABILITY_DAYS * (1 + strength)))
    }

    fun score(nowMs: Long): Double = strength * retention(nowMs)
}

/**
 * What a persisted topic pool looks like: only topic names, kinds, counts, and times. [blocked] holds fingerprints of topic names deleted by the user into "never record again"
 * (see [TopicPool.fingerprint]: fingerprints only, no names kept). [merged] maps fingerprints of user-merged topic names -> the id of the topic merged into
 * (see [TopicPool.merge]; fingerprints only likewise).
 */
@Serializable
data class TopicPoolData(
    val version: Int = 1,
    val topics: List<ObservedTopic> = emptyList(),
    val blocked: List<String> = emptyList(),
    val merged: Map<String, String> = emptyMap(),
)

/** One validated learning entry: cites an existing topic ([topicId]), or starts a new one ([newKind] + [newLabel]). [events] are indices within this batch. No app field. */
data class LearnSignal(
    val events: List<Int>,
    val topicId: String? = null,
    val newKind: TopicKind? = null,
    val newLabel: String? = null,
    /** A new topic the model marked sensitive. */
    val sensitive: Boolean = false,
)

/**
 * Topic pool: pure logic, not thread-safe (use it on ProactiveRuntime's serial coroutine).
 * The model may only "add a topic" or "cite a topic"; renaming, merging, and deleting are the user's alone. The one deliberate exception: when a topic the model newly starts is marked sensitive
 * and shares a name with an existing topic, the existing one is also marked sensitive (strict only, never relaxed; ones missed earlier can be fixed this way).
 * No timers: maintain once each time learning results are used, or when that page is opened ([maintain]).
 *
 * Topics the user deleted individually are never learned back: their name fingerprints are recorded, and when the model later starts a same-named topic (whatever kind it is put under) it is not taken.
 * Recognized by name only: a reworded one cannot be blocked. "Clear all", "clear one app's", "delete sensitive ones", and topics forgotten by age are separate matters and are not recorded.
 *
 * After the user merges one topic into another ([merge]), the merged-away name is recorded as an alias: when the model later starts a topic with this name, it counts as citing the one merged into.
 * "Never record again" and an alias are two decisions on the same name, the later one counts: merging a name removes it from "never record again"; deleting a topic puts
 * its name and every name ever merged into it into "never record again" (the user deleted the merged whole; those names must not return via the vanished alias being re-learned).
 *
 * Topic ids are random ([randomId]), not sequential numbers: a sequence number would be reissued after "a topic was started but not persisted" or "the pool could not be read and restarts from empty",
 * and topics linked on contacts and recorded on events are recognized only by id, so they would attach to unrelated topics.
 */
class TopicPool(data: TopicPoolData = TopicPoolData(), private val newId: () -> String = ::randomId) {
    private val topics = LinkedHashMap<String, ObservedTopic>().apply { data.topics.forEach { put(it.id, it) } }
    private val blocked = LinkedHashSet(data.blocked)
    /** Fingerprint of a merged-away topic name -> id of the topic merged into. Aliases pointing at vanished topics (forgotten, cleared) do not count; on persist and on name matching only live ones are considered. */
    private val aliases = LinkedHashMap(data.merged)
    /** In this process, merged-away topic id -> id merged into: an in-flight request at merge time still cites the merged-away one. Not persisted (requests do not cross processes). */
    private val moved = HashMap<String, String>()

    fun data(): TopicPoolData =
        TopicPoolData(topics = topics.values.toList(), blocked = blocked.toList(), merged = aliases.filterValues { it in topics })

    /** How many topics deleted by the user are never recorded again. */
    val blockedCount: Int get() = blocked.size

    fun all(): List<ObservedTopic> = topics.values.toList()

    operator fun get(id: String): ObservedTopic? = topics[id]

    /**
     * Existing topics shown to the model, [limit] in total, all picked by strength x retention high to low: first those corroborated by [packageName] (this batch's app), at most two-thirds of the slots;
     * the remaining slots go to the strongest of the rest (regardless of app; when its own do not fill their slots, slots also go here).
     * The model can only cite what it can see: when the pool holds far more topics than [limit], picking by strength alone would usually exclude the topic this app pushed before,
     * and when it pushes the same thing again the model could only start a similarly worded one. One app mostly pushes the same subjects, so its own go first;
     * but not all slots are its: an app with many topics (a chat app, say) must not crowd out other apps' strong topics -- the same subject also arrives from other apps.
     */
    fun strongest(
        nowMs: Long,
        limit: Int = LearnTuning.EXISTING_MAX,
        includeSensitive: Boolean = false,
        packageName: String? = null,
    ): List<ObservedTopic> {
        val byScore = topics.values.filter { includeSensitive || !it.sensitive }.sortedByDescending { it.score(nowMs) }
        val own = if (packageName == null) emptyList() else byScore.filter { packageName in it.evidence }.take(limit * 2 / 3)
        val ownIds = own.mapTo(HashSet()) { it.id }
        return own + byScore.filter { it.id !in ownIds }.take(limit - own.size)
    }

    /** Statistics after applying one result. [byEvent]: this batch's indices -> topic ids they were put into. [blocked]: how many newly-started topics had user-deleted names and were not taken. */
    data class Applied(val byEvent: Map<Int, Set<String>>, val applied: Int, val missing: Int, val blocked: Int = 0)

    /**
     * Applies one batch's learning to the pool. [packageName] is this batch's app (our own batching); evidence is recorded only under it.
     * A cited topic deleted by the user during the request is dropped, never resurrected; one merged by the user into another counts as citing that one instead.
     * A new topic with the same kind and name as an existing one (case, width, and whitespace ignored) counts as citing; no same-named one, but the name is one the user merged away (whatever kind), counts as citing the one merged into;
     * neither, but the name is one the user deleted (whatever kind it once was), is not taken.
     * The same notification counts an opening/dismissal for the same topic only once.
     *
     * One reply records at most one day's evidence per topic: entries landing on the same topic are combined, recorded on the day the newest cited notification was posted.
     * So a batch spanning midnight (last night's and this morning's caught up after unlocking in the morning) cannot make a topic "established" from one judgment alone. The day is taken from when notifications were posted, not the judgment day.
     */
    fun apply(
        packageName: String,
        events: List<LearnEvent>,
        signals: List<LearnSignal>,
        nowMs: Long,
        zone: ZoneId,
        allowSensitive: Boolean = false,
    ): Applied {
        // Each topic's cited notifications (indices) in this round, and whether any of them marked it sensitive.
        val cites = LinkedHashMap<String, LinkedHashSet<Int>>()
        val flagged = HashSet<String>()
        var applied = 0
        var missing = 0
        var refused = 0
        for (s in signals) {
            val cited = s.events.distinct().filter { it in events.indices }
            if (cited.isEmpty()) continue
            // When "sensitive inferences" is off: new topics marked sensitive are not taken, existing sensitive topics gain no evidence (the toggle as of applying the result).
            if (!allowSensitive && s.sensitive) { missing++; continue }
            val id = when {
                s.topicId != null -> (moved[s.topicId] ?: s.topicId).takeIf { it in topics }
                // First recognize an existing same-named topic (kept ones are used as usual), then a name the user merged away; only when starting new is the name checked against user-deleted names.
                s.newKind != null && s.newLabel != null -> findSame(s.newKind, s.newLabel)?.id
                    ?: aliases[fingerprint(s.newLabel)]?.takeIf { it in topics }
                    ?: if (fingerprint(s.newLabel) in blocked) { refused++; continue } else create(s.newKind, s.newLabel, s.sensitive, nowMs)
                else -> null
            }
            if (id == null || (!allowSensitive && topics.getValue(id).sensitive)) { missing++; continue }
            cites.getOrPut(id) { LinkedHashSet() } += cited
            if (s.sensitive) flagged += id
            applied++
        }
        val byEvent = HashMap<Int, MutableSet<String>>()
        for ((id, cited) in cites) {
            val t = topics.getValue(id)
            val seen = cited.maxOf { events[it].postedAtMs }.coerceAtMost(nowMs)
            topics[id] = t.copy(
                evidence = addDays(t.evidence, packageName, listOf(dayOf(seen, zone))),
                lastSeenMs = maxOf(t.lastSeenMs, seen),
                opened = t.opened + cited.count { events[it].outcome == LearnOutcome.Opened },
                dismissed = t.dismissed + cited.count { events[it].outcome == LearnOutcome.Dismissed },
                sensitive = t.sensitive || id in flagged,
            )
            cited.forEach { byEvent.getOrPut(it) { HashSet() } += id }
        }
        maintain(nowMs)
        // Topics dropped during maintenance are no longer pointed at.
        return Applied(byEvent.mapValues { (_, ids) -> ids.filterTo(HashSet()) { it in topics } }, applied, missing, refused)
    }

    /**
     * A digested notification opened/dismissed only later: backfill onto the topics it was put into. Returns true when anything changed.
     * When "sensitive inferences" is off ([allowSensitive] false) sensitive topics are untouched: off means nothing more is added to them at all.
     */
    fun addOutcome(ids: Set<String>, outcome: LearnOutcome, allowSensitive: Boolean = false): Boolean {
        var changed = false
        for (id in ids) {
            val t = topics[id] ?: continue
            if (t.sensitive && !allowSensitive) continue
            topics[id] = when (outcome) {
                LearnOutcome.Opened -> t.copy(opened = t.opened + 1)
                LearnOutcome.Dismissed -> t.copy(dismissed = t.dismissed + 1)
                LearnOutcome.None -> continue
            }
            changed = true
        }
        return changed
    }

    /** Maintenance: drops retention below [LearnTuning.FORGET_BELOW]; over [LearnTuning.POOL_CAP] topics, drops lowest strength x retention. Returns the dropped ids. */
    fun maintain(nowMs: Long): Set<String> {
        val dropped = HashSet<String>()
        topics.values.filter { it.retention(nowMs) < LearnTuning.FORGET_BELOW }.forEach { dropped += it.id }
        dropped.forEach(topics::remove)
        if (topics.size > LearnTuning.POOL_CAP) {
            topics.values.sortedBy { it.score(nowMs) }.take(topics.size - LearnTuning.POOL_CAP).forEach {
                dropped += it.id
                topics.remove(it.id)
            }
        }
        return dropped
    }

    /** The user deletes one: same-named topics are never recorded afterwards either (name fingerprint only); names once merged into it likewise. */
    fun delete(id: String): Boolean {
        val t = topics.remove(id) ?: return false
        // Its own name goes last (when the list is full the earliest are dropped first).
        val names = aliases.filterValues { it == id }.keys + fingerprint(t.label)
        for (f in names) {
            // This name is no longer anyone's alias (same for a same-named other topic merged away earlier: the later decision counts).
            aliases.remove(f)
            blocked.remove(f)
            blocked += f
        }
        while (blocked.size > LearnTuning.TOPIC_BLOCKED_CAP) blocked.remove(blocked.first())
        return true
    }

    /**
     * The user merges [fromId] into [intoId]: the two are actually one thing (the model started it under a different wording). After merging only [intoId] remains, with its name and kind:
     * evidence is unioned by "app x day" (the same app on the same day on both sides counts once), opening and dismissal counts are added (one notification counted on both sides double-counts once,
     * indistinguishable, so it is left), sensitive if either side is sensitive (strict only), earliest and latest appearance times each taken from both sides.
     * [fromId]'s name is recorded as an alias (see class comment); names formerly merged into [fromId] now point at [intoId].
     * When the two are the same, or one is already gone (the page shows an older form), do nothing and return false. No splitting apart: there is no reverse operation.
     */
    fun merge(fromId: String, intoId: String): Boolean {
        if (fromId == intoId) return false
        val from = topics[fromId] ?: return false
        val into = topics[intoId] ?: return false
        topics.remove(fromId)
        val union = LinkedHashMap<String, List<Long>>()
        for (pkg in into.evidence.keys + from.evidence.keys) {
            union[pkg] = (into.evidence[pkg].orEmpty() + from.evidence[pkg].orEmpty()).toSortedSet().toList().takeLast(LearnTuning.DAYS_PER_APP)
        }
        // When there are too many apps, keep the most recently appearing ones.
        val kept = union.entries.sortedByDescending { it.value.lastOrNull() ?: Long.MIN_VALUE }.take(LearnTuning.APPS_PER_TOPIC).map { it.key }.toSet()
        topics[intoId] = into.copy(
            firstSeenMs = minOf(into.firstSeenMs, from.firstSeenMs),
            lastSeenMs = maxOf(into.lastSeenMs, from.lastSeenMs),
            evidence = union.filterKeys { it in kept },
            opened = into.opened + from.opened,
            dismissed = into.dismissed + from.dismissed,
            sensitive = into.sensitive || from.sensitive,
        )
        // Aliases whose pointed-at topic is already gone are removed now; ones formerly merged into from now point at into.
        aliases.values.removeAll { it != fromId && it !in topics }
        aliases.replaceAll { _, id -> if (id == fromId) intoId else id }
        val f = fingerprint(from.label)
        aliases.remove(f)
        aliases[f] = intoId
        blocked.remove(f)
        while (aliases.size > LearnTuning.TOPIC_MERGED_CAP) aliases.remove(aliases.keys.first())
        moved.replaceAll { _, id -> if (id == fromId) intoId else id }
        moved[fromId] = intoId
        return true
    }

    /** Re-allows formerly deleted topics (all at once). */
    fun allowAgain(): Boolean {
        if (blocked.isEmpty()) return false
        blocked.clear()
        return true
    }

    /** Clears everything: a fresh start, nothing is put into "never record again" (already-recorded entries stay); merged-away names are no longer kept either. */
    fun clear() {
        topics.clear()
        aliases.clear()
        moved.clear()
    }

    /** Deletes all sensitive topics (the user turned off "sensitive inferences" and chose deletion). Returns the deleted ids. */
    fun deleteSensitive(): Set<String> {
        val ids = topics.values.filter { it.sensitive }.map { it.id }.toSet()
        ids.forEach(topics::remove)
        return ids
    }

    /** Removes all evidence of one app; topics left with no evidence are deleted. Returns the deleted topic ids. */
    fun clearApp(packageName: String): Set<String> {
        val dropped = HashSet<String>()
        for (t in topics.values.toList()) {
            if (packageName !in t.evidence) continue
            val left = t.evidence - packageName
            if (left.isEmpty()) {
                topics.remove(t.id)
                dropped += t.id
            } else {
                topics[t.id] = t.copy(evidence = left)
            }
        }
        return dropped
    }

    private fun findSame(kind: TopicKind, label: String): ObservedTopic? {
        val n = normalize(label)
        return topics.values.firstOrNull { it.kind == kind && normalize(it.label) == n }
    }

    private fun create(kind: TopicKind, label: String, sensitive: Boolean, nowMs: Long): String {
        var id = newId()
        while (id in topics) id = newId()
        topics[id] = ObservedTopic(id, kind, label, firstSeenMs = nowMs, lastSeenMs = nowMs, sensitive = sensitive)
        return id
    }

    companion object {
        /** A new topic's id: `k` plus 12 random hex digits. */
        fun randomId(): String = "k" + UUID.randomUUID().toString().replace("-", "").take(12)

        private val SPACES = Regex("[\\s\\p{Z}\\u200B\\uFEFF]+")

        /** A topic name's fingerprint: computed from the [normalize]d name, independent of kind. The fingerprint is stored, not the name: what the user deleted must not be kept verbatim. */
        fun fingerprint(label: String): String = NoticeDedup.idOf("topic:" + normalize(label))

        /**
         * Other topics listed for the user to pick from when "merging": names resembling [of] rank first (more shared adjacent character pairs rank higher; the one to merge is usually the similarly worded one,
         * and with many topics the user should not have to page from the top), the rest by strength x retention high to low.
         */
        fun mergeCandidates(of: ObservedTopic, all: List<ObservedTopic>, nowMs: Long): List<ObservedTopic> {
            val pairs = pairsOf(of.label)
            return all.filter { it.id != of.id }
                .sortedWith(compareByDescending<ObservedTopic> { t -> pairsOf(t.label).count { it in pairs } }.thenByDescending { it.score(nowMs) })
        }

        private fun pairsOf(label: String): Set<String> = normalize(label).windowed(2).toSet()

        /** For comparing topic names: width and compatibility characters unified, case-insensitive, whitespace ignored. */
        fun normalize(label: String): String =
            SPACES.replace(Normalizer.normalize(label, Normalizer.Form.NFKC).lowercase(Locale.ROOT), "")

        fun dayOf(ms: Long, zone: ZoneId): Long = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toEpochDay()

        /** Adds this app's days (deduplicated, ascending, newest [LearnTuning.DAYS_PER_APP] days only); too many apps drop the longest-unseen. */
        internal fun addDays(evidence: Map<String, List<Long>>, packageName: String, days: List<Long>): Map<String, List<Long>> {
            val merged = (evidence[packageName].orEmpty() + days).toSortedSet().toList().takeLast(LearnTuning.DAYS_PER_APP)
            val out = LinkedHashMap(evidence)
            out[packageName] = merged
            while (out.size > LearnTuning.APPS_PER_TOPIC) {
                val stalest = out.entries.filter { it.key != packageName }.minByOrNull { it.value.lastOrNull() ?: Long.MIN_VALUE } ?: break
                out.remove(stalest.key)
            }
            return out
        }
    }
}
