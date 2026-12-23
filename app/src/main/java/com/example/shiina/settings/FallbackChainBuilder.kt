package com.example.shiina.settings

/**
 * IMP-193 latency benchmark ordering: pure sorting from measured TTFT.
 * Failures sort last, ties keep input order. No fake cost data: costRank
 * stays null unless the caller supplies it.
 */
object FallbackChainBuilder {

    data class Measured(
        val provider: StoredProvider,
        val model: String,
        val ttftMs: Long? = null,
        val error: String? = null,
    ) {
        val ok: Boolean get() = ttftMs != null
    }

    fun suggestOrder(measured: List<Measured>): List<Measured> =
        measured.withIndex().sortedWith(
            compareBy<IndexedValue<Measured>> { if (it.value.ok) 0 else 1 }
                .thenBy { it.value.ttftMs ?: Long.MAX_VALUE }
                .thenBy { it.index },
        ).map { it.value }

    /** Provider+model pairs in suggested order, ok members first. */
    fun orderedPairs(measured: List<Measured>): List<Pair<StoredProvider, String>> =
        suggestOrder(measured).filter { it.ok }.map { it.provider to it.model }

    /** Group whose member priority is the suggested order (failures disabled at the end). */
    fun groupFromMeasured(
        id: String,
        name: String,
        measured: List<Measured>,
    ): com.example.shiina.core.model.ModelGroup {
        val ordered = suggestOrder(measured)
        return com.example.shiina.core.model.ModelGroup(
            id = id,
            name = name,
            strategy = com.example.shiina.core.model.GroupStrategy.Failover,
            members = ordered.mapIndexed { index, m ->
                com.example.shiina.core.model.GroupMember(
                    configId = ModelGroupStore.memberKeyOf(m.provider, m.model),
                    priority = index,
                    enabled = m.ok,
                )
            },
            sticky = true,
        )
    }

    fun summaryLine(m: Measured): String = when {
        m.ttftMs != null -> "${m.model} · ${m.ttftMs} ms TTFT"
        else -> "${m.model} · failed: ${m.error ?: "unknown error"}"
    }
}
