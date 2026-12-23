package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.agent.ModelRouter
import com.example.shiina.core.model.Capabilities
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.ModelGroup
import com.example.shiina.core.model.ModelRole
import com.example.shiina.core.model.ModelSession

/**
 * P4/P39/P43 app-side role resolution over the persisted picks Shiina
 * actually stores: main (`ProviderStore` main model), vision
 * (`SettingsPrefs.visionChoice`), light (`SettingsPrefs.lightModel`).
 *
 * Honest fallbacks, matching the existing Role picker semantics:
 * - Vision "None" -> no vision pick; "Use main model"/blank/unsaved -> main.
 * - Light unsaved -> main.
 * - A role pick names a model only when a saved provider lists it;
 *   otherwise the fallback above applies — never an invented model.
 *
 * Model groups (P39) persist in [ModelGroupStore]; [resolveGroup] works on
 * a core [ModelGroup] whose `GroupMember.configId` is interpreted as, in
 * order: `"provider/model"`, a saved model name, or a saved provider name
 * (its first saved model). Members matching none are skipped, never
 * invented. Resolved picks carry the member's priority/weight/costRank so
 * `ProviderModelFactory.buildGroupPool` can build the core pool without
 * losing the group's strategy.
 */
/**
 * What one role picked (Shiina RoleChoice parity): a concrete model
 * ([Model]), a model group ([Group] — resolved to a pool at build time),
 * the main model ([SameAsMain]), or nothing ([Off], Vision only).
 * Persisted per role: Main's model id lives in [ProviderStore] (its group
 * binds in `SettingsPrefs.mainGroup`); Vision/Light model picks live in
 * `SettingsPrefs.visionChoice`/`lightModel` (their groups in
 * `visionGroup`/`lightGroup`). A bound group wins over the model pick.
 */
sealed interface RoleChoice {
    data class Model(val configId: String) : RoleChoice
    data class Group(val groupId: String) : RoleChoice
    data object SameAsMain : RoleChoice
    data object Off : RoleChoice

    companion object {
        /** The choice [role] currently persists (group binding wins over model pick). */
        fun of(context: Context, role: ModelRole): RoleChoice = when (role) {
            ModelRole.Main -> SettingsPrefs.getRoleGroup(context, role)?.let(::Group)
                ?: ProviderStore.loadMainModel(context)?.let(::Model)
                ?: SameAsMain
            ModelRole.Vision -> SettingsPrefs.getRoleGroup(context, role)?.let(::Group)
                ?: SettingsPrefs.getVisionChoice(context).takeUnless {
                    it.isBlank() || it.equals("Use main model", ignoreCase = true)
                }?.let { if (it.equals("None", ignoreCase = true)) Off else Model(it) }
                ?: SameAsMain
            ModelRole.Light -> SettingsPrefs.getRoleGroup(context, role)?.let(::Group)
                ?: SettingsPrefs.getLightModel(context)?.let(::Model)
                ?: SameAsMain
        }

        /** Persist [choice] for [role]; returns false when the choice is invalid for the role
         *  (Main rejects SameAsMain/Off, Light rejects Off — Shiina `with` validation). */
        fun choose(context: Context, role: ModelRole, choice: RoleChoice): Boolean {
            // IMP-030: Vision/Light pairs batch into one SettingsPrefs save
            // (one seal + one editor) instead of two full-document re-seals.
            fun withGroupCleared(setModel: (SettingsSnapshot) -> SettingsSnapshot) {
                SettingsPrefs.updateMany(context, listOf(setModel, { s -> SettingsPrefs.withRoleGroup(s, role, null) }))
            }
            when (role) {
                ModelRole.Main -> when (choice) {
                    is Model -> { ProviderStore.saveMainModel(context, choice.configId); SettingsPrefs.setRoleGroup(context, role, null) }
                    is Group -> SettingsPrefs.setRoleGroup(context, role, choice.groupId)
                    SameAsMain, Off -> return false
                }
                ModelRole.Vision -> when (choice) {
                    is Model -> withGroupCleared { it.copy(visionChoice = choice.configId) }
                    is Group -> SettingsPrefs.setRoleGroup(context, role, choice.groupId)
                    SameAsMain -> withGroupCleared { it.copy(visionChoice = "Use main model") }
                    Off -> withGroupCleared { it.copy(visionChoice = "None") }
                }
                ModelRole.Light -> when (choice) {
                    is Model -> withGroupCleared { it.copy(lightModel = choice.configId.takeIf { v -> v.isNotBlank() }) }
                    is Group -> SettingsPrefs.setRoleGroup(context, role, choice.groupId)
                    SameAsMain -> withGroupCleared { it.copy(lightModel = null) }
                    Off -> return false
                }
            }
            return true
        }
    }
}

data class RolePick(
    val provider: StoredProvider,
    val model: String,
    val reasoningEffort: String? = null,
    /**
     * Group-member ordering/selection metadata carried from the
     * `GroupMember` this pick resolved from (defaults for plain role
     * picks): [priority] lower-first, [weight] for weighted groups,
     * [costRank] for cost-first groups. `ProviderModelFactory.buildGroupPool`
     * copies them onto the core pool member so the group's strategy
     * survives resolution instead of flattening to priority order.
     */
    val priority: Int = 0,
    val weight: Int = 1,
    val costRank: Int? = null,
)

/**
 * One run's resolved role picks (P43 `TaskModelSnapshot` analogue, app-side):
 * the main/vision/light picks, the ordered fallback chain, and the persisted
 * decision-model setting ([decision], off/unset included as loaded) so a run
 * snapshot names every role surface in one place.
 */
data class TaskModelSnapshot(
    val main: RolePick?,
    val vision: RolePick?,
    val light: RolePick?,
    val fallbacks: List<RolePick> = emptyList(),
    val decision: StoredDecisionConfig? = null,
    /** Ordered vision fallback picks (facts-proven, capped at capture; Shiina parity). */
    val visionFallbacks: List<RolePick> = emptyList(),
    /** Ordered light fallback picks (tools-capable chain members; Shiina parity). */
    val lightFallbacks: List<RolePick> = emptyList(),
)

/**
 * One run's built models (P4 app-side): the [main] model, its direct
 * [fallbacks], the [light]/[vision] role models and the light waterfall
 * ([lightFallbacks]), built from a [TaskModelSnapshot] by [fromSnapshot].
 * [chainProviderIds] is parallel to `[main] + fallbacks` (slot 0 = main's
 * provider), kept for callers that group usage per provider. [session] is the run's core
 * `ModelSession` when one was supplied to the builder (its headers are
 * already baked into the built models); it is carried for callers that
 * still need the id, not re-applied.
 */
data class RunModels(
    val main: ChatModel,
    val fallbacks: List<ChatModel> = emptyList(),
    val light: ChatModel? = null,
    val lightFallbacks: List<ChatModel> = emptyList(),
    val vision: ChatModel? = null,
    /** Built vision fallbacks (Shiina parity: vision role waterfall). */
    val visionFallbacks: List<ChatModel> = emptyList(),
    val chainProviderIds: List<String?> = listOf(null),
    val snapshot: TaskModelSnapshot,
    val session: ModelSession? = null,
) {
    /** The distinct, tools-capable light model [router] routes to, or null (mirrors ChatLoopRunner's `routedLight` gate). */
    val routedLight: ChatModel?
        get() = light?.takeIf { it.name != main.name && it.capabilities.toolCalls }

    /**
     * The run's decision client (Shiina parity: `RunModels.decision`).
     * Built by the runner from [TaskModelSnapshot.decision] through
     * `DecisionModelStore.build` (specialized Google/SystemOne setting)
     * and consumed by `RouteMatcher`/Auto-confirm there; null when the
     * snapshot carries no usable decision setting. Carried here so one
     * snapshot names every role surface the run built.
     */
    val decision: com.example.shiina.core.model.decision.DecisionModel? = null

    /** Stage-planner model: the light pick when present, else main (mirrors ChatLoopRunner). */
    val stagePlanner: ChatModel get() = light ?: main

    /** Core router over [main]/[routedLight] with the light waterfall, or null when there is no routed light. */
    fun router(): ModelRouter? = routedLight?.let { ModelRouter(main, it, fallbacks = lightFallbacks) }

    companion object {
        /**
         * Builds one run's models from [snapshot]: main is required (a null
         * snapshot main -> null, never invented); fallbacks are the snapshot
         * chain minus the main model; light/vision reuse the main instance
         * when they resolve to the same (provider, model) pair; and a pick
         * whose [buildModel] throws is skipped (main excepted: it fails the
         * whole build). [lightFallbacks] are the built fallbacks the light
         * waterfall may walk: tools-capable, neither the light nor the main
         * model name, de-duplicated by name. The default [buildModel] goes
         * through `ProviderModelFactory.build` with [session]/[sessionHeader]
         * headers (see `ProviderModelFactory.headersFor`); tests inject fakes.
         *
         * Group/account takeover is NOT handled here — it stays with the
         * caller (ChatLoopRunner precedence), which passes a built group
         * pool/account model as `main` instead of using this builder.
         */
        fun fromSnapshot(
            snapshot: TaskModelSnapshot,
            session: ModelSession? = null,
            sessionHeader: String? = null,
            decision: com.example.shiina.core.model.decision.DecisionModel? = null,
            buildModel: (RolePick) -> ChatModel = { pick ->
                ProviderModelFactory.build(
                    pick.provider, pick.model, pick.reasoningEffort,
                    ProviderModelFactory.headersFor(session, sessionHeader),
                )
            },
        ): RunModels? {
            val mainPick = snapshot.main ?: return null
            // IMP-159: reasoningEffort is part of the cache key — the same
            // (provider, model) at a different effort is a different built
            // model and must not reuse the first build.
            val built = mutableMapOf<Triple<String, String, String?>, ChatModel>()
            fun build(pick: RolePick): ChatModel? {
                val key = Triple(pick.provider.name.lowercase(), pick.model, pick.reasoningEffort)
                built[key]?.let { return it }
                val model = runCatching { buildModel(pick) }.getOrNull() ?: return null
                built[key] = model
                return model
            }
            val main = build(mainPick) ?: return null
            val fallbackPairs = snapshot.fallbacks
                .filter { it.model != mainPick.model }
                .mapNotNull { pick -> build(pick)?.let { pick to it } }
            val light = snapshot.light?.let { build(it) }
            val vision = snapshot.vision?.let { build(it) }
            val fallbacks = fallbackPairs.map { it.second }
            val lightFallbacks = snapshot.lightFallbacks.mapNotNull { build(it) }
                .filter { m -> m.capabilities.toolCalls }
                .distinctBy { it.name }
                .ifEmpty {
                    fallbacks
                        .filter { m -> m.name != main.name && m.name != light?.name && m.capabilities.toolCalls }
                        .distinctBy { it.name }
                }
            val visionFallbacks = snapshot.visionFallbacks.mapNotNull { build(it) }
                .distinctBy { it.name }
            return RunModels(
                main = main,
                fallbacks = fallbacks,
                light = light,
                lightFallbacks = lightFallbacks,
                vision = vision,
                visionFallbacks = visionFallbacks,
                decision = decision,
                chainProviderIds = listOf(mainPick.provider.name) + fallbackPairs.map { it.first.provider.name },
                snapshot = snapshot,
                session = session,
            )
        }
    }
}

object RoleChoices {

    /** Pure resolution over explicit picks; see the file KDoc for fallbacks. */
    fun effectiveRoles(
        providers: List<StoredProvider>,
        mainModelId: String?,
        visionChoice: String?,
        lightModelId: String?,
        reasoningEffortByRole: Map<ModelRole, String?> = emptyMap(),
    ): Map<ModelRole, RolePick?> {
        fun pick(pair: Pair<StoredProvider, String>?, role: ModelRole): RolePick? =
            pair?.let { (provider, model) -> RolePick(provider, model, reasoningEffortByRole[role]) }

        val main = pick(primaryModel(providers, mainModelId), ModelRole.Main)
        val visionModel = modelFor(providers, visionChoice?.takeUnless {
            it.isBlank() || it.equals("Use main model", ignoreCase = true) ||
                it.equals("None", ignoreCase = true)
        })
        val vision = when {
            visionChoice.equals("None", ignoreCase = true) -> null
            visionModel != null -> pick(
                providerForModel(providers, visionModel)?.let { it to visionModel },
                ModelRole.Vision,
            )
            else -> main
        }
        val light = pick(
            modelFor(providers, lightModelId)?.let { m ->
                providerForModel(providers, m)?.let { it to m }
            },
            ModelRole.Light,
        ) ?: main
        return mapOf(
            ModelRole.Main to main,
            ModelRole.Vision to vision,
            ModelRole.Light to light,
        )
    }

    /** Context variant: reads the persisted main/vision/light picks. */
    fun effectiveRoles(
        context: Context,
        reasoningEffortByRole: Map<ModelRole, String?> = emptyMap(),
    ): Map<ModelRole, RolePick?> {
        val snapshot = SettingsPrefs.load(context)
        return effectiveRoles(
            providers = ProviderStore.load(context),
            mainModelId = ProviderStore.loadMainModel(context),
            visionChoice = snapshot.visionChoice,
            lightModelId = snapshot.lightModel,
            reasoningEffortByRole = reasoningEffortByRole,
        )
    }

    /** Snapshot for one run: effective roles plus the ordered fallback chain. */
    fun taskSnapshot(context: Context): TaskModelSnapshot {
        val snapshot = SettingsPrefs.load(context)
        return taskSnapshot(
            providers = ProviderStore.load(context),
            mainModelId = ProviderStore.loadMainModel(context),
            visionChoice = snapshot.visionChoice,
            lightModelId = snapshot.lightModel,
            decision = DecisionModelStore.load(context),
            reasoningEffortByRole = com.example.shiina.chat.ThinkingChoice.effortsByRole(context),
            visionProven = { p, m -> ProviderModelFactory.visionProven(p, m) },
            toolsProven = { p, m -> ProviderModelFactory.toolsProven(p, m) },
        )
    }

    /** Pure snapshot over explicit picks; fallbacks are the [fallbackChain] over [providers]. */
    fun taskSnapshot(
        providers: List<StoredProvider>,
        mainModelId: String?,
        visionChoice: String?,
        lightModelId: String?,
        decision: StoredDecisionConfig? = null,
        reasoningEffortByRole: Map<ModelRole, String?> = emptyMap(),
        visionProven: (StoredProvider, String) -> Boolean = { _, _ -> false },
        toolsProven: (StoredProvider, String) -> Boolean = { _, _ -> false },
    ): TaskModelSnapshot {
        val roles = effectiveRoles(providers, mainModelId, visionChoice, lightModelId, reasoningEffortByRole)
        val fallbacks = fallbackChain(providers, mainModelId)
            .map { (provider, model) -> RolePick(provider, model) }
        // Shiina parity: vision fallbacks are facts-proven members of the chain
        // (capped at two — each extra member can burn a full read timeout);
        // light fallbacks are the tools-proven members of the same chain.
        val visionFallbacks = roles[ModelRole.Vision]?.let { vision ->
            fallbacks.filter { p ->
                p.model != vision.model && visionProven(p.provider, p.model)
            }.take(2)
        }.orEmpty()
        val lightFallbacks = roles[ModelRole.Light]?.let { light ->
            fallbacks.filter { p ->
                p.model != light.model && p.model != roles[ModelRole.Main]?.model &&
                    toolsProven(p.provider, p.model)
            }
        }.orEmpty()
        return TaskModelSnapshot(
            main = roles[ModelRole.Main],
            vision = roles[ModelRole.Vision],
            light = roles[ModelRole.Light],
            fallbacks = fallbacks,
            decision = decision,
            visionFallbacks = visionFallbacks,
            lightFallbacks = lightFallbacks,
        )
    }

    /**
     * Resolves [group] members to saved (provider, model) picks, enabled
     * members first by ascending priority (stable within a priority).
     * [memberEffortFirst] keeps a member's own reasoning effort over the
     * role effort. Unresolvable members are skipped, never invented.
     */
    fun resolveGroup(
        group: ModelGroup,
        providers: List<StoredProvider>,
        roleEffort: String? = null,
    ): List<RolePick> = orderedMembers(group).mapNotNull { member ->
        val (provider, model) = resolveMember(member.configId, providers) ?: return@mapNotNull null
        RolePick(
            provider, model, reasoningEffort(member.reasoningEffort, roleEffort),
            priority = member.priority, weight = member.weight, costRank = member.costRank,
        )
    }

    /** Enabled members by ascending priority (stable within a priority). Shared with `ProviderStore.groupModelFor`. */
    internal fun orderedMembers(group: ModelGroup) = group.enabledMembers.withIndex()
        .sortedWith(
            compareBy<IndexedValue<com.example.shiina.core.model.GroupMember>> { it.value.priority }
                .thenBy { it.index },
        )
        .map { it.value }

    /** Core capability gate for a group under [role]; caps keyed by configId. */
    fun groupUsable(
        group: ModelGroup,
        role: ModelRole,
        capsOf: (String) -> Capabilities?,
    ): Boolean = group.usableFor(role, capsOf)

    /** A member's own effort wins over the role effort; either may be null. */
    fun reasoningEffort(memberEffort: String?, roleEffort: String?): String? =
        memberEffort?.takeIf { it.isNotBlank() } ?: roleEffort?.takeIf { it.isNotBlank() }

    internal fun resolveMember(
        configId: String,
        providers: List<StoredProvider>,
    ): Pair<StoredProvider, String>? {
        val id = configId.trim()
        if (id.isBlank()) return null
        // "provider/model" (MemberKey form): provider by name, model exact.
        val slash = id.indexOf('/')
        if (slash > 0) {
            val providerName = id.substring(0, slash)
            val model = id.substring(slash + 1)
            val provider = providers.firstOrNull { it.name.equals(providerName, ignoreCase = true) }
            if (provider != null && model in provider.models) return provider to model
        }
        // Bare saved model name.
        modelFor(providers, id)?.let { model ->
            providerForModel(providers, model)?.let { return it to model }
        }
        // Saved provider name -> its first saved model.
        val byName = providers.firstOrNull { it.name.equals(id, ignoreCase = true) } ?: return null
        val first = byName.models.firstOrNull { it.isNotBlank() } ?: return null
        return byName to first
    }
}
