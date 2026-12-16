package com.example.shiina.core.cap.phone

import com.example.shiina.core.action.OutwardPacing

/**
 * The "operation pace" resolved at task start: global tier plus per-app overrides from settings (uncovered apps follow the global).
 * Apps built-in knowledge marks careful are preset to [OperatingPace.HUMAN] when the list first initializes (see app settings), and runtime reads only this resolved plan.
 */
class AppPacePlan(
    /** Global tier (Settings > While working > Operation pace; the eval-hook tier with empty overrides when a hook set one). */
    val global: OperatingPace,
    /** Per-app overrides: package name -> tier. */
    val overrides: Map<String, OperatingPace> = emptyMap(),
) {
    /** [pkg]'s actual tier: override if present, else global; unknown package (null) uses global. */
    fun of(pkg: String?): OperatingPace = overrides[pkg] ?: global

    /** Whether [pkg] limits browsing speed (counts screens, capped): only an explicit user "human" counts; a global human tier carries no cap (as before: caps only for careful apps). */
    fun capped(pkg: String?): Boolean = pkg != null && overrides[pkg] == OperatingPace.HUMAN

    /** Every app is "fast" (global fast with no slower override): dwelling can be switched off entirely ([AppPacing.Off]). */
    val allFast: Boolean get() = global == OperatingPace.FAST && overrides.values.all { it == OperatingPace.FAST }

    /** This task's step-by-step pace in apps: with overrides, the global tier must not deform wholesale; unify both limit sets and split fast/slow per app. */
    fun appPacing(random: kotlin.random.Random = kotlin.random.Random.Default): AppPacing =
        if (allFast) AppPacing.Off else AppPacing.human(random)

    /**
     * Gap between consecutive sends/submits on the same site or app: only spaced where the user picked a tier slower than "fast";
     * at "fast" places there is no extra wait between them (only until the screen settles). Websites have no per-app override and follow the global tier.
     */
    fun outwardPacing(random: kotlin.random.Random = kotlin.random.Random.Default): OutwardPacing =
        if (allFast) OutwardPacing.Off else OutwardPacing.human(random, pacedAt = { of(it) != OperatingPace.FAST })
}
