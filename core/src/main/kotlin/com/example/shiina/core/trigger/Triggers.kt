package com.example.shiina.core.trigger

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Who created the plan: the user by hand, the model (schedule_task), an external script (broadcast); display only, but traceable when something goes wrong. */
@Serializable
enum class TriggerSource { User, Model, External }

@Serializable
data class TriggerDefinition(
    val id: String,
    val threadId: String,
    val goal: String,
    val nextAtMs: Long,
    /** null null is one-shot; interval triggers merge backed-up slots and make up exactly once. */
    val intervalMs: Long? = null,
    /** Checked in the sandbox/web first; the goal runs only when the check passes. */
    val conditionGoal: String? = null,
    val enabled: Boolean = true,
    /** At the due time, runs only when no foreground task is active; when busy, the watchdog re-checks later. */
    val idleOnly: Boolean = false,
    /** Whether the last valid check met the condition (skips inside the cooldown do not count); used to run the action only on a state change. */
    val lastConditionMet: Boolean? = null,
    /** Fixed reminder text; when non-empty, delivered directly at the due time without starting the model. */
    val reminderText: String? = null,
    /** Repeats by local clock time in the given zone; empty means a fixed millisecond interval or a single run. */
    val calendarTime: String? = null,
    val calendarZone: String? = null,
    val calendarDays: List<Int> = emptyList(),
    /** With a condition: run only when it first becomes met (default), or on every met check. */
    val notifyWhen: ConditionNotify = ConditionNotify.BecomesMet,
    /** Minimum gap between two action dispatches; a met check inside the cooldown is deferred until the cooldown ends. */
    val cooldownMs: Long? = null,
    /** Key value recorded by the most recent valid check. */
    val lastValue: String? = null,
    /** Comparison baseline: the value at the last action dispatch; before any dispatch, the first checked value. */
    val baselineValue: String? = null,
    val baselineAtMs: Long? = null,
    /** Planned time of the check that last dispatched an action because the condition was met; the cooldown counts from here. */
    val lastFiredAtMs: Long? = null,
    /** Multi-clock plan; a single-clock plan still uses only calendarTime, the main file stays compatible with old versions, and the host stores the full list in extended state. */
    val calendarTimes: List<String> = emptyList(),
    /** Who created the plan: user by hand / model / external script; display and tracing only. */
    val source: TriggerSource = TriggerSource.Model,
    /**
     * The one number the user pre-approved in the plan editor for this plan to dial (normalized spelling, see [normalizedCallNumber]); when this plan runs, dialing it needs no per-call confirmation,
     * dialing any other number still asks. Only the user can set this in the edit screen; when the model changes the plan's goal or condition it is cleared (see ScheduleTask).
     */
    val preauthorizedCallNumber: String? = null,
    /** Local window during which model tasks may run; empty means any time. Fixed reminders and manual run-now ignore it. */
    val executionWindowZone: String? = null,
    val executionWindows: List<ExecutionWindow> = emptyList(),
    /** Plan queued by a mini-app data source (design doc section 9.1): the owning mini-app's id; null for ordinary plans. */
    val miniappId: String? = null,
    /** Same as above: that data source's id. */
    val miniappFeed: String? = null,
    /** Plan created in a message channel: the channel and owner that created it; every due time's result and reminder go back here. Null when created on the phone. */
    val channelPeer: com.example.shiina.core.run.ChannelPeer? = null,
    /** IMP-183: missed-run policy for this plan (see PlanTimeline.kt). Null = default (CatchUpOnce). */
    val catchUpPolicyId: String? = null,
) {
    init {
        require(id.isNotBlank() && threadId.isNotBlank() && goal.isNotBlank())
        require(nextAtMs >= 0 && (intervalMs == null || intervalMs > 0))
        require(calendarTime == null || (intervalMs == null && calendarZone != null && calendarDays.all { it in 1..7 }))
        require(cooldownMs == null || cooldownMs > 0)
        require(calendarTimes.isEmpty() || (calendarTime == calendarTimes.first() &&
            calendarTimes == normalizedCalendarTimes(calendarTimes)))
        require(executionWindows.isEmpty() || (executionWindowZone != null &&
            runCatching { ZoneId.of(executionWindowZone) }.isSuccess && executionWindows.all(::isValidExecutionWindow)))
        require(executionWindows.isNotEmpty() || executionWindowZone == null)
    }

    fun calendarClocks(): List<String> = calendarTimes.ifEmpty { listOfNotNull(calendarTime) }

    /** The actual executable time after the due time; reminders consume no model and are not deferred by cheap windows. */
    fun executionAtOrAfter(atMs: Long): Long =
        if (executionWindows.isEmpty() || reminderText != null) atMs
        else nextExecutionWindowAt(executionWindows, executionWindowZone!!, atMs)
}

/** Clock time, zone and weekdays after editor normalization. */
internal fun TriggerDefinition.matchesCalendarRule(clocks: List<String>, zone: String, days: List<Int>): Boolean =
    calendarTime != null && calendarDays.distinct().sorted() == days && runCatching {
        ZoneId.of(calendarZone).id == zone && normalizedCalendarTimes(calendarClocks()) == clocks
    }.getOrDefault(false)

@Serializable
enum class TriggerWindowState { Claimed, Dispatched, ActionDispatched, Delivered, Skipped, Failed, Unknown }

@Serializable
data class TriggerWindow(
    val triggerId: String,
    val dueAtMs: Long,
    val claimedAtMs: Long,
    val missedIntervals: Long = 0,
    val state: TriggerWindowState = TriggerWindowState.Claimed,
    val reason: String? = null,
) {
    val key get() = "$triggerId:$dueAtMs"
}

/**
 * How many times in a row this plan already failed before [currentKey]'s slot: count failures backwards from the immediately previous slot, stopping at a delivered or unknown outcome;
 * slots skipped because the condition was unmet and slots without an outcome yet do not count and do not break the count. 0 when [currentKey] is unrecognized.
 */
fun failureStreakBefore(windows: List<TriggerWindow>, currentKey: String): Int {
    val current = windows.firstOrNull { it.key == currentKey } ?: return 0
    var streak = 0
    for (w in windows.filter { it.triggerId == current.triggerId && it.dueAtMs < current.dueAtMs }.sortedByDescending { it.dueAtMs }) {
        when (w.state) {
            TriggerWindowState.Failed -> streak++
            TriggerWindowState.Delivered, TriggerWindowState.Unknown -> return streak
            else -> Unit
        }
    }
    return streak
}

/** claimDue claimDue must persist the next time together with the pending ledger; dispatch only after it returns. */
interface TriggerStore {
    fun upsert(trigger: TriggerDefinition)
    fun get(id: String): TriggerDefinition?
    fun all(): List<TriggerDefinition>
    fun windows(): List<TriggerWindow>
    fun claimDue(nowMs: Long, eligible: (TriggerDefinition) -> Boolean = { true }): List<TriggerWindow>
    /** Runs once manually, without changing the original next planned time. */
    fun claimNow(id: String, nowMs: Long): TriggerWindow?
    fun mark(key: String, state: TriggerWindowState, reason: String? = null): Boolean
    /** A one-shot task is deleted only once its result is certainly delivered. */
    fun retireDeliveredOneShots()
    fun remove(id: String)
}

@Serializable
data class TriggerSnapshot(val triggers: List<TriggerDefinition>, val windows: List<TriggerWindow>) {
    fun recentWindows(triggerId: String, limit: Int): List<TriggerWindow> = windows.asSequence()
        .filter { it.triggerId == triggerId }
        .sortedWith(compareByDescending<TriggerWindow> { it.claimedAtMs }.thenByDescending { it.dueAtMs })
        .take(limit)
        .toList()
}

/** Pure in-memory implementation; the file implementation reuses the same state transitions. */
class MemoryTriggerStore(initial: TriggerSnapshot = TriggerSnapshot(emptyList(), emptyList())) : TriggerStore {
    private val triggers = linkedMapOf<String, TriggerDefinition>()
    private val ledger = linkedMapOf<String, TriggerWindow>()

    init {
        initial.triggers.forEach { triggers[it.id] = it }
        initial.windows.forEach { ledger[it.key] = it }
    }

    @Synchronized fun snapshot() = TriggerSnapshot(triggers.values.toList(), ledger.values.toList())

    @Synchronized override fun upsert(trigger: TriggerDefinition) { triggers[trigger.id] = trigger.storable() }

    /** Saves the edit and ends the old condition check's dispatch eligibility; actions already started keep finishing. */
    @Synchronized fun edit(trigger: TriggerDefinition, original: TriggerDefinition? = null): Boolean {
        val previous = triggers[trigger.id] ?: return false
        val updated = if (original != null) trigger.withLatestSchedule(original, previous) else trigger
        if (previous.conditionGoal != null) {
            ledger.values.filter { it.triggerId == trigger.id &&
                (it.state == TriggerWindowState.Claimed || it.state == TriggerWindowState.Dispatched) }
                .forEach { mark(it.key, TriggerWindowState.Skipped, CONDITION_PLAN_EDITED) }
        }
        triggers[trigger.id] = updated.storable().withConditionHistoryFrom(previous)
        return true
    }

    @Synchronized override fun remove(id: String) {
        triggers.remove(id)
        ledger.entries.removeAll { it.value.triggerId == id }
    }
    @Synchronized override fun get(id: String) = triggers[id]
    @Synchronized override fun all() = triggers.values.toList()
    @Synchronized override fun windows() = ledger.values.toList()

    @Synchronized override fun claimDue(nowMs: Long, eligible: (TriggerDefinition) -> Boolean): List<TriggerWindow> {
        val active = ledger.values.filter { it.state == TriggerWindowState.Claimed ||
            it.state == TriggerWindowState.Dispatched || it.state == TriggerWindowState.ActionDispatched }
            .map { it.triggerId }.toSet()
        val due = triggers.values.filter { it.enabled && it.id !in active && it.nextAtMs <= nowMs &&
            ledger["${it.id}:${it.nextAtMs}"] == null && eligible(it) } // same as TriggerDefinition.slotTaken
        return due.map { t ->
            val interval = t.intervalMs
            val missed = if (interval == null) 0 else (nowMs - t.nextAtMs) / interval
            val window = TriggerWindow(t.id, t.nextAtMs, nowMs, missed)
            ledger[window.key] = window
            triggers[t.id] = when {
                t.calendarTime != null -> t.copy(nextAtMs = nextCalendarAt(t.calendarClocks(), t.calendarZone!!,
                    t.calendarDays, nowMs))
                interval != null -> t.copy(nextAtMs = t.nextAtMs + (missed + 1) * interval)
                else -> t.copy(enabled = false)
            }
            window
        }
    }

    @Synchronized override fun claimNow(id: String, nowMs: Long): TriggerWindow? {
        if (triggers[id] == null || ledger.values.any { it.triggerId == id && it.state in setOf(
                TriggerWindowState.Claimed, TriggerWindowState.Dispatched, TriggerWindowState.ActionDispatched) }) return null
        val at = generateSequence(nowMs) { it + 1 }.first { "$id:$it" !in ledger }
        return TriggerWindow(id, at, nowMs).also { ledger[it.key] = it }
    }

    @Synchronized override fun mark(key: String, state: TriggerWindowState, reason: String?): Boolean {
        val old = ledger[key] ?: return false
        if (old.state == TriggerWindowState.Delivered || old.state == TriggerWindowState.Skipped || old.state == TriggerWindowState.Failed) return false
        ledger[key] = old.copy(state = state, reason = reason)
        if (state == TriggerWindowState.Delivered || state == TriggerWindowState.Skipped ||
            state == TriggerWindowState.Failed || state == TriggerWindowState.Unknown)
            pruneCompleted(old.triggerId)
        return true
    }

    private fun pruneCompleted(id: String) {
        ledger.values.filter { it.triggerId == id && it.state in setOf(
            TriggerWindowState.Delivered, TriggerWindowState.Skipped, TriggerWindowState.Failed,
            TriggerWindowState.Unknown) }
            .sortedByDescending { it.dueAtMs }.drop(100).forEach { ledger.remove(it.key) }
    }

    @Synchronized override fun retireDeliveredOneShots() {
        val retired = triggers.values.filter { it.intervalMs == null && it.calendarTime == null && ledger.values.any { w ->
            w.triggerId == it.id && w.dueAtMs == it.nextAtMs && w.state == TriggerWindowState.Delivered } }
            .map { it.id }
        retired.forEach { id -> triggers.remove(id); ledger.entries.removeAll { it.value.triggerId == id } }
    }
}

private fun TriggerDefinition.withLatestSchedule(original: TriggerDefinition, previous: TriggerDefinition): TriggerDefinition {
    // // A fixed-interval plan may already have fired while the editor was open; with the schedule unchanged, keep the ledger-advanced next time.
    if (intervalMs != null && intervalMs == original.intervalMs && intervalMs == previous.intervalMs &&
        nextAtMs == original.nextAtMs
    ) return copy(nextAtMs = previous.nextAtMs)

    // // A calendar schedule may likewise have advanced or been moved by chat. With the form's rules unchanged, keep the updated stored schedule.
    val zone = calendarZone ?: return this
    val clocks = calendarClocks()
    if (!original.matchesCalendarRule(clocks, zone, calendarDays)) return this
    if (previous.nextAtMs == original.nextAtMs && previous.matchesCalendarRule(clocks, zone, calendarDays)) return this
    return copy(
        nextAtMs = previous.nextAtMs,
        intervalMs = previous.intervalMs,
        calendarTime = previous.calendarTime,
        calendarTimes = previous.calendarTimes,
        calendarZone = previous.calendarZone,
        calendarDays = previous.calendarDays,
    )
}

/**
 * This slot of the plan is already booked (claimed, run, or running): [TriggerStore.claimDue] will not claim it again, and both sides' conditions must agree.
 * A one-shot plan's next time does not advance after claiming, which is exactly this; a repeating plan moves to its next slot when claimed.
 */
fun TriggerDefinition.slotTaken(windows: List<TriggerWindow>): Boolean =
    windows.any { it.triggerId == id && it.dueAtMs == nextAtMs }

/**
 * Whether the plans-page switch can be toggled: enabled plans can always pause; for disabled ones it depends on whether this slot already ran, matching [TriggerEngine.setEnabled].
 * A one-shot plan whose slot already ran cannot be re-enabled (change its time or run now to run again); a manual run is booked on another slot and does not occupy this one.
 */
fun TriggerDefinition.canToggle(windows: List<TriggerWindow>): Boolean = enabled || !slotTaken(windows)

/** Advances by the local calendar, keeping the same clock time across DST; nonexistent clock times use the system's forward-adjustment rule. */
fun nextCalendarAt(time: String, zone: String, days: List<Int>, afterMs: Long): Long =
    nextCalendarAt(listOf(time), zone, days, afterMs)

/** Several times on one day share one next-time pick; when a DST jump lands two clock times on the same instant, dispatch only once. */
fun nextCalendarAt(times: List<String>, zone: String, days: List<Int>, afterMs: Long): Long {
    require(times.isNotEmpty())
    val localTimes = times.map(LocalTime::parse)
    val zoneId = ZoneId.of(zone)
    var date = Instant.ofEpochMilli(afterMs).atZone(zoneId).toLocalDate()
    repeat(9) {
        if (days.isEmpty() || date.dayOfWeek.value in days) {
            val candidate = localTimes.map { date.atTime(it).atZone(zoneId).toInstant().toEpochMilli() }
                .filter { it > afterMs }.minOrNull()
            if (candidate != null) return candidate
        }
        date = date.plusDays(1)
    }
    error("calendar schedule has no matching day")
}

private val CALENDAR_CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

/** UI Minute-clock validation, deduplication and sorting shared by the UI and the model. */
fun normalizedCalendarTimes(times: List<String>): List<String> {
    require(times.isNotEmpty())
    return times.map { raw ->
        val time = LocalTime.parse(raw.trim())
        require(time.second == 0 && time.nano == 0)
        CALENDAR_CLOCK.format(time)
    }.distinct().sorted()
}

/**
 * When the next time changes, a calendar plan swaps the moved clock time (the one the current next time corresponds to) for the new one and keeps the others;
 * when nothing matches, a single clock time is replaced, and with several all are kept and the new one added. Saving and preview must share this conversion.
 * Switch: a user-paused plan stays paused after editing and needs a separate resume ([TriggerEngine.setEnabled]); a one-shot plan auto-closed when its claimed slot finished running
 * ((that slot is already booked, see [slotTaken]; the user cannot close such plans, see [canToggle]) reopens when its time changes, since that means run it again.
 * [windows] [windows] is the execution ledger, used to tell these two kinds of "off" apart.
 */
fun TriggerDefinition.rescheduledTo(nextAtMs: Long, windows: List<TriggerWindow>): TriggerDefinition {
    val local = calendarZone?.let { zone ->
        CALENDAR_CLOCK.format(Instant.ofEpochMilli(nextAtMs).atZone(ZoneId.of(zone)))
    }
    val clocks = calendarClocks()
    // // Compare instants by the next time's local date; a clock time pushed forward by a DST jump is still recognized; clock times are minute-granular, so the next time is truncated to the minute first
    val minute = this.nextAtMs - Math.floorMod(this.nextAtMs, 60_000L)
    val moved = calendarZone?.let { zone ->
        val zoneId = ZoneId.of(zone)
        val day = Instant.ofEpochMilli(minute).atZone(zoneId).toLocalDate()
        clocks.firstOrNull { day.atTime(LocalTime.parse(it)).atZone(zoneId).toInstant().toEpochMilli() == minute }
    } ?: clocks.singleOrNull()
    val times = if (calendarTime == null) emptyList()
        else normalizedCalendarTimes(listOfNotNull(local) + (clocks - setOfNotNull(moved)))
    return copy(nextAtMs = nextAtMs, enabled = enabled || slotTaken(windows), calendarTime = times.firstOrNull(), calendarTimes = times)
}

/**
 * The switch after a model edit, same rule as [rescheduledTo]: edit itself never flips the switch (on/off only via pause/resume); pause / resume),
 * user-paused stays paused; a one-shot plan auto-closed when its claimed slot finished ([original]'s slot is already booked) reopens when its time changes.
 */
fun TriggerDefinition.reopenedIfRanAndMoved(original: TriggerDefinition, windows: List<TriggerWindow>): TriggerDefinition =
    if (!enabled && nextAtMs != original.nextAtMs && original.slotTaken(windows)) copy(enabled = true) else this

/** Preview while editing/creating: the first trigger no earlier than [afterMs] counts too, then advances by the plan's own zone and repeat rules. */
fun upcoming(def: TriggerDefinition, afterMs: Long, count: Int): List<Long> {
    if (count <= 0) return emptyList()
    val out = ArrayList<Long>(count)
    val constrained = def.executionWindows.isNotEmpty() && def.reminderText == null
    when {
        def.calendarTime != null -> {
            var at = if (!constrained && def.nextAtMs < afterMs)
                nextCalendarAt(def.calendarClocks(), def.calendarZone!!, def.calendarDays, afterMs)
            else def.nextAtMs
            repeat(count) {
                val earliest = if (out.isEmpty()) maxOf(at, afterMs) else at
                val runAt = def.executionAtOrAfter(earliest)
                out += runAt
                at = nextCalendarAt(def.calendarClocks(), def.calendarZone!!, def.calendarDays, runAt)
            }
        }
        def.intervalMs != null && def.intervalMs > 0 -> {
            val interval = def.intervalMs
            var scheduled = def.nextAtMs
            if (!constrained && scheduled < afterMs) scheduled += ((afterMs - scheduled - 1) / interval + 1) * interval
            repeat(count) {
                val earliest = if (out.isEmpty()) maxOf(scheduled, afterMs) else scheduled
                val runAt = def.executionAtOrAfter(earliest)
                out += runAt
                scheduled += ((runAt - scheduled) / interval + 1) * interval
            }
        }
        else -> out += def.executionAtOrAfter(if (constrained) maxOf(def.nextAtMs, afterMs) else def.nextAtMs)
    }
    return out
}

/** Scheduling is host-implemented; core books first, then dispatches, so an abnormal restart never re-runs a claimed slot. */
class TriggerEngine(private val store: TriggerStore, private val scheduleAlarm: (Long?) -> Unit,
    private val isIdle: () -> Boolean = { true }, private val idleRetryMs: Long = 60_000L,
    private val dispatch: (TriggerDefinition, TriggerWindow) -> Unit) {
    fun rearm(nowMs: Long) {
        store.windows().filter { it.state == TriggerWindowState.Claimed }
            .forEach { store.mark(it.key, TriggerWindowState.Unknown, "process restarted before dispatch confirmation") }
        val idle = isIdle()
        val windows = store.windows()
        val active = windows.filter { it.state == TriggerWindowState.Claimed ||
            it.state == TriggerWindowState.Dispatched || it.state == TriggerWindowState.ActionDispatched }
            .map { it.triggerId }.toSet()
        // // claimDue never claims a plan whose slot is already booked, so do not arm an alarm for it: arming by due time means "fire immediately", then it still cannot be claimed, spinning forever
        scheduleAlarm(store.all().filter { it.enabled && (it.id in active || !it.slotTaken(windows)) }.minOfOrNull {
            if (it.id in active) nowMs + idleRetryMs
            else {
                val earliest = maxOf(if (it.idleOnly && !idle) nowMs + idleRetryMs else nowMs, it.nextAtMs)
                it.executionAtOrAfter(earliest)
            }
        })
    }

    /**
     * Pauses or resumes [id]; changes nothing and returns false when there is no such plan, or when the slot to resume is already booked ([slotTaken], a claimed one-shot plan):
     * resuming would never run again anyway; to run again, change the time (which reopens it, see [rescheduledTo]) or run now (the plans page offers no switch for such plans either).
     */
    fun setEnabled(id: String, enabled: Boolean, nowMs: Long): Boolean {
        val trigger = store.get(id) ?: return false
        if (enabled && trigger.slotTaken(store.windows())) return false
        // // When a condition plan is paused, the check still running or awaiting its result dispatches no action (same as editing); actions already running finish normally
        if (!enabled && trigger.conditionGoal != null) {
            store.windows().filter { it.triggerId == id &&
                (it.state == TriggerWindowState.Claimed || it.state == TriggerWindowState.Dispatched) }
                .forEach { store.mark(it.key, TriggerWindowState.Skipped, CONDITION_PLAN_DISABLED) }
        }
        store.upsert(trigger.copy(enabled = enabled))
        rearm(nowMs)
        return true
    }

    /** After a zone change, recompute local times and custom windows that followed the device's old zone into the new zone; explicitly pinned other zones (e.g. a UTC price window) stay untouched. */
    fun rezone(nowMs: Long, fromZone: String, toZone: ZoneId) {
        if (fromZone == toZone.id) return
        store.all().filter { (it.enabled && it.calendarTime != null && it.calendarZone == fromZone) ||
            it.executionWindowZone == fromZone }
            .forEach { t ->
                val moveCalendar = t.enabled && t.calendarTime != null && t.calendarZone == fromZone
                val moveExecution = t.executionWindowZone == fromZone &&
                    !(t.executionWindowZone == DEEPSEEK_OFF_PEAK_ZONE && t.executionWindows == DEEPSEEK_OFF_PEAK_WINDOWS)
                store.upsert(
                    t.copy(
                        calendarZone = if (moveCalendar) toZone.id else t.calendarZone,
                        nextAtMs = if (moveCalendar) nextCalendarAt(t.calendarClocks(), toZone.id, t.calendarDays, nowMs) else t.nextAtMs,
                        executionWindowZone = if (moveExecution) toZone.id else t.executionWindowZone,
                    )
                )
            }
        rearm(nowMs)
    }

    fun fire(nowMs: Long) {
        val idle = isIdle()
        store.claimDue(nowMs) { (!it.idleOnly || idle) && it.executionAtOrAfter(nowMs) == nowMs }.forEach { window ->
            val trigger = store.get(window.triggerId) ?: return@forEach
            try {
                dispatch(trigger, window)
                store.mark(window.key, TriggerWindowState.Dispatched)
            } catch (e: Exception) {
                store.mark(window.key, TriggerWindowState.Unknown, e::class.simpleName)
            }
        }
        rearm(nowMs)
    }
}

/** The plan stays forever and is used at every due time: the channel side records only who it is, not the reply position of the creating message (see [com.example.shiina.core.run.ChannelPeer.replyReference]). */
private fun TriggerDefinition.storable(): TriggerDefinition =
    if (channelPeer?.replyReference == null) this else copy(channelPeer = channelPeer.withoutReplyReference())
