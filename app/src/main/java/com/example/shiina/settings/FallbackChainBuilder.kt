package com.example.shiina.settings

import com.example.shiina.core.model.GroupMember
import com.example.shiina.core.model.GroupStrategy
import com.example.shiina.core.model.ModelGroup

/**
 * IMP-193 smart fallback chain builder: candidate honesty, ordering, and
 * group assembly from real measurements only.
 *
 * Availability is never guessed. A candidate is either buildable now (a
 * saved provider lists the model and a key or keyless route exists), or it
 * carries the exact reason it is excluded. Cost is likewise never
 * invented: a measured member carries a price only when a registered
 * tariff priced the probe call, and the free/local routes carry an
 * explicit zero. Any other paid provider stays cost-unknown.
 */
object FallbackChainBuilder {

    /** How a saved group should walk its members. */
    enum class ChainMode(val label: String) {
        FastestFirst("Fastest first"),
        CheapestFirst("Cheapest first"),
        Balanced("Fastest + cheapest"),
    }

    /** One saved provider/model and why it can or cannot join a chain. */
    data class Candidate(
        val provider: StoredProvider,
        val model: String,
        val excludedReason: String?,
    ) {
        val available: Boolean get() = excludedReason == null
    }

    data class Measured(
        val provider: StoredProvider,
        val model: String,
        val ttftMs: Long? = null,
        val error: String? = null,
        /** Estimated probe tokens; null when the adapter reported no usage. */
        val usageInputTokens: Long? = null,
        val usageOutputTokens: Long? = null,
        /**
         * Estimated probe-call cost in [costCurrency], only when a tariff
         * priced this exact call (or the route is free/local: zero).
         * Null means the real price is unknown; never substitute zero.
         */
        val costEstimate: Double? = null,
        val costCurrency: String? = null,
        /** True when [error] is a timeout rather than a provider rejection. */
        val timedOut: Boolean = false,
    ) {
        val ok: Boolean get() = ttftMs != null
    }

    /**
     * Honest candidates from saved providers. Excluded, with the reason
     * shown in the UI: blank models, sandbox-local providers (no runtime
     * ships in this build), and keyed providers with no key anywhere in
     * their pool. The free and loopback-local routes need no key.
     * Duplicated provider/model pairs collapse to the first saved row.
     */
    fun candidates(providers: List<StoredProvider>): List<Candidate> {
        val out = mutableListOf<Candidate>()
        val seen = mutableSetOf<Pair<String, String>>()
        for (provider in providers) {
            for (rawModel in provider.models) {
                val model = rawModel.trim()
                val key = provider.name to model
                if (!seen.add(key)) continue
                out += Candidate(provider, rawModel, exclusionReason(provider, model))
            }
        }
        return out
    }

    private fun exclusionReason(provider: StoredProvider, model: String): String? = when {
        model.isBlank() -> "No model name saved"
        ProviderModelFactory.localTransportOf(provider) == ProviderModelFactory.LOCAL_TRANSPORT_SANDBOX ->
            "Local sandbox runtime is not bundled in this build"
        !keylessRoute(provider) && ProviderModelFactory.keyPoolKeys(provider).isEmpty() ->
            "No API key saved"
        else -> null
    }

    /** Routes that call without any saved key: the sandbox free tier and loopback local. */
    fun keylessRoute(provider: StoredProvider): Boolean {
        val kind = ProviderModelFactory.kindOf(provider)
        if (kind == ProviderModelFactory.KIND_ZEN_FREE) return true
        return kind == ProviderModelFactory.KIND_LOCAL &&
            ProviderModelFactory.localTransportOf(provider) == ProviderModelFactory.LOCAL_TRANSPORT_LOOPBACK
    }

    /** Available candidates as probe picks, saved order preserved. */
    fun availablePicks(candidates: List<Candidate>): List<Pair<StoredProvider, String>> =
        candidates.filter { it.available }.map { it.provider to it.model }

    /** True for routes that cost nothing per call: the free tier and loopback local. */
    fun isZeroCostRoute(provider: StoredProvider): Boolean = keylessRoute(provider)

    fun suggestOrder(measured: List<Measured>): List<Measured> =
        suggestOrder(measured, ChainMode.FastestFirst)

    fun suggestOrder(measured: List<Measured>, mode: ChainMode): List<Measured> =
        measured.withIndex().sortedWith(suggestComparator(mode)).map { it.value }

    private fun suggestComparator(mode: ChainMode): Comparator<IndexedValue<Measured>> {
        val okFirst = compareBy<IndexedValue<Measured>> { if (it.value.ok) 0 else 1 }
        return when (mode) {
            ChainMode.FastestFirst -> okFirst
                .thenBy { it.value.ttftMs ?: Long.MAX_VALUE }
                .then(costKnownFirst())
                .thenBy { it.index }
            ChainMode.CheapestFirst -> okFirst
                .then(costKnownFirst())
                .thenBy { it.value.costEstimate ?: Double.MAX_VALUE }
                .thenBy { it.value.ttftMs ?: Long.MAX_VALUE }
                .thenBy { it.index }
            ChainMode.Balanced -> okFirst
                .then(costKnownFirst())
                .thenByDescending { cheapAndFast(it.value) }
                .thenBy { it.value.costEstimate ?: Double.MAX_VALUE }
                .thenBy { it.value.ttftMs ?: Long.MAX_VALUE }
                .thenBy { it.index }
        }
    }

    private fun costKnownFirst(): Comparator<IndexedValue<Measured>> =
        compareBy<IndexedValue<Measured>> { if (it.value.costEstimate != null) 0 else 1 }

    /**
     * Balanced score in (0, 1]: zero-cost routes score by latency alone.
     * A candidate with a measured TTFT but unknown cost scores only on
     * latency, scaled down, so priced candidates are never hidden behind
     * an invented price. Higher is earlier.
     */
    private fun cheapAndFast(m: Measured): Double {
        val ttft = m.ttftMs?.toDouble() ?: return 0.0
        val latencyScore = 1.0 / (1.0 + ttft / 1_000.0)
        val cost = m.costEstimate ?: return latencyScore * 0.5
        val costScore = 1.0 / (1.0 + cost)
        return (latencyScore * 0.6 + costScore * 0.4)
    }

    /** Provider+model pairs in suggested order, ok members only. */
    fun orderedPairs(measured: List<Measured>): List<Pair<StoredProvider, String>> =
        suggestOrder(measured).filter { it.ok }.map { it.provider to it.model }

    /** Group whose member priority is the suggested order; failures stay disabled at the end. */
    fun groupFromMeasured(
        id: String,
        name: String,
        measured: List<Measured>,
        mode: ChainMode = ChainMode.FastestFirst,
    ): ModelGroup {
        val ordered = suggestOrder(measured, mode)
        val costRanks = costRanksOf(ordered)
        return ModelGroup(
            id = id,
            name = name,
            strategy = GroupStrategy.Failover,
            members = ordered.mapIndexed { index, m ->
                GroupMember(
                    configId = ModelGroupStore.memberKeyOf(m.provider, m.model),
                    priority = index,
                    enabled = m.ok,
                    costRank = costRanks[m.provider.name to m.model],
                )
            },
            sticky = true,
        )
    }

    /**
     * Cost ranks for cost-first ordering: within one currency, rank 0 is
     * cheapest. Members whose price is unknown (or priced in a different
     * currency than the first priced member) carry no rank.
     */
    fun costRanksOf(ordered: List<Measured>): Map<Pair<String, String>, Int> {
        val currency = ordered.firstOrNull { it.costCurrency != null }?.costCurrency ?: return emptyMap()
        val priced = ordered.filter { it.ok && it.costCurrency == currency && it.costEstimate != null }
        if (priced.isEmpty()) return emptyMap()
        val distinctCosts = priced.mapNotNull { it.costEstimate }.distinct().sorted()
        return priced.associate { (it.provider.name to it.model) to distinctCosts.indexOf(it.costEstimate) }
    }

    /**
     * Probe picks for a saved [group]: its resolvable members in stored
     * priority order, including disabled members (a disabled member can
     * still be measured; applying a result re-enables only members that
     * answered). Resolution matches [RoleChoices.resolveMember] exactly
     * (`provider/model`, bare saved model, saved provider name) so a group
     * the runtime can use is fully measurable; duplicate picks collapse
     * to the first. Unresolvable members are skipped, never invented.
     */
    fun picksForGroup(
        group: ModelGroup,
        providers: List<StoredProvider>,
    ): List<Pair<StoredProvider, String>> =
        group.members
            .sortedBy { it.priority }
            .mapNotNull { member -> resolveMember(member.configId, providers) }
            .distinct()

    /**
     * [group] reordered by its measurements under [mode]: answered
     * members first in suggested order (enabled, priorities renumbered
     * 0..n), failed members after them (disabled, priorities continuing),
     * and members with no measurement kept last in their stored order,
     * disabled state unchanged. Member fields other than priority,
     * enabled and costRank are preserved; cost ranks come from
     * [costRanksOf] over the reordered members. Measurement matching
     * re-resolves each member's configId (the same forms
     * [RoleChoices.resolveMember] accepts) instead of parsing only
     * `provider/model`, so bare-model members reorder from their own
     * probe instead of staying unmeasured; a member that resolves to no
     * measurement keeps its stored enabled state and cost rank.
     *
     * [providers] is the saved list probes were picked from; pass the
     * list the measurements were taken against.
     */
    fun reorderGroup(
        group: ModelGroup,
        measured: List<Measured>,
        mode: ChainMode = ChainMode.Balanced,
        providers: List<StoredProvider> = emptyList(),
    ): ModelGroup {
        val byKey = measured.associateBy { it.provider.name to it.model }
        // Resolve each member once (same forms RoleChoices accepts) so a
        // bare/provider-name member matches its own probe and its result
        // row reads `now enabled/disabled` for the member it measured.
        val memberPicks: List<Pair<StoredProvider, String>?> =
            group.members.map { resolveMember(it.configId, providers) }
        // Composite "provider/model" configIds match their probe even when
        // no providers list was passed (resolveMember needs the saved row).
        fun memberKey(i: Int): Pair<String, String>? =
            memberPicks[i]?.let { it.first.name to it.second }
                ?: group.members[i].configId.trim().let { id ->
                    val slash = id.indexOf('/')
                    if (slash > 0) id.substring(0, slash) to id.substring(slash + 1) else null
                }
        val groupKeys = group.members.indices.mapNotNull { memberKey(it) }.toSet()
        val orderedMeasured = suggestOrder(measured, mode)
            .filter { m -> (m.provider.name to m.model) in groupKeys }
        // Take members in suggested order; duplicates of one key drain in
        // stored order, and whatever remains was never measured.
        val remainingIdx = group.members.indices.toMutableList()
        val reorderedIdx = orderedMeasured.mapNotNull { m ->
            val idx = remainingIdx.firstOrNull { i ->
                memberKey(i) == (m.provider.name to m.model)
            }
            if (idx != null) { remainingIdx.remove(idx); idx } else null
        }
        val allIdx = reorderedIdx + remainingIdx
        val costRanks = costRanksOf(orderedMeasured)
        return group.copy(
            members = allIdx.mapIndexed { index, memberIdx ->
                val member = group.members[memberIdx]
                val key = memberKey(memberIdx)
                val m = key?.let { byKey[it] }
                member.copy(
                    priority = index,
                    enabled = m?.ok ?: member.enabled,
                    costRank = if (m != null) costRanks[key] else member.costRank,
                )
            },
        )
    }

    private fun memberKey(configId: String): Pair<String, String>? {
        val id = configId.trim()
        if (id.isBlank()) return null
        val slash = id.indexOf('/')
        return if (slash > 0) id.substring(0, slash) to id.substring(slash + 1) else null
    }

    /**
     * One group member -> its saved probe pick, in the same resolution
     * order the runtime pool uses ([RoleChoices.resolveMember]):
     * `provider/model` (provider by name, model exact), then a bare saved
     * model name, then a saved provider name -> its first saved model.
     * Delegating keeps the bench, the reorder and the runtime in
     * agreement on which members exist. Never invents a pick.
     */
    fun resolveMember(
        configId: String,
        providers: List<StoredProvider>,
    ): Pair<StoredProvider, String>? = RoleChoices.resolveMember(configId, providers)

    fun summaryLine(m: Measured): String {
        val provider = FreeProvider.displayName(m.provider.name)
        val cost = costText(m)
        return when {
            m.ttftMs != null -> buildString {
                append("$provider · ${m.model} · ${m.ttftMs} ms TTFT")
                if (cost != null) append(" · $cost")
            }
            m.timedOut -> "$provider · ${m.model} · timed out${m.error?.let { ": $it" } ?: ""}"
            else -> "$provider · ${m.model} · failed: ${m.error ?: "unknown error"}"
        }
    }

    fun costText(m: Measured): String? {
        val amount = m.costEstimate ?: return null
        val currency = m.costCurrency?.takeIf { it.isNotBlank() } ?: return null
        return String.format("%.4f %s (probe estimate)", amount, currency)
    }
}
