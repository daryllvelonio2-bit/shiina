package com.example.shiina.core.trigger

import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

/** How a plan repeats, shared by the manual editor and model editing. */
enum class PlanRepeat { Once, Interval, Daily, Weekly }

enum class PlanExecutionWindow { Anytime, DeepSeekOffPeak, Custom }

enum class PlanValidation {
    MissingContent,
    ContentTooLong,
    ConditionTooLong,
    ReminderWithCondition,
    InvalidFirstTime,
    TimeNotFuture,
    InvalidInterval,
    InvalidClock,
    InvalidZone,
    InvalidWeekdays,
    InvalidCooldown,
    InvalidExecutionWindow,
    InvalidCallNumber,
}

/** IMP-099: plain-English copy for each [PlanValidation] reason (never the raw enum name). Pure. */
fun planValidationMessage(reason: PlanValidation): String = when (reason) {
    PlanValidation.MissingContent -> "Add what should happen before saving."
    PlanValidation.ContentTooLong -> "That text is too long. Shorten it and try again."
    PlanValidation.ConditionTooLong -> "The condition is too long. Shorten it and try again."
    PlanValidation.ReminderWithCondition -> "A plain reminder cannot have a condition. Remove the condition or switch to a task."
    PlanValidation.InvalidFirstTime -> "Enter the first run as yyyy-MM-dd HH:mm, for example 2026-12-20 09:00."
    PlanValidation.TimeNotFuture -> "The first run is in the past. Pick a future date and time."
    PlanValidation.InvalidInterval -> "Enter the interval in whole minutes, for example 60."
    PlanValidation.InvalidClock -> "Enter times as HH:mm, separated by commas, for example 08:00, 12:30."
    PlanValidation.InvalidZone -> "That timezone was not recognised. Use a zone like Europe/London or leave it blank for this device's zone."
    PlanValidation.InvalidWeekdays -> "Pick at least one weekday for a weekly plan."
    PlanValidation.InvalidCooldown -> "Enter the cooldown in whole minutes, or leave it blank."
    PlanValidation.InvalidExecutionWindow -> "Check the run window times (HH:mm; 24:00 is allowed as the end)."
    PlanValidation.InvalidCallNumber -> "Enter 7 to 15 digits for the preauthorized call number, optionally starting with +."
}

private val CALL_NUMBER_SEPARATORS = Regex("[ ().-]")
private val CALL_NUMBER = Regex("\\+?[0-9]{7,15}")

/** Canonical form for a pre-authorized number: after removing spaces, parentheses, dots and dashes it is 7-15 digits (may start with +); null when it is not a number. */
fun normalizedCallNumber(value: String): String? =
    value.trim().replace(CALL_NUMBER_SEPARATORS, "").takeIf(CALL_NUMBER::matches)

class PlanValidationException(val reason: PlanValidation) : IllegalArgumentException(reason.name)

/** Raw page input is collected here; preview and final save must go through the same conversion rules. */
data class PlanDraft(
    val content: String,
    val reminder: Boolean = false,
    val condition: String = "",
    val repeat: PlanRepeat = PlanRepeat.Once,
    val firstAt: String,
    val intervalMinutes: String = "60",
    val clock: String = "09:00",
    val zone: String,
    val executionZone: String = zone,
    val weekdays: Set<Int> = emptySet(),
    val whenIdle: Boolean = false,
    val enabled: Boolean = true,
    val notifyWhen: ConditionNotify = ConditionNotify.BecomesMet,
    val cooldownMinutes: String = "",
    val executionWindow: PlanExecutionWindow = PlanExecutionWindow.Anytime,
    val windowStart: String = "22:00",
    val windowEnd: String = "02:00",
    val preauthorizedCallNumber: String = "",
    /** IMP-183: missed-run catch-up policy id (see PlanTimeline.kt). Null = default (CatchUpOnce). */
    val catchUpPolicyId: String? = null,
    /** When a copied first run lands exactly on a clock time repeated by a DST fallback, keep its offset; if the time field text and zone are unchanged, save by that exact instant, regardless of the repeat mode. */
    val copiedFirstAt: ZonedDateTime? = null,
)

private val EDIT_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
    .withResolverStyle(ResolverStyle.STRICT)

fun formatPlanEditorTime(atMs: Long, zone: String): String =
    EDIT_TIME.format(Instant.ofEpochMilli(atMs).atZone(ZoneId.of(zone)))

fun formatPlanEditorTime(at: LocalDateTime): String = EDIT_TIME.format(at)

/** The editor's "first run" becomes a local date-time; ISO times written by the model are accepted too, unparseable input returns null. */
fun parsePlanEditorTime(text: String, zone: String): LocalDateTime? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null
    val zoneId = runCatching { ZoneId.of(zone.trim()) }.getOrNull() ?: return null
    runCatching { Instant.parse(trimmed) }.getOrNull()?.let { return it.atZone(zoneId).toLocalDateTime() }
    return runCatching { LocalDateTime.parse(trimmed, EDIT_TIME) }.getOrNull()
}

private val PLAN_CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

/** Local times from the editor; any one mistyped returns null and the page keeps the user's original text. */
fun planClockEntries(text: String): List<LocalTime>? = runCatching {
    normalizedCalendarTimes(text.split(',', ';', '،', '\n')).map(LocalTime::parse)
}.getOrNull()

fun formatPlanClock(time: LocalTime): String = PLAN_CLOCK.format(time)

/** Time picker writes back to the editor: zero-padded, de-duplicated, sorted, matching the save-time clock rules. */
fun normalizedClockText(times: List<LocalTime>): String =
    times.map(::formatPlanClock).distinct().sorted().joinToString(", ")

fun newPlanDraft(nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): PlanDraft {
    val first = Instant.ofEpochMilli(nowMs).atZone(zone).plusHours(1).withSecond(0).withNano(0)
    return PlanDraft(
        content = "",
        firstAt = EDIT_TIME.format(first),
        zone = zone.id,
        weekdays = setOf(first.dayOfWeek.value),
    )
}

fun TriggerDefinition.toPlanDraft(): PlanDraft {
    val executionWindow = when {
        reminderText != null || executionWindows.isEmpty() -> PlanExecutionWindow.Anytime
        executionWindowZone == DEEPSEEK_OFF_PEAK_ZONE && executionWindows == DEEPSEEK_OFF_PEAK_WINDOWS -> PlanExecutionWindow.DeepSeekOffPeak
        else -> PlanExecutionWindow.Custom
    }
    val zone = calendarZone ?: executionWindowZone.takeIf { executionWindow == PlanExecutionWindow.Custom }
        ?: ZoneId.systemDefault().id
    val custom = executionWindows.firstOrNull().takeIf { executionWindow == PlanExecutionWindow.Custom }
    return PlanDraft(
        content = reminderText ?: goal,
        reminder = reminderText != null,
        condition = conditionGoal.orEmpty(),
        repeat = when {
            calendarTime != null && calendarDays.isEmpty() -> PlanRepeat.Daily
            calendarTime != null -> PlanRepeat.Weekly
            intervalMs != null -> PlanRepeat.Interval
            else -> PlanRepeat.Once
        },
        firstAt = formatPlanEditorTime(nextAtMs, zone),
        intervalMinutes = intervalMs?.let { (it / 60_000).toString() } ?: "60",
        clock = calendarClocks().takeIf { it.isNotEmpty() }?.joinToString(", ") ?: "09:00",
        zone = zone,
        executionZone = executionWindowZone.takeIf { executionWindow == PlanExecutionWindow.Custom } ?: zone,
        weekdays = calendarDays.toSet(),
        whenIdle = idleOnly,
        enabled = enabled,
        notifyWhen = notifyWhen,
        cooldownMinutes = cooldownMs?.let { (it / 60_000).toString() }.orEmpty(),
        executionWindow = executionWindow,
        windowStart = custom?.let { formatExecutionWindowMinute(it.startMinute) } ?: "22:00",
        windowEnd = custom?.let { formatExecutionWindowMinute(it.endMinute) } ?: "02:00",
        preauthorizedCallNumber = preauthorizedCallNumber.orEmpty(),
        catchUpPolicyId = catchUpPolicyId,
    )
}

fun TriggerDefinition.toCopyPlanDraft(nowMs: Long): PlanDraft {
    // The edit page has no enable switch: a copied task is enabled, same as a new one
    val draft = toPlanDraft().copy(enabled = true)
    return when {
        draft.repeat == PlanRepeat.Daily || draft.repeat == PlanRepeat.Weekly -> draft
        nextAtMs > nowMs -> draft.withCopiedFirstAt(nextAtMs)
        intervalMs != null -> {
            // The first run advances along the original schedule; the execution window only applies when computing the actual run time.
            val schedule = copy(executionWindowZone = null, executionWindows = emptyList())
            draft.withCopiedFirstAt(upcoming(schedule, nowMs + 1, 1).single())
        }
        else -> draft.copy(firstAt = newPlanDraft(nowMs, ZoneId.of(draft.zone)).firstAt)
    }
}

/**
 * When copying, round a "first run" with seconds up to the next minute,
 * so truncating the seconds cannot land before now and be rejected at save as "time not in the future".
 */
private fun roundedCopyFirstAt(atMs: Long, zone: String): ZonedDateTime {
    val time = Instant.ofEpochMilli(atMs).atZone(ZoneId.of(zone))
    return if (time.second == 0 && time.nano == 0) time else time.withSecond(0).withNano(0).plusMinutes(1)
}

/**
 * The copied first-run instant: upcoming ones (one-off and fixed interval) and the next shift of an expired interval all go through here.
 * The page only writes a local clock time; when it is exactly a fallback-repeated hour (that hour occurs twice that day), parsing by clock lands on the earlier one,
 * and if the earlier one is already past it cannot be saved, so its offset is recorded ([PlanDraft.copiedFirstAt]) and restored at save.
 */
private fun PlanDraft.withCopiedFirstAt(atMs: Long): PlanDraft {
    val firstAt = roundedCopyFirstAt(atMs, zone)
    val local = firstAt.toLocalDateTime()
    return copy(
        firstAt = formatPlanEditorTime(local),
        copiedFirstAt = firstAt.takeIf { it.offset != local.atZone(it.zone).offset },
    )
}

/**
 * Turn the form into a persistable plan. Editing replaces only the fields the form owns, keeping ID, conversation and execution ledger;
 * when condition semantics change, the old value can no longer serve as the baseline for the new condition.
 */
fun editedTrigger(
    draft: PlanDraft,
    original: TriggerDefinition?,
    newId: String,
    newThreadId: String,
    nowMs: Long,
    source: TriggerSource = TriggerSource.User,
    preserveFutureCalendarStart: Boolean = true,
): TriggerDefinition {
    val content = draft.content.trim()
    if (content.isEmpty()) invalid(PlanValidation.MissingContent)
    if (content.length > if (draft.reminder) 2_000 else 4_000) invalid(PlanValidation.ContentTooLong)
    val condition = draft.condition.trim().ifEmpty { null }
    if ((condition?.length ?: 0) > 2_000) invalid(PlanValidation.ConditionTooLong)
    if (draft.reminder && condition != null) invalid(PlanValidation.ReminderWithCondition)
    val zone = try { ZoneId.of(draft.zone.trim()) } catch (e: Exception) {
        invalid(PlanValidation.InvalidZone)
    }
    val execution = when {
        draft.reminder || draft.executionWindow == PlanExecutionWindow.Anytime -> null
        draft.executionWindow == PlanExecutionWindow.DeepSeekOffPeak ->
            DEEPSEEK_OFF_PEAK_ZONE to DEEPSEEK_OFF_PEAK_WINDOWS
        else -> try {
            ZoneId.of(draft.executionZone.trim()).id to listOf(customExecutionWindow(draft.windowStart, draft.windowEnd))
        } catch (e: Exception) {
            invalid(PlanValidation.InvalidExecutionWindow)
        }
    }
    val nextAt: Long
    var intervalMs: Long? = null
    var calendarTime: String? = null
    var calendarTimes: List<String> = emptyList()
    var calendarZone: String? = null
    var calendarDays: List<Int> = emptyList()
    when (draft.repeat) {
        PlanRepeat.Once, PlanRepeat.Interval -> {
            val firstAt = draft.firstAt.trim()
            // The form shows minutes only; when local time and zone are unchanged, keep the original plan's seconds and milliseconds.
            val originalTime = original?.takeIf {
                it.calendarTime == null && zone.id == it.toPlanDraft().zone &&
                    firstAt == formatPlanEditorTime(it.nextAtMs, zone.id)
            }?.nextAtMs
            val copiedTime = draft.copiedFirstAt?.takeIf {
                it.zone == zone && firstAt == formatPlanEditorTime(it.toLocalDateTime())
            }?.toInstant()?.toEpochMilli()
            nextAt = originalTime ?: copiedTime ?: try {
                // The model keeps ISO time to preserve seconds and offset; the page continues with local yyyy-MM-dd HH:mm.
                runCatching { Instant.parse(firstAt).toEpochMilli() }.getOrElse {
                    LocalDateTime.parse(firstAt, EDIT_TIME).atZone(zone).toInstant().toEpochMilli()
                }
            } catch (e: Exception) {
                invalid(PlanValidation.InvalidFirstTime)
            }
            if (draft.repeat == PlanRepeat.Interval) {
                val minutes = draft.intervalMinutes.trim().toLongOrNull()
                if (minutes == null || minutes !in 1..525_600) invalid(PlanValidation.InvalidInterval)
                intervalMs = minutes * 60_000
            }
            val unchangedTime = original != null && original.calendarTime == null &&
                original.nextAtMs == nextAt && original.intervalMs == intervalMs &&
                (!draft.enabled || original.enabled)
            if (nextAt <= nowMs && !unchangedTime) invalid(PlanValidation.TimeNotFuture)
        }
        PlanRepeat.Daily, PlanRepeat.Weekly -> {
            val days = if (draft.repeat == PlanRepeat.Weekly) draft.weekdays.sorted() else emptyList()
            if (draft.repeat == PlanRepeat.Weekly && (days.isEmpty() || days.any { it !in 1..7 })) {
                invalid(PlanValidation.InvalidWeekdays)
            }
            val clocks = try {
                normalizedCalendarTimes(draft.clock.split(',', ';', '،', '\n'))
            } catch (e: Exception) {
                invalid(PlanValidation.InvalidClock)
            }
            // A conversation may set a calendar plan's first slot in the future; when clock, zone and weekdays are unchanged, reuse that slot.
            val originalStart = original?.takeIf {
                preserveFutureCalendarStart && it.nextAtMs > nowMs && it.matchesCalendarRule(clocks, zone.id, days)
            }?.nextAtMs
            nextAt = originalStart ?: nextCalendarAt(clocks, zone.id, days, nowMs)
            calendarTime = clocks.first()
            calendarTimes = clocks.takeIf { it.size > 1 }.orEmpty()
            calendarZone = zone.id
            calendarDays = days
        }
    }
    val cooldownMs = if (condition != null && draft.cooldownMinutes.isNotBlank()) {
        val minutes = draft.cooldownMinutes.trim().toLongOrNull()
        if (minutes == null || minutes !in 1..525_600) invalid(PlanValidation.InvalidCooldown)
        minutes * 60_000
    } else null
    val reminderText = content.takeIf { draft.reminder }
    val preauthorizedCallNumber = if (draft.reminder) null else draft.preauthorizedCallNumber.trim().ifEmpty { null }
        ?.let { normalizedCallNumber(it) ?: invalid(PlanValidation.InvalidCallNumber) }
    val base = original ?: TriggerDefinition(newId, newThreadId, content, nextAt, source = source)
    val updated = base.copy(
        goal = content,
        nextAtMs = nextAt,
        intervalMs = intervalMs,
        conditionGoal = condition,
        enabled = draft.enabled,
        idleOnly = draft.whenIdle,
        reminderText = reminderText,
        calendarTime = calendarTime,
        calendarZone = calendarZone,
        calendarDays = calendarDays,
        calendarTimes = calendarTimes,
        notifyWhen = draft.notifyWhen,
        cooldownMs = cooldownMs,
        executionWindowZone = execution?.first,
        executionWindows = execution?.second.orEmpty(),
        preauthorizedCallNumber = preauthorizedCallNumber,
        // IMP-183: the draft always carries the policy (toPlanDraft seeds
        // it from the original; a new plan leaves it null = default), so
        // an edit never silently resets a plan's missed-run choice.
        catchUpPolicyId = draft.catchUpPolicyId,
    )
    return if (original == null) updated else updated.withConditionHistoryFrom(original)
}

private fun invalid(reason: PlanValidation): Nothing = throw PlanValidationException(reason)
