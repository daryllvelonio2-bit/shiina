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
    count: Int = 5,
): List<PlanTimelineEntry> {
    fun overdue(def: TriggerDefinition): Long = overdueSlotCount(def, nowMs)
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
 * IMP-183: honest count of slots already missed at [nowMs] for [def]:
 * interval plans count every interval step from nextAtMs (the current
 * slot included), calendar plans step through their real slots, and a
 * one-shot counts exactly 1 once its time has passed. Disabled plans
 * report 0: paused slots are not missed runs.
 */
fun overdueSlotCount(def: TriggerDefinition, nowMs: Long): Long {
    if (!def.enabled || def.nextAtMs >= nowMs) return 0
    return when {
        def.intervalMs != null && def.intervalMs > 0 ->
            (nowMs - def.nextAtMs) / def.intervalMs + 1
        def.calendarTime != null -> calendarSlotsMissed(def, nowMs).coerceAtLeast(1)
        else -> 1
    }
}

private fun calendarSlotsMissed(def: TriggerDefinition, nowMs: Long): Long {
    var slots = 0L
    var at = def.nextAtMs
    // Bounded walk: a calendar plan off for years must not spin forever.
    while (at < nowMs && slots < 10_000L) {
        slots++
        at = runCatching {
            nextCalendarAt(def.calendarClocks(), def.calendarZone ?: return 1L, def.calendarDays, at)
        }.getOrElse { return slots }
        if (at <= 0L) break
    }
    return slots
}

/**
 * IMP-183: missed-slot decision for [def] at [nowMs] under [policy].
 * Returns how many runs to dispatch now (0..), never negative.
 *
 * - [CatchUpPolicy.CATCH_UP_ONCE]: 1 when overdue, else 0 (existing
 *   core behaviour via [TriggerDefinition] claim windows).
 * - [CatchUpPolicy.SKIP_MISSED]: 0 always (caller applies
 *   [skipMissedAdvance]).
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
        CatchUpPolicy.RUN_EACH -> overdueSlotCount(def, nowMs).coerceIn(0, maxReplay.toLong()).toInt()
    }
}

/**
 * IMP-183: the real missed slot times for [def] at [nowMs], oldest first,
 * capped at [maxReplay] (matching [catchUpRunCount]'s RUN_EACH cap).
 * Interval plans step by their interval, calendar plans step through
 * their real slots, a one-shot has exactly its stored slot. Disabled /
 * not-yet-due plans have none. Pure: callers (boot receiver, runtime)
 * record or dispatch exactly these times.
 */
fun missedSlotTimes(
    def: TriggerDefinition,
    nowMs: Long,
    maxReplay: Int = 24,
): List<Long> {
    if (!def.enabled || def.nextAtMs >= nowMs || maxReplay <= 0) return emptyList()
    val interval = def.intervalMs
    return if (interval != null && interval > 0) {
        val n = overdueSlotCount(def, nowMs).coerceIn(0, maxReplay.toLong()).toInt()
        (0 until n).map { i -> def.nextAtMs + i * interval }.filter { it <= nowMs }
    } else if (def.calendarTime != null) {
        val zone = def.calendarZone ?: return listOf(def.nextAtMs)
        val times = mutableListOf<Long>()
        var at = def.nextAtMs
        repeat(maxReplay) {
            if (at > nowMs || at <= 0L) return@repeat
            times += at
            val next = runCatching { nextCalendarAt(def.calendarClocks(), zone, def.calendarDays, at) }
                .getOrNull() ?: return times
            if (next <= at) return times
            at = next
        }
        times
    } else {
        listOf(def.nextAtMs)
    }
}

/**
 * IMP-183: [def] advanced past every missed slot under SKIP_MISSED at
 * [nowMs], or null when nothing should change. Repeating plans move to
 * their next future slot; a one-shot has no next slot, so it is disabled
 * (kept, toggled off) — it must never wake up and run late. Disabled /
 * not-overdue plans are untouched. Pure: callers persist the result.
 */
fun skipMissedAdvance(def: TriggerDefinition, nowMs: Long): TriggerDefinition? {
    if (!def.enabled || def.nextAtMs >= nowMs) return null
    if (CatchUpPolicy.fromId(def.catchUpPolicyId) != CatchUpPolicy.SKIP_MISSED) return null
    if (overdueSlotCount(def, nowMs) <= 0L) return null
    val repeating = def.intervalMs != null || def.calendarTime != null
    if (!repeating) return def.copy(enabled = false)
    val next = runCatching { upcoming(def, nowMs, 1) }.getOrNull()?.firstOrNull() ?: return null
    return if (next > def.nextAtMs) def.copy(nextAtMs = next) else null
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

/** IMP-183: result of a full dry-run: separate honest schedule and condition verdicts. */
data class PlanDryRun(
    val scheduleOk: Boolean,
    val scheduleMessage: String,
    val upcomingMs: List<Long>,
    val condition: ConditionOutcome?,
    val wouldFireNow: Boolean,
)

/**
 * IMP-183: full manual dry-run for one plan. Validates the schedule
 * (next fire times computable, zone/windows/time fields well-formed)
 * and, when a condition exists and [check] is supplied, evaluates the
 * condition through the same checker the scheduler uses — WITHOUT
 * claiming a window, dispatching the goal, recording a run, or touching
 * lastConditionMet/cooldown/baseline state. wouldFireNow is true only
 * when the plan is enabled, due (or overdue with catching-up allowed),
 * and the condition (if any) reports met via afterCheck semantics.
 * A SKIP_MISSED plan with missed slots never would-fire: on wake it is
 * advanced past them (see [skipMissedAdvance]), not run late.
 */
suspend fun dryRunPlan(
    def: TriggerDefinition,
    nowMs: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    count: Int = 5,
    check: (suspend (TriggerDefinition) -> ConditionOutcome)? = null,
): PlanDryRun {
    val problems = scheduleProblems(def)
    val fires = if (problems.isEmpty()) {
        runCatching { upcoming(def, nowMs, count) }.getOrDefault(emptyList())
    } else {
        emptyList()
    }
    val scheduleOk = problems.isEmpty() && fires.isNotEmpty()
    val scheduleMessage = when {
        problems.isNotEmpty() -> problems.joinToString("; ")
        fires.isEmpty() -> "No upcoming fire time can be computed."
        !def.enabled -> "Schedule is valid but this plan is paused; next would be ${planFireLabel(fires.first(), nowMs, zone)}."
        overdueSlotCount(def, nowMs) > 0 ->
            "Schedule is valid. ${overdueSlotCount(def, nowMs)} slot(s) already missed; next future fire ${planFireLabel(fires.first(), nowMs, zone)}."
        else -> "Schedule is valid. Next: ${fires.joinToString(" · ") { planFireLabel(it, nowMs, zone) }}."
    }
    val condition: ConditionOutcome? = when {
        def.conditionGoal.isNullOrBlank() -> null
        check == null -> ConditionOutcome.Error("No condition checker is connected, so the condition cannot be tested here.")
        else -> runCatching { check(def) }.getOrElse {
            ConditionOutcome.Error(it.message ?: it.javaClass.simpleName)
        }
    }
    val overdue = overdueSlotCount(def, nowMs)
    val policy = CatchUpPolicy.fromId(def.catchUpPolicyId)
    val caughtUpAllowed = when (policy) {
        CatchUpPolicy.SKIP_MISSED -> false
        else -> overdue > 0
    }
    val dueNow = def.enabled && (def.nextAtMs <= nowMs) && (overdue == 0L || caughtUpAllowed)
    val conditionAllows = when (val c = condition) {
        null -> true
        is ConditionOutcome.Error -> false
        is ConditionOutcome.Checked -> def.afterCheck(c, nowMs).fire
    }
    return PlanDryRun(
        scheduleOk = scheduleOk,
        scheduleMessage = scheduleMessage,
        upcomingMs = fires,
        condition = condition,
        wouldFireNow = scheduleOk && dueNow && conditionAllows,
    )
}

private fun scheduleProblems(def: TriggerDefinition): List<String> {
    val problems = mutableListOf<String>()
    if (def.nextAtMs < 0L) problems += "next run time is negative"
    if (def.intervalMs != null && def.intervalMs <= 0L) problems += "interval must be positive"
    if (def.cooldownMs != null && def.cooldownMs <= 0L) problems += "cooldown must be positive"
    if (def.calendarTime != null && def.intervalMs != null) problems += "calendar and interval repeats cannot both be set"
    if (def.calendarTime != null) {
        val zoneOk = def.calendarZone?.let { runCatching { ZoneId.of(it) }.isSuccess } ?: false
        if (!zoneOk) problems += "calendar timezone is missing or unknown"
        val clocksOk = runCatching { normalizedCalendarTimes(def.calendarClocks()) }.isSuccess
        if (!clocksOk) problems += "calendar clock times are not valid HH:mm"
        if (!def.calendarDays.all { it in 1..7 }) problems += "calendar weekdays must be 1..7"
    }
    if (def.executionWindows.isNotEmpty()) {
        val zoneOk = def.executionWindowZone?.let { runCatching { ZoneId.of(it) }.isSuccess } ?: false
        if (!zoneOk) problems += "execution-window timezone is missing or unknown"
        if (!def.executionWindows.all(::isValidExecutionWindow)) problems += "an execution window is invalid"
    }
    // Computability probe: a schedule that cannot produce the next slot
    // (e.g. calendar rule with no matching day) must fail the dry-run.
    if (problems.isEmpty() && def.calendarTime != null) {
        val probe = runCatching {
            nextCalendarAt(def.calendarClocks(), def.calendarZone!!, def.calendarDays, def.nextAtMs)
        }
        if (probe.isFailure) problems += "calendar rule has no next matching day"
    }
    return problems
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
