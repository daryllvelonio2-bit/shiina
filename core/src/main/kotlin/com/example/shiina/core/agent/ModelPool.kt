package com.example.shiina.core.agent

import com.example.shiina.core.model.TokenEstimate
import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.GroupStrategy
import com.example.shiina.core.model.MemberKey
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.ModelErrors
import com.example.shiina.core.model.ModelGroup
import com.example.shiina.core.model.ModelNeed
import com.example.shiina.core.model.ModelReply
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.StreamingChatModel
import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.net.ProxyFailure
import kotlinx.coroutines.CancellationException
import kotlin.random.Random

/** Whether a call failure should switch members, and how long this member should cool down. */
object FailoverPolicy {
    /**
     * Whether switching members can fix it. Rate limit, 5xx, network, auth, quota, model missing/unavailable, tools unsupported, and expired sign-in all switch;
     * content refusal, context too long, a malformed request itself, and whole-reply parse failure do not switch (bad mid-stream content does switch, same as a stream break) (see the retry classes in [ModelErrors.transient]).
     */
    fun canFailover(e: Throwable): Boolean = when (e) {
        is ModelError.RateLimited, is ModelError.Network, is ModelError.StreamCut -> true
        // Unreadable mid-stream content is the same class as a stream break; a whole-reply format mismatch stays the same after switching
        is ModelError.BadResponse -> ModelErrors.streamFault(e)
        is ModelError.Proxy -> e.failure == ProxyFailure.Unreachable
        is ModelError.Server -> e.status >= 500 || e.status == 429
        is ModelError.Auth, is ModelError.QuotaExceeded, is ModelError.ModelNotFound, is ModelError.ModelNotAvailable,
        is ModelError.ToolsUnsupported, is ModelError.ImageUnsupported, is ModelError.ChatGptLimitReached, is ModelError.ChatGptNotEligible,
        is ModelError.SignInExpired, is ModelError.AccountPlanNotAllowed -> true
        else -> false
    }

    /** How long this member cools down after error [e]. Consecutive failures double it; rate limits follow Retry-After; auth/quota errors cool longer. */
    fun cooldownMs(e: Throwable, failures: Int): Long = when (e) {
        is ModelError.RateLimited -> (e.retryAfterMs ?: 30_000L).coerceIn(5_000L, 30 * 60_000L)
        is ModelError.Auth, is ModelError.QuotaExceeded, is ModelError.SignInExpired,
        is ModelError.ChatGptLimitReached, is ModelError.ChatGptNotEligible, is ModelError.AccountPlanNotAllowed ->
            5 * 60_000L
        else -> (30_000L shl (failures - 1).coerceIn(0, 5)).coerceAtMost(10 * 60_000L)
    }
}

/** One member's recent health; in memory only, cleared on process restart. */
data class MemberHealth(
    val consecutiveFailures: Int = 0,
    val calls: Long = 0,
    val failures: Long = 0,
    val cooldownUntilMs: Long = 0,
    val ewmaLatencyMs: Double = 0.0,
    val latencySamples: Int = 0,
    val lastError: String? = null,
) {
    /** Smaller is preferred sooner; members without samples rank last, tried only per the policy's exploration probability. */
    fun score(): Double {
        if (latencySamples == 0) return Double.MAX_VALUE
        // Consecutive failures only: one success resets it, so an early failure does not permanently drag the score down
        return ewmaLatencyMs * (1 + 2.0 * consecutiveFailures)
    }
}

/** Each member's health, shared by [MemberKey]: the same provider model cools once however many configs or groups reference it. */
class ModelHealthRegistry(private val now: () -> Long = System::currentTimeMillis) {
    private val states = HashMap<MemberKey, MemberHealth>()

    @Synchronized
    fun snapshot(key: MemberKey): MemberHealth = states[key] ?: MemberHealth()

    /** Usable once cooldown ends (or it never failed). After cooldown, let one request through first; success restores it naturally. */
    @Synchronized
    fun available(key: MemberKey): Boolean = now() >= (states[key]?.cooldownUntilMs ?: 0)

    @Synchronized
    fun noteSuccess(key: MemberKey, latencyMs: Long) {
        val old = states[key] ?: MemberHealth()
        val samples = old.latencySamples + 1
        val ewma = if (old.latencySamples == 0) latencyMs.toDouble() else old.ewmaLatencyMs * 0.7 + latencyMs * 0.3
        states[key] = old.copy(
            consecutiveFailures = 0, calls = old.calls + 1, cooldownUntilMs = 0,
            ewmaLatencyMs = ewma, latencySamples = samples,
        )
    }

    @Synchronized
    fun noteFailure(key: MemberKey, error: Throwable) {
        val old = states[key] ?: MemberHealth()
        val unhealthy = FailoverPolicy.canFailover(error)
        // Content refusal, context too long, and malformed requests do not mean this member is broken: count them only, excluding them from consecutive-failure/cooldown/latency scoring
        val failures = if (unhealthy) old.consecutiveFailures + 1 else old.consecutiveFailures
        val cooldown = if (unhealthy) now() + FailoverPolicy.cooldownMs(error, failures) else old.cooldownUntilMs
        states[key] = old.copy(
            consecutiveFailures = failures, calls = old.calls + 1, failures = old.failures + 1,
            cooldownUntilMs = cooldown, lastError = error::class.simpleName,
        )
    }

    /** When a provider changes address, clear its cooldown and latency memory, keeping other providers' */
    @Synchronized
    fun clearProvider(providerId: String) {
        states.keys.removeAll { it.providerId == providerId }
    }

    @Synchronized
    fun reset() {
        states.clear()
    }
}

/** Pin one conversation to one member; LRU cap [limit], cleared on process restart. */
class StickyTable(private val limit: Int = 512) {
    private val map = object : LinkedHashMap<String, MemberKey>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MemberKey>): Boolean = size > limit
    }

    @Synchronized
    fun get(key: String): MemberKey? = map[key]

    @Synchronized
    fun put(key: String, value: MemberKey) {
        map[key] = value
    }

    @Synchronized
    fun remove(key: String) {
        map.remove(key)
    }
}

/** One pool member: the real model + selection metadata. */
data class PoolMember(
    val key: MemberKey,
    val model: ChatModel,
    val priority: Int = 0,
    val weight: Int = 1,
    val costRank: Int? = null,
    /** The provider's UI name; used only in run records, never in selection. */
    val providerName: String = "",
) {
    /** Run-record label: provider - model. */
    val label: String get() = if (providerName.isEmpty()) key.model else "$providerName · ${key.model}"
}

/**
 * A set of models one call may pick from. A single model is also wrapped as a pool (one member), so ModelCaller has only one path;
 * [GroupPool] is the multi-member implementation with health and stickiness.
 */
interface ModelPool {
    val members: List<PoolMember>
    val groupName: String?

    /** Capabilities the pool as a whole promises callers; used by callers that bypass ModelCaller. */
    val capabilities: Capabilities

    /** Attempt order by this request's requirements and policy; an empty list means no available member. */
    fun ordered(need: ModelNeed): List<PoolMember>

    /** One attempt's result: [error] null on success; used to update health and stickiness. */
    fun noteResult(member: PoolMember, latencyMs: Long?, error: Throwable?)

    /** Whether [model] is a member of this pool (used to judge "replies from the lightweight model"). */
    fun owns(model: ChatModel): Boolean
}

/** Single-member pool: identical behaviour to before groups existed. */
class SingleMemberPool(override val members: List<PoolMember>) : ModelPool {
    constructor(model: ChatModel) : this(listOf(PoolMember(MemberKey("", model.name), model)))

    override val groupName: String? = null
    override val capabilities: Capabilities get() = members.first().model.capabilities

    override fun ordered(need: ModelNeed): List<PoolMember> = members

    override fun noteResult(member: PoolMember, latencyMs: Long?, error: Throwable?) = Unit

    override fun owns(model: ChatModel): Boolean = members.any { it.model === model }
}

/** Any ChatModel can serve as a pool; GroupPool itself is one. */
fun ChatModel.asPool(): ModelPool = if (this is ModelPool) this else SingleMemberPool(this)

/** Current weighted-round-robin totals, shared per group: each task builds a new pool, and the totals must not be lost with the pool. Cleared on process restart. */
class GroupWeights {
    private val perGroup = HashMap<String, HashMap<MemberKey, Int>>()

    @Synchronized
    fun forGroup(groupId: String): MutableMap<MemberKey, Int> = perGroup.getOrPut(groupId) { HashMap() }
}

/**
 * A pool built from one model group. Besides [ModelPool] it also implements [ChatModel]/[StreamingChatModel], for bypass calls that skip [ModelCaller]
 * (titling, classification, review, image viewing); that path does one light transfer itself and takes no part in context compaction.
 *
 * [stickyKey] is the "group + conversation" key; null means no stickiness (one-shot calls). [weightedWeights] comes from [GroupWeights] per group.
 */
class GroupPool(
    private val group: ModelGroup,
    override val members: List<PoolMember>,
    private val health: ModelHealthRegistry,
    private val stickyTable: StickyTable,
    private val stickyKey: String?,
    private val weightedWeights: MutableMap<MemberKey, Int> = HashMap(),
    private val random: Random = Random.Default,
    private val now: () -> Long = System::currentTimeMillis,
) : ModelPool, ChatModel, StreamingChatModel {

    override val groupName: String get() = group.name.ifBlank { group.id }

    override val name: String get() = groupName

    // IMP-159: a pool-level governor key must not collapse to the group
    // name — bypass calls (titling, classification) go through this
    // ChatModel directly, so its [rateLimitKey] is the bare group name
    // when [providerName] is blank. Tag it with the group identity so a
    // 429 recorded against the pool never bleeds into an unrelated model
    // that happens to share the group name. Member-level keys (the normal
    // ModelCaller path) key by each member's own (provider, model).
    override val providerName: String get() = "group:$groupName"

    override val capabilities: Capabilities = Capabilities(
        toolCalls = members.isNotEmpty() && members.all { it.model.capabilities.toolCalls },
        contextTokens = members.minOfOrNull { it.model.capabilities.contextTokens } ?: 0,
        reasoning = members.any { it.model.capabilities.reasoning },
        groundingVerified = members.isNotEmpty() && members.all { it.model.capabilities.groundingVerified },
        promptCaching = members.firstOrNull()?.model?.capabilities?.promptCaching ?: com.example.shiina.core.model.PromptCaching.Implicit,
        maxImages = members.maxOfOrNull { it.model.capabilities.maxImages } ?: 0,
        compactionTriggerTokens = null,
        // Reply cap is computed from the smallest member: output reserved for the group suffices for everyone
        maxOutputTokens = members.mapNotNull { it.model.capabilities.maxOutputTokens }.minOrNull(),
    )

    private val orderIndex: Map<MemberKey, Int> = members.withIndex().associate { it.value.key to it.index }
    private val lock = Any()

    override fun ordered(need: ModelNeed): List<PoolMember> = synchronized(lock) {
        // Members with too-small windows are not excluded outright: ModelCaller compacts before sending. Sticky members in particular must be kept,
        // otherwise long conversations would silently switch from the primary member to a larger-windowed backup.
        val relaxed = eligible(need.copy(estimatedTokens = 0))
        if (relaxed.isEmpty()) return emptyList()
        val strict = eligible(need)
        val stickyMember = if (group.sticky && stickyKey != null) {
            relaxed.firstOrNull { it.key == stickyTable.get(stickyKey) }
        } else null
        val pool = if (stickyMember != null) relaxed else if (strict.isNotEmpty()) strict else relaxed
        val first = stickyMember ?: when (group.strategy) {
            GroupStrategy.Failover -> pool.minWith(compareBy({ it.priority }, { orderIndex[it.key] ?: Int.MAX_VALUE }))
            GroupStrategy.Weighted -> weightedFirst(pool)
            GroupStrategy.LeastLatency -> leastLatencyFirst(pool)
            GroupStrategy.CostFirst -> pool.minWith(compareBy({ it.costRank ?: Int.MAX_VALUE }, { it.priority }))
        }
        val firstIndex = pool.indexOfFirst { it === first }
        val rest = pool.filterIndexed { i, _ -> i != firstIndex }
            .sortedWith(compareBy({ it.priority }, { orderIndex[it.key] ?: Int.MAX_VALUE }))
        listOf(first) + rest
    }

    private fun eligible(need: ModelNeed): List<PoolMember> = members.filter { m ->
        val caps = m.model.capabilities
        (!need.toolCalls || caps.toolCalls) &&
            (need.images == 0 || need.images <= caps.maxImages) &&
            (need.estimatedTokens == 0 || need.estimatedTokens <= caps.contextTokens) &&
            health.available(m.key)
    }

    /** Members with fewer than 3 samples keep 10% exploration; the rest sort by recent speed and consecutive failures. */
    private fun leastLatencyFirst(pool: List<PoolMember>): PoolMember {
        val unsampled = pool.filter { health.snapshot(it.key).latencySamples < 3 }
        if (unsampled.isNotEmpty() && random.nextDouble() < 0.1) return unsampled.random(random)
        return pool.minByOrNull { health.snapshot(it.key).score() } ?: pool.first()
    }

    /** Smooth weighted round-robin: pick once per "new conversation", then stickiness pins it. Totals are shared per group, safe for concurrent tasks. */
    private fun weightedFirst(pool: List<PoolMember>): PoolMember = synchronized(weightedWeights) {
        var best: PoolMember? = null
        for (m in pool) {
            val w = (weightedWeights[m.key] ?: 0) + m.weight.coerceAtLeast(1)
            weightedWeights[m.key] = w
            if (best == null || w > (weightedWeights[best.key] ?: 0)) best = m
        }
        val total = pool.sumOf { it.weight.coerceAtLeast(1) }
        val chosen = best ?: pool.first()
        weightedWeights[chosen.key] = (weightedWeights[chosen.key] ?: 0) - total
        chosen
    }

    override fun noteResult(member: PoolMember, latencyMs: Long?, error: Throwable?) = synchronized(lock) {
        if (error == null) {
            health.noteSuccess(member.key, latencyMs ?: 0)
            if (group.sticky && stickyKey != null) stickyTable.put(stickyKey, member.key)
        } else {
            health.noteFailure(member.key, error)
            if (group.sticky && stickyKey != null && FailoverPolicy.canFailover(error)) stickyTable.remove(stickyKey)
        }
    }

    override fun owns(model: ChatModel): Boolean = members.any { it.model === model }

    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
        attempt(system, messages, tools, onText = null)

    override suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply = attempt(system, messages, tools, onText)

    /**
     * One transfer for bypass calls. These calls skip [ModelCaller] and do not know who gave each message, so thinking content and tool-call private fields from other models are always stripped.
     * One-shot call messages are newly assembled anyway, so no useful context is lost.
     * If text already streamed out, clear it before trying the next. No same-member retries (that is [ModelCaller]'s job).
     */
    private suspend fun attempt(system: String, messages: List<Message>, tools: List<ToolSpec>, onText: ((String) -> Unit)?): ModelReply {
        val need = needOf(system, messages, tools)
        val candidates = ordered(need)
        if (candidates.isEmpty()) throw ModelError.GroupUnavailable(groupName, unavailableReason(need))
        val view = stripForeignPrivate(messages)
        var last: Throwable? = null
        for ((index, member) in candidates.withIndex()) {
            val started = now()
            try {
                val reply = if (onText != null && member.model is StreamingChatModel) {
                    (member.model as StreamingChatModel).completeStreaming(system, view, tools, onText)
                } else {
                    member.model.complete(system, view, tools).also { r ->
                        if (onText != null) {
                            r.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
                                .takeIf { it.isNotEmpty() }?.let(onText)
                        }
                    }
                }
                noteResult(member, now() - started, null)
                return reply
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                noteResult(member, now() - started, e)
                last = e
                onText?.invoke("")
                if (!FailoverPolicy.canFailover(e) || index == candidates.lastIndex) throw e
            }
        }
        throw last ?: ModelError.GroupUnavailable(groupName)
    }

    private fun needOf(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelNeed {
        val images = messages.sumOf { m -> m.parts.count { it is Part.Image } }
        val overhead = TokenEstimate.of(system) + tools.sumOf { TokenEstimate.of(it.name + it.description + it.parametersJsonSchema) }
        return ModelNeed(
            toolCalls = tools.isNotEmpty(), images = images,
            estimatedTokens = TokenEstimate.of(messages) + overhead,
        )
    }

    private fun unavailableReason(need: ModelNeed): String = when {
        members.isEmpty() -> "group has no members"
        need.toolCalls && members.none { it.model.capabilities.toolCalls } -> "no member supports tool calls"
        members.none { health.available(it.key) } -> "all members are cooling down"
        else -> "member context windows are too small"
    }
}

/** When switching members, strip thinking content and tool-call private fields from other models; they may only go back verbatim to the model that produced them. */
internal fun stripForeignPrivate(messages: List<Message>): List<Message> = messages.map { m ->
    if (m.role != Role.Assistant || m.parts.none { it is Part.Thinking || (it is Part.ToolCall && it.opaque != null) }) m
    else m.copy(parts = m.parts.mapNotNull { p ->
        when {
            p is Part.Thinking -> null
            p is Part.ToolCall && p.opaque != null -> p.copy(opaque = null)
            else -> p
        }
    })
}
