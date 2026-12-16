package com.example.shiina.core.model

/**
 * A group's strategy. v1 implements [Failover]; [Weighted], [LeastLatency], and [CostFirst] keep their interfaces for now,
 * with selection and recording already working, to be rolled out in the UI step by step.
 */
enum class GroupStrategy(val wire: String) {
    /** In priority order; the next member is used only when the previous one fails. */
    Failover("failover"),

    /** A new conversation is assigned one member by weight and sticks to it; not round-robin per request. */
    Weighted("weighted"),

    /** Pick by recent success rate and latency; members with few samples keep some exploration. */
    LeastLatency("least-latency"),

    /** Pick by the cost tier the user filled in; members without cost data go last. */
    CostFirst("cost-first");

    companion object {
        fun of(wire: String?): GroupStrategy = entries.firstOrNull { it.wire == wire } ?: Failover
    }
}

/**
 * One member of a group. [configId] points at a [com.example.shiina.settings.ProviderConfig] id;
 * group membership keeps that config from being deleted by `ProviderStore.prune`.
 */
data class GroupMember(
    val configId: String,
    /** Smaller comes first; ties follow member-list order. */
    val priority: Int = 0,
    /** 1..100, used only by [GroupStrategy.Weighted]. */
    val weight: Int = 1,
    val enabled: Boolean = true,
    /** Overrides the role's thinking level; null follows the role. Ignored when the member does not support it. */
    val reasoningEffort: String? = null,
    /** Used only by [GroupStrategy.CostFirst]: smaller is cheaper; null means the user filled in nothing. */
    val costRank: Int? = null,
)

/** Rate limits; unread in v1, wired in v2. */
data class GroupLimits(
    val requestsPerMinute: Int? = null,
    val maxConcurrent: Int? = null,
    val dailyTokens: Long? = null,
    val dailyCostMicros: Long? = null,
)

/**
 * Model group: a set of concrete models, one picked by [strategy] to answer. [members] order is the UI order;
 * actual precedence comes from [GroupMember.priority]. Groups cannot nest.
 */
data class ModelGroup(
    val id: String,
    val name: String,
    val strategy: GroupStrategy = GroupStrategy.Failover,
    val members: List<GroupMember> = emptyList(),
    /** Keep one conversation on one member where possible, protecting the prefix cache; on by default. */
    val sticky: Boolean = true,
    /** v3: allow parallel racing for tool-free, read-only calls; off by default. */
    val raceReadOnly: Boolean = false,
    val limits: GroupLimits = GroupLimits(),
) {
    val enabledMembers: List<GroupMember> get() = members.filter { it.enabled }

    /**
     * Whether this group can be selected for a purpose. The main model requires every member to support tool calling; vision requires at least one member that can see images;
     * lightweight imposes nothing (lightSteps will not enable itself without tool support). When [capsOf] cannot get a config, it counts as not satisfying.
     */
    fun usableFor(role: ModelRole, capsOf: (String) -> Capabilities?): Boolean {
        val caps = enabledMembers.mapNotNull { capsOf(it.configId) }
        if (caps.isEmpty()) return false
        return when (role) {
            ModelRole.Main -> caps.all { it.toolCalls }
            ModelRole.Vision -> caps.any { it.vision }
            ModelRole.Light -> true
        }
    }
}

/** A member's stable identity: by provider + model name, not config id (a deleted-and-recreated config changes id). */
data class MemberKey(val providerId: String, val model: String) {
    override fun toString(): String = if (providerId.isEmpty()) model else "$providerId/$model"
}

/** This request's requirements on members; computed by ModelCaller from the actual request. */
data class ModelNeed(
    val toolCalls: Boolean = false,
    val vision: Boolean = false,
    val images: Int = 0,
    /** Estimated whole-request tokens (messages + fixed overhead), used to filter out members with too small a window. */
    val estimatedTokens: Int = 0,
)
