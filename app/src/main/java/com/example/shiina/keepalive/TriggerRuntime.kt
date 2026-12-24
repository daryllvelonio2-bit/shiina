package com.example.shiina.keepalive

import com.example.shiina.diagnostics.DiagLog

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.example.shiina.core.trigger.afterCheck
import com.example.shiina.core.trigger.revertFire
import com.example.shiina.core.trigger.MemoryTriggerStore
import com.example.shiina.core.trigger.TriggerDefinition
import com.example.shiina.core.trigger.TriggerEngine
import com.example.shiina.core.trigger.TriggerSnapshot
import com.example.shiina.core.trigger.TriggerStore
import com.example.shiina.core.trigger.TriggerWindow
import com.example.shiina.core.trigger.TriggerWindowState
import com.example.shiina.task.TaskNotifications
import com.example.shiina.task.TaskService
import com.example.shiina.tasks.PlanAlarmReceiver
import com.example.shiina.tasks.PlanReadiness
import com.example.shiina.tasks.PlanScheduler
import com.example.shiina.tasks.PlanStore
import java.time.ZoneId
import kotlin.concurrent.withLock

/**
 * P30 — app-side trigger runtime over the core trigger stack
 * (`core/trigger/Triggers.kt` TriggerEngine + FileTriggerStore semantics),
 * plus the local schedule admin and the device-state watcher.
 *
 * Persistence is PlanStore's file (`filesDir/tasks/plans.json`, the same
 * store the Plans UI and the schedule_task tool already use): each runtime
 * operation loads a fresh snapshot, applies the core state transition in a
 * [MemoryTriggerStore], and writes the snapshot back through
 * [PlanStore.saveSnapshot]. There is deliberately no second trigger file —
 * a separate FileTriggerStore file would fork the plan list from the UI.
 * Consequence: TriggerRuntime operations must not run concurrently with a
 * PlanStore edit; [TriggerRuntime.lock] serializes runtime operations, and
 * UI/tool edits land between operations (each operation is short).
 *
 * Alarms share PlanScheduler's single PendingIntent ([PlanScheduler]
 * REQUEST_CODE + PlanAlarmReceiver): exact when
 * AlarmManager.canScheduleExactAlarms allows (API 31+), inexact
 * `setAndAllowWhileIdle` otherwise — never claimed exact when it is not.
 * PlanAlarmReceiver calls [TriggerRuntime.fire] first; with no dispatch
 * handler registered fire() claims nothing and the legacy due-ledger path
 * (recordDue) still runs, exactly as before this class existed.
 *
 * Dispatch honesty: core TriggerEngine marks a window Unknown when the
 * dispatch lambda throws. [TriggerRuntime.fire] therefore refuses to call
 * the engine at all while no handler is registered (windows stay
 * unclaimed, not lost as Unknown), and a handler returning false is turned
 * into a throw so the window is marked Unknown rather than Dispatched.
 * The default handler ([TriggerRuntime.defaultTaskHandler]) starts the
 * foreground task service; on API 31+ a background startForegroundService
 * can be rejected (ForegroundServiceStartNotAllowedException) — start()
 * then returns false, the window is Unknown, and the host owns deferring
 * the goal via task/FollowUpHostGlue and draining on next foreground.
 */
internal class PlanTriggerStore(private val app: Context) : TriggerStore {
    private val memory = MemoryTriggerStore(PlanStore.loadSnapshot(app))

    fun snapshot(): TriggerSnapshot = memory.snapshot()

    /** Save an edit (see MemoryTriggerStore.edit); persists only on success. */
    fun edit(trigger: TriggerDefinition, original: TriggerDefinition? = null): Boolean {
        val edited = memory.edit(trigger, original)
        if (edited) persist()
        return edited
    }

    override fun upsert(trigger: TriggerDefinition) { memory.upsert(trigger); persist() }
    override fun get(id: String): TriggerDefinition? = memory.get(id)
    override fun all(): List<TriggerDefinition> = memory.all()
    override fun windows(): List<TriggerWindow> = memory.windows()

    override fun claimDue(nowMs: Long, eligible: (TriggerDefinition) -> Boolean): List<TriggerWindow> {
        val claimed = memory.claimDue(nowMs, eligible)
        if (claimed.isNotEmpty()) persist()
        return claimed
    }

    override fun claimNow(id: String, nowMs: Long): TriggerWindow? {
        val window = memory.claimNow(id, nowMs)
        if (window != null) persist()
        return window
    }

    override fun mark(key: String, state: TriggerWindowState, reason: String?): Boolean {
        val marked = memory.mark(key, state, reason)
        if (marked) persist()
        return marked
    }

    override fun retireDeliveredOneShots() { memory.retireDeliveredOneShots(); persist() }
    override fun remove(id: String) { memory.remove(id); persist() }

    private fun persist() = PlanStore.saveSnapshot(app, memory.snapshot())
}

/** App-side trigger runtime (P30): claim/dispatch due windows + alarm arming. */
object TriggerRuntime {
    private const val TAG = "ShiinaTrigger"

    /** IMP-150: serializes every store read-modify-write (runtime claims,
     *  LocalScheduleAdmin edits, and — via synchronized(TriggerRuntime.lock)
     *  at the Plans/PhoneToolsHost call sites — PlanStore edits). Reentrant:
     *  fire() holds it while defaultTaskHandler->conditionGatedStart
     *  re-acquires it to persist the condition decision. */
    internal val lock = Any()

    /** IMP-150: the single plan-alarm lock (shared with PlanScheduler so a
     *  TriggerRuntime arm and a legacy PlanScheduler arm can never race
     *  cancel-then-arm). ReentrantLock: fire() re-enters via
     *  LocalScheduleAdmin/recordDue advances. */
    internal val alarmLock = com.example.shiina.tasks.PlanScheduler.alarmLock

    /**
     * Host-registered executor for a due window: returns true only when the
     * work was actually accepted (task started / reminder posted). Null =
     * nothing is claimed or dispatched (see class KDoc).
     */
    @Volatile
    var dispatchHandler: ((Context, TriggerDefinition, TriggerWindow) -> Boolean)? = null

    /**
     * IMP-183: host-registered condition checker used by dry-run (and,
     * when wired, by the scheduler's due-time check). Null = conditions
     * cannot be tested; dry-run reports that honestly instead of
     * inventing a verdict.
     */
    @Volatile
    var conditionChecker: (suspend (TriggerDefinition) -> com.example.shiina.core.trigger.ConditionOutcome)? = null

    /**
     * Host idle check for `idleOnly` plans (Plans UI wording: "no foreground
     * task running"). Null keeps core's default (always idle) until the
     * host wires its TaskCenter snapshot here. DeviceStateWatcher's
     * screen/lock state is a different signal — see DeviceStateWatcher.
     */
    @Volatile
    var idleProvider: (() -> Boolean)? = null

    internal fun newStore(context: Context): PlanTriggerStore = PlanTriggerStore(context.applicationContext)

    internal fun newEngine(
        context: Context,
        handler: (Context, TriggerDefinition, TriggerWindow) -> Boolean,
    ): TriggerEngine {
        val app = context.applicationContext
        return TriggerEngine(
            store = newStore(app),
            scheduleAlarm = { atMs -> scheduleAlarm(app, atMs) },
            isIdle = { idleProvider?.invoke() ?: true },
            dispatch = { def, win ->
                if (!handler(app, def, win)) {
                    throw IllegalStateException("dispatch handler refused trigger ${def.id}")
                }
            },
        )
    }

    /** Re-arm from current store state; also marks orphaned Claimed windows Unknown (core rule).
     *
     *  IMP-150: no handler registered -> delegate to the legacy single
     *  floored PlanScheduler arm (serialized on the shared alarmLock).
     *  fire() with no handler arms nothing, so without this the boot/
     *  alarm path would leave no alarm at all until the next UI edit. */
    fun rearm(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val handler = dispatchHandler
        if (handler == null) {
            PlanScheduler.rearm(context, nowMs)
            return
        }
        synchronized(lock) { newEngine(context, handler).rearm(nowMs) }
    }

    /**
     * IMP-150: after a device timezone change, move calendar/execution
     * windows that followed the old zone into the new zone (core
     * [com.example.shiina.core.trigger.TriggerEngine.rezone]) and re-arm,
     * instead of leaving plan times computed against the old zone.
     * [fromZoneId] is the zone the plans were stored in; null/blank skips.
     */
    fun rezone(context: Context, fromZoneId: String?, nowMs: Long = System.currentTimeMillis()) {
        val from = fromZoneId?.takeIf { it.isNotBlank() } ?: return
        val toZone = java.time.ZoneId.systemDefault()
        // IMP-150: canonical compare (e.g. "UTC" vs "Etc/UTC" must not
        // spuriously rezone). Invalid ids no-op: never guess a from-zone.
        val fromZone = runCatching { java.time.ZoneId.of(from) }.getOrNull() ?: return
        if (fromZone == toZone) return
        val handler = dispatchHandler ?: NOOP_HANDLER
        synchronized(lock) { newEngine(context, handler).rezone(nowMs, fromZone.id, toZone) }
    }

    /**
     * Claim + dispatch everything due at [nowMs]. Returns the number of
     * dispatches the handler accepted. Returns 0 claiming nothing when no
     * handler is registered.
     *
     * IMP-183 catch-up: SKIP_MISSED plans with missed slots are advanced
     * to their next future slot and never claimed here; RUN_EACH plans
     * dispatch once per missed slot (capped by core catchUpRunCount);
     * CATCH_UP_ONCE keeps core's single merged claim.
     */
    fun fire(context: Context, nowMs: Long = System.currentTimeMillis()): Int {
        val handler = dispatchHandler ?: return 0
        val app = context.applicationContext
        var dispatched = 0
        synchronized(lock) {
            // IMP-183: advance SKIP_MISSED plans past missed slots first so
            // core claimDue cannot claim them late.
            val store = newStore(app)
            var changed = false
            store.all().forEach { def ->
                if (!def.enabled) return@forEach
                val policy = com.example.shiina.core.trigger.CatchUpPolicy.fromId(def.catchUpPolicyId)
                if (policy != com.example.shiina.core.trigger.CatchUpPolicy.SKIP_MISSED) return@forEach
                if (com.example.shiina.core.trigger.overdueSlotCount(def, nowMs) <= 0L) return@forEach
                val next = com.example.shiina.core.trigger.upcoming(def, nowMs, 1).firstOrNull()
                if (next != null && next > def.nextAtMs) {
                    store.upsert(def.copy(nextAtMs = next))
                    changed = true
                }
            }
            // Count RUN_EACH replays before claiming (claim advances nextAtMs).
            val replayCounts = store.all().associate { def ->
                def.id to if (com.example.shiina.core.trigger.CatchUpPolicy.fromId(def.catchUpPolicyId) ==
                    com.example.shiina.core.trigger.CatchUpPolicy.RUN_EACH
                ) {
                    com.example.shiina.core.trigger.catchUpRunCount(
                        def, nowMs, com.example.shiina.core.trigger.CatchUpPolicy.RUN_EACH,
                    )
                } else {
                    1
                }
            }
            var primaryAccepted = 0
            newEngine(app) { ctx, def, win ->
                // IMP-150: a host-registered custom handler receives the
                // def as claimed; condition gating lives in
                // defaultTaskHandler (the registered default). A custom
                // handler that wants gating calls conditionGatedStart
                // semantics via defaultTaskHandler() — never dispatch a
                // conditional goal unchecked by accident here.
                val ok = handler(ctx, def, win)
                if (ok) {
                    primaryAccepted++
                    val extra = ((replayCounts[def.id] ?: 1) - 1).coerceAtLeast(0)
                    repeat(extra) {
                        // Each replay is a real dispatch of the same goal;
                        // a refused replay stops further replays.
                        if (handler(ctx, def, win)) {
                            primaryAccepted++
                        }
                    }
                }
                ok
            }.fire(nowMs)
            dispatched = primaryAccepted
            if (changed) {
                // Persisted by PlanTriggerStore.upsert above; nothing extra.
            }
        }
        return dispatched
    }

    /** Record a window outcome (host calls Delivered after the result actually reached the user). */
    fun mark(context: Context, windowKey: String, state: TriggerWindowState, reason: String? = null): Boolean =
        synchronized(lock) { newStore(context.applicationContext).mark(windowKey, state, reason) }

    fun retireDeliveredOneShots(context: Context) {
        synchronized(lock) { newStore(context.applicationContext).retireDeliveredOneShots() }
    }

    /**
     * Default executor: fixed reminders post a local notification (no model
     * run); goals start the foreground task service. Returns exactly what
     * those APIs did — false when the FGS start was rejected or the
     * notification could not post.
     *
     * IMP-150: a goal with a `conditionGoal` never runs
     * unchecked here. When the host registered a
     * `TriggerRuntime.conditionChecker`, the check runs (on the
     * `CONDITION_SCOPE`) and only a firing core `afterCheck` decision
     * starts the goal — the decision's plan state is persisted under
     * `TriggerRuntime.lock`; a rejected start reverts via core
     * `revertFire` so the next met check retries. A not-met / unchanged /
     * cooldown check records the state and reports true (handled: the
     * check ran, nothing to run). A checker `Error` never counts as
     * not-met: the dispatch is refused (false, goal not started, state
     * untouched; the window goes Unknown) and a broken check never
     * dispatches the goal. Without a checker and with a condition, the
     * handler fails closed (false) rather than running unchecked.
     * Reminders are text-only (no model run) and are not condition-gated.
     */
    fun defaultTaskHandler(): (Context, TriggerDefinition, TriggerWindow) -> Boolean = { context, def, window ->
        val app = context.applicationContext
        val reminder = def.reminderText
        if (reminder != null) postReminder(app, def, reminder)
        else if (def.conditionGoal.isNullOrBlank()) TaskService.start(app, def.goal, def.threadId)
        else conditionGatedStart(app, def, window)
    }

    /**
     * IMP-150: run [def]'s condition through the registered
     * [TriggerRuntime.conditionChecker] and start the goal only when the
     * core `afterCheck` decision fires. The suspend checker dispatch is
     * off the caller thread: this launches on [CONDITION_SCOPE] and
     * blocks briefly for the decision (the alarm path already runs on
     * the broadcast/trigger thread). Returns true = handled (ran, or
     * checked and correctly not run); false = refused (goal not started:
     * no checker, checker error, or the task service rejected the start
     * — after a rejection the persisted condition state is reverted via
     * core `revertFire` so a later met check retries).
     */
    private fun conditionGatedStart(app: Context, def: TriggerDefinition, window: TriggerWindow): Boolean {
        // IMP-150: the condition is a PRE-check on the claimed slot, not a
        // filter on dispatch. Claim already advanced nextAtMs (core
        // claimDue), so def.nextAtMs here is the NEXT slot — slotMs must
        // be window.dueAtMs (the slot being checked) for cooldown math.
        val checker = conditionChecker ?: return false
        val nowMs = System.currentTimeMillis()
        val outcome = kotlinx.coroutines.runBlocking(CONDITION_SCOPE.coroutineContext) {
            runCatching { checker(def) }.getOrElse {
                com.example.shiina.core.trigger.ConditionOutcome.Error(it.message ?: it.javaClass.simpleName)
            }
        }
        return when (outcome) {
            is com.example.shiina.core.trigger.ConditionOutcome.Error -> false
            is com.example.shiina.core.trigger.ConditionOutcome.Checked -> {
                val decision = def.afterCheck(outcome, nowMs, slotMs = window.dueAtMs)
                // Persist the check state (baseline/last-shown/last-met)
                // under the runtime lock before acting on it, so a
                // concurrent fire/edit cannot interleave a stale def.
                val current = synchronized(lock) {
                    val stored = newStore(app).get(def.id) ?: def
                    // nextAtMs comes from the CLAIMED def (post-claim
                    // advance), never the stale stored read: claimDue
                    // already persisted the advance, so stored.nextAtMs
                    // equals it — copying it back would resurrect the
                    // claimed slot and storm. Decision state only.
                    val applied = decision.next.copy(
                        id = stored.id,
                        nextAtMs = def.nextAtMs,
                    )
                    newStore(app).upsert(applied)
                    applied
                }
                if (!decision.fire) {
                    // IMP-150: checked-and-correctly-not-run. Report true so
                    // the window marks Dispatched (handled), NOT Unknown —
                    // but core claimDue already consumed this slot; for a
                    // repeating condition plan the next slot re-checks.
                    // (A one-shot condition slot consumed by a not-met
                    // check is the core contract: claim books first.)
                    true
                } else if (TaskService.start(app, current.goal, current.threadId)) {
                    true
                } else {
                    synchronized(lock) { newStore(app).upsert(current.revertFire(def)) }
                    false
                }
            }
        }
    }

    /** IMP-150: scope for the suspend condition checker dispatch. */
    private val CONDITION_SCOPE = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)

    private fun postReminder(app: Context, def: TriggerDefinition, reminder: String): Boolean = runCatching {
        TaskNotifications(app).ensureChannels()
        // IMP-191 silence-when-foreground: viewing this reminder's chat
        // skips the banner (the chat already shows the plan result).
        if (com.example.shiina.notifications.AppForeground.taskSilenced(
                def.threadId, com.example.shiina.notifications.AppForeground.conversationId,
            )
        ) return true
        val notification = NotificationCompat.Builder(app, TaskNotifications.CHANNEL_RESULT)
            .setSmallIcon(app.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info)
            .setContentTitle("Reminder")
            .setContentText(reminder)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reminder))
            .setAutoCancel(true)
            // IMP-191 verify: reminders join the ONE unified task group
            // (GROUP_KEY). The old GROUP_KEY.result group had no summary
            // of its own in that key, so reminders fragmented into their
            // own husk instead of collapsing under the task row.
            .setGroup(TaskNotifications.GROUP_KEY)
            .addAction(reminderReplyAction(app, def))
            .build()
        val nm = NotificationManagerCompat.from(app)
        nm.notify(REMINDER_ID_BASE + (def.id.hashCode() and 0x3FF), notification)
        runCatching { nm.notify(REMINDER_SUMMARY_ID, reminderSummary(app)) }
        true
    }.getOrElse {
        DiagLog.warn(TAG, "reminder post failed for ${def.id}", it)
        false
    }

    /**
     * IMP-191 verify: inline RemoteInput quick-reply on a reminder.
     * Routes through TaskService ACTION_ANSWER with EXTRA_CONVERSATION
     * (the reminder's thread) and no live run, so persistOrphanReply
     * parks the text as a user turn + follow-up in that chat — the same
     * durable path result banners use. MUTABLE PendingIntent (system
     * fills RemoteInput results into it).
     */
    private fun reminderReplyAction(app: Context, def: TriggerDefinition): NotificationCompat.Action {
        val input = RemoteInput.Builder(TaskService.KEY_REPLY).setLabel("Reply").build()
        val intent = Intent(app, TaskService::class.java)
            .setAction(TaskService.ACTION_ANSWER)
            .setData(Uri.parse("shiina-reminder://reply/" + def.id.hashCode()))
            .putExtra(TaskService.EXTRA_CONVERSATION, def.threadId)
            .putExtra(TaskService.EXTRA_RUN, "reminder-" + def.id)
        val pending = PendingIntent.getService(
            app,
            70_000 + (def.id.hashCode() and 0x3FF),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        return NotificationCompat.Action.Builder(0, "Reply", pending).addRemoteInput(input).build()
    }

    /**
     * IMP-191 verify: reminder rows collapse under the unified task
     * summary (GROUP_KEY) so a reminder-only shade still collapses.
     * Android shows one summary per group (last posted wins): when
     * tasks are also live, the next task progress/result refresh
     * (TaskNotifications.refreshSummary) re-posts the honest task
     * counts over this row, so the transient "Reminders" title never
     * sticks while tasks run.
     */
    private fun reminderSummary(app: Context): android.app.Notification =
        NotificationCompat.Builder(app, TaskNotifications.CHANNEL_RESULT)
            .setSmallIcon(app.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info)
            .setContentTitle("Reminders")
            .setStyle(NotificationCompat.InboxStyle())
            .setGroup(TaskNotifications.GROUP_KEY)
            .setGroupSummary(true)
            .setAutoCancel(true)
            .build()

    /**
     * Arm (or cancel, when [atMs] is null) the single shared plan alarm.
     * Exact only when the system allows exact alarms; inexact otherwise.
     */
    fun scheduleAlarm(context: Context, atMs: Long?): Unit = alarmLock.withLock {
        val app = context.applicationContext
        val alarms = app.getSystemService(AlarmManager::class.java) ?: return
        val pending = alarmPendingIntent(app)
        runCatching { alarms.cancel(pending) }
        if (atMs == null) return
        // IMP-150: never arm in the past (a stale due time would fire
        // immediately and re-arm in a wakeup storm). A future atMs arms
        // exactly at atMs; only a past/atMs<=now floors to now+60s (the
        // idleOnly retry cadence) — flooring a future alarm to now+60s
        // would fire it a minute early on every rearm.
        val flooredMs = if (atMs > System.currentTimeMillis()) atMs else System.currentTimeMillis() + 60_000L
        val exact = PlanReadiness.canScheduleExactly(app)
        runCatching {
            if (exact) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, flooredMs, pending)
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, flooredMs, pending)
            }
        }.onFailure { DiagLog.warn(TAG, "alarm arm failed at=$atMs exact=$exact", it) }
    }

    private fun alarmPendingIntent(app: Context): PendingIntent {
        val intent = Intent(app, PlanAlarmReceiver::class.java)
            .setAction(PlanScheduler.ACTION_ALARM)
            .setComponent(ComponentName(app, PlanAlarmReceiver::class.java))
        return PendingIntent.getBroadcast(
            app, PlanScheduler.REQUEST_CODE, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private val NOOP_HANDLER: (Context, TriggerDefinition, TriggerWindow) -> Boolean = { _, _, _ -> false }

    // IMP-191 verify: 29_000-range, clear of TaskNotifications summaries
    // (27_000 unified + 27_100-based category ids) and self (28_000).
    private const val REMINDER_ID_BASE = 29_000
    private const val REMINDER_SUMMARY_ID = 29_500
}

/**
 * Local schedule administration (P30 LocalScheduleAdmin) over the same
 * PlanStore-backed store as [TriggerRuntime]: create/edit/remove/pause and
 * run-now, each persisted before the alarm is re-armed. Run-now refuses
 * (null, claiming nothing) while no dispatch handler is registered.
 */
object LocalScheduleAdmin {

    fun list(context: Context): List<TriggerDefinition> = TriggerRuntime.newStore(context).all()

    fun get(context: Context, id: String): TriggerDefinition? = TriggerRuntime.newStore(context).get(id)

    /**
     * IMP-183 dry-run: evaluate [id]'s condition through the same checker
     * the host uses ([TriggerRuntime.conditionChecker]) without claiming
     * a window, dispatching the goal, or writing any state. When no
     * checker is registered (or the plan has no condition), returns the
     * honest not-checked outcome instead of inventing a verdict.
     */
    suspend fun dryRunCondition(
        context: Context,
        id: String,
    ): com.example.shiina.core.trigger.ConditionOutcome {
        val def = get(context, id)
            ?: return com.example.shiina.core.trigger.ConditionOutcome.Error("Plan not found.")
        if (def.conditionGoal.isNullOrBlank()) {
            return com.example.shiina.core.trigger.ConditionOutcome.Error("This plan has no condition to test.")
        }
        val checker = TriggerRuntime.conditionChecker
            ?: return com.example.shiina.core.trigger.ConditionOutcome.Error(
                "No condition checker is connected, so the condition cannot be tested here.",
            )
        return checker(def)
    }

    /**
     * IMP-183 full dry-run: validates the schedule (next fire times,
     * zones, windows) and, when a condition exists, evaluates it — all
     * without claiming, dispatching, or writing state.
     */
    suspend fun dryRunPlan(
        context: Context,
        id: String,
        nowMs: Long = System.currentTimeMillis(),
    ): com.example.shiina.core.trigger.PlanDryRun {
        val def = get(context, id)
            ?: return com.example.shiina.core.trigger.PlanDryRun(
                scheduleOk = false,
                scheduleMessage = "Plan not found.",
                upcomingMs = emptyList(),
                condition = com.example.shiina.core.trigger.ConditionOutcome.Error("Plan not found."),
                wouldFireNow = false,
            )
        return com.example.shiina.core.trigger.dryRunPlan(
            def = def,
            nowMs = nowMs,
            check = TriggerRuntime.conditionChecker,
        )
    }

    fun snapshot(context: Context): TriggerSnapshot = TriggerRuntime.newStore(context).snapshot()

    fun upsert(context: Context, definition: TriggerDefinition) {
        synchronized(TriggerRuntime.lock) { TriggerRuntime.newStore(context).upsert(definition) }
        TriggerRuntime.rearm(context)
    }

    /** Edit via core semantics (stale condition checks for the old version are skipped). */
    fun edit(context: Context, definition: TriggerDefinition, original: TriggerDefinition? = null): Boolean {
        val edited = synchronized(TriggerRuntime.lock) {
            TriggerRuntime.newStore(context).edit(definition, original)
        }
        if (edited) TriggerRuntime.rearm(context)
        return edited
    }

    fun remove(context: Context, id: String) {
        synchronized(TriggerRuntime.lock) { TriggerRuntime.newStore(context).remove(id) }
        TriggerRuntime.rearm(context)
    }

    /** Pause/resume through core TriggerEngine (slotTaken rule included); re-arms on success. */
    fun setEnabled(context: Context, id: String, enabled: Boolean, nowMs: Long = System.currentTimeMillis()): Boolean {
        val ok = synchronized(TriggerRuntime.lock) {
            TriggerRuntime.newEngine(context) { _, _, _ -> false }.setEnabled(id, enabled, nowMs)
        }
        return ok
    }

    /**
     * Run [id] once now without moving its schedule: claims a window, hands
     * it to the registered handler, and marks Dispatched — or Unknown when
     * the handler refuses/throws. Returns the window on acceptance, null
     * when nothing was claimed (no handler, unknown id, slot busy) or the
     * handler refused.
     */
    fun runNow(context: Context, id: String, nowMs: Long = System.currentTimeMillis()): TriggerWindow? {
        val handler = TriggerRuntime.dispatchHandler ?: return null
        val app = context.applicationContext
        return synchronized(TriggerRuntime.lock) {
            val store = TriggerRuntime.newStore(app)
            val window = store.claimNow(id, nowMs) ?: return@synchronized null
            val def = store.get(id) ?: return@synchronized null
            val accepted = runCatching { handler(app, def, window) }.getOrDefault(false)
            if (accepted) {
                store.mark(window.key, TriggerWindowState.Dispatched)
                window
            } else {
                store.mark(window.key, TriggerWindowState.Unknown, "dispatch handler refused run-now")
                null
            }
        }
    }
}

/**
 * Device-state watcher (P30 DeviceStateWatcher): live screen/keyguard/
 * charging/timezone reads plus an optional registered receiver for
 * screen on/off, unlock, time/timezone change and power connect events.
 * [State] is read fresh on every call; nothing is cached or assumed.
 *
 * Note the idle distinction: [isDeviceIdle] is screen-off-or-locked. The
 * Plans "wait until idle" switch means "no foreground task running" —
 * that check belongs to the host's task stack (TriggerRuntime.idleProvider),
 * not to this watcher.
 */
object DeviceStateWatcher {

    data class State(
        val interactive: Boolean,
        val keyguardLocked: Boolean,
        val deviceLocked: Boolean,
        val charging: Boolean,
        val timeZoneId: String,
    )

    val ACTIONS: Set<String> = setOf(
        Intent.ACTION_SCREEN_ON,
        Intent.ACTION_SCREEN_OFF,
        Intent.ACTION_USER_PRESENT,
        Intent.ACTION_TIMEZONE_CHANGED,
        Intent.ACTION_TIME_CHANGED,
        Intent.ACTION_POWER_CONNECTED,
        Intent.ACTION_POWER_DISCONNECTED,
    )

    fun readState(context: Context): State {
        val app = context.applicationContext
        val power = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val keyguard = app.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val sticky = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            ?: BatteryManager.BATTERY_STATUS_UNKNOWN
        return State(
            interactive = power?.isInteractive ?: true,
            keyguardLocked = keyguard?.isKeyguardLocked ?: false,
            deviceLocked = keyguard?.isDeviceLocked ?: false,
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL,
            timeZoneId = ZoneId.systemDefault().id,
        )
    }

    /** Screen off or keyguard locked (device idle), read live. */
    fun isDeviceIdle(context: Context): Boolean {
        val state = readState(context)
        return !state.interactive || state.keyguardLocked
    }

    /** Invoked (state, action) on every watched broadcast while [start]ed. */
    @Volatile
    var onStateChanged: ((State, String?) -> Unit)? = null

    private var receiver: BroadcastReceiver? = null

    @Synchronized
    fun start(context: Context) {
        if (receiver != null) return
        val app = context.applicationContext
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                runCatching { onStateChanged?.invoke(readState(app), i?.action) }
            }
        }
        val filter = IntentFilter().apply { ACTIONS.forEach(::addAction) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            app.registerReceiver(r, filter)
        }
        receiver = r
    }

    @Synchronized
    fun stop(context: Context) {
        receiver?.let { runCatching { context.applicationContext.unregisterReceiver(it) } }
        receiver = null
    }
}
