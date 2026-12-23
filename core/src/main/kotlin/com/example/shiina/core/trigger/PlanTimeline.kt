package com.example.shiina.core.trigger

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * IMP-183: what happens to runs missed while the device was off (or the
 * app was not running). Persisted per plan; the boot receiver and the
 * scheduler consult it on re-arm.
 *
 * - [CatchUpOnce] (default, matches existing behaviour): missed slots
 *   merge into exactly one run at the next opportunity.
 * - [SkipMissed]: drop every missed slot; next run is the next future
 *   slot only.
 * - [RunEachMissed]: replay every missed slot in order (bounded by the
 *   next future slot — a plan that was off for a week replays a week of
 *   runs, which the host may still decline per run).
 */
@Serializable
enum class CatchUpPolicy(val id: String, val label: String, val detail: String) {
    CATCH_UP_ONCE("once", "Catch up once", "Missed runs merge into one run."),
    SKIP_MISSED("skip", "Skip missed", "Drop missed runs; wait for the next slot."),
    RUN_EACH("each", "Run each missed", "Replay every missed run in order."),
    ;

    companion object {
        fun fromId(raw: String?): CatchUpPolicy = entries.firstOrNull { it.id == raw } ?: CATCH_UP_ONCE
    }
}

/** IMP-183: one row of the plans timeline: a plan and its next few fire times. */
data class PlanTimelineEntry(
    val definition: TriggerDefinition,
    val upcomingMs: List<Long>,
    val overdueSlots: Long,
    val overdueByMs: Long,
)

/**
 * IMP-183: build the timeline for [defs] at [nowMs]: enabled plans
 * first (soonest upcoming fire first), then disabled plans; each row
 * carries the next [count] honest fire times from core [upcoming]
 * plus how many slots are already overdue.
 */
fun plansTimeline(
    defs: List<TriggerDefinition>,
    nowMs: Long,
    count: Int = 3,
): List<PlanTimelineEntry> {
    fun overdue(def: TriggerDefinition): Long {
        if (def.nextAtMs >= nowMs) return 0
        val interval = def.intervalMs ?: return 1
        if (interval <= 0) return 1
        return (nowMs - def.nextAtMs) / interval + 1
    }
    return defs
        .map { def ->
            PlanTimelineEntry(
                definition = def,
                upcomingMs = if (def.enabled) upcoming(def, nowMs, count) else listOf(def.nextAtMs),
                overdueSlots = if (def.enabled) overdue(def) else 0,
                overdueByMs = if (def.nextAtMs < nowMs) nowMs - def.nextAtMs else 0,
            )
        }
        .sortedWith(
            compareBy<PlanTimelineEntry> { !it.definition.enabled }
                .thenBy { it.upcomingMs.firstOrNull() ?: Long.MAX_VALUE },
        )
}

/**
 * IMP-183: missed-slot decision for [def] at [nowMs] under [policy].
 * Returns how many runs to dispatch now (0..), never negative.
 *
 * - [CatchUpPolicy.CATCH_UP_ONCE]: 1 when overdue, else 0 (existing
 *   core behaviour via [TriggerDefinition] claim windows).
 * - [CatchUpPolicy.SKIP_MISSED]: 0 always (caller advances nextAtMs).
 * - [CatchUpPolicy.RUN_EACH]: the overdue slot count (capped at
 *   [maxReplay] so a long-off device cannot replay hundreds of runs).
 */
fun catchUpRunCount(
    def: TriggerDefinition,
    nowMs: Long,
    policy: CatchUpPolicy,
    maxReplay: Int = 24,
): Int {
    if (!def.enabled || def.nextAtMs >= nowMs) return 0
    return when (policy) {
        CatchUpPolicy.CATCH_UP_ONCE -> 1
        CatchUpPolicy.SKIP_MISSED -> 0
        CatchUpPolicy.RUN_EACH -> {
            val interval = def.intervalMs
            val slots = if (interval != null && interval > 0) (nowMs - def.nextAtMs) / interval + 1 else 1
            slots.coerceIn(0, maxReplay.toLong()).toInt()
        }
    }
}

/**
 * IMP-183: manual "Test condition" dry-run for a plan. Runs the plan's
 * [TriggerDefinition.conditionGoal] through [check] (the same checker
 * the scheduler uses) WITHOUT dispatching the goal, recording a run,
 * or touching lastConditionMet/cooldown state. Returns the honest
 * outcome text; callers display it and never claim the goal ran.
 */
suspend fun dryRunCondition(
    def: TriggerDefinition,
    check: suspend (TriggerDefinition) -> ConditionOutcome,
): ConditionOutcome {
    if (def.conditionGoal.isNullOrBlank()) {
        return ConditionOutcome.Error("This plan has no condition to test.")
    }
    return check(def)
}

/** IMP-183: human label for one fire time, e.g. "Today 09:00" / "Tomorrow 09:00" / "Mon 12 Jan 09:00". */
fun planFireLabel(atMs: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val date = Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val time = Instant.ofEpochMilli(atMs).atZone(zone)
        .format(DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault()))
    return when (date) {
        today -> "Today $time"
        today.plusDays(1) -> "Tomorrow $time"
        else -> "${date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()))} $time"
    }
}
