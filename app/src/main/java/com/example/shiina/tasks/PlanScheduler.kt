package com.example.shiina.tasks

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Due-plan ledger (P185/P186): `filesDir/tasks/due.json`.
 *
 * Receivers append due plan ids here and return — they never execute a plan.
 * The host drains this file on app start / ChatLoopRunner wiring and decides
 * what "run" means (condition check, goal dispatch, catch-up-once, …).
 */
object DueLedger {
    const val DIR = "tasks"
    const val FILE = "due.json"

    private val lock = Any()

    fun file(context: Context): File = File(File(context.applicationContext.filesDir, DIR), FILE)

    data class DueEntry(val planId: String, val dueAtMs: Long, val recordedAtMs: Long, val source: String)

    @Synchronized
    fun load(context: Context): List<DueEntry> = synchronized(lock) { loadLocked(file(context)) }

    /** Append [planId] as due at [dueAtMs]. De-duplicates on (planId, dueAtMs). Never executes. */
    @Synchronized
    fun record(context: Context, planId: String, dueAtMs: Long, source: String, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val current = loadLocked(file(context)).toMutableList()
            if (current.any { it.planId == planId && it.dueAtMs == dueAtMs }) return
            current += DueEntry(planId, dueAtMs, nowMs, source)
            persistLocked(file(context), current)
        }
    }

    /** Host drains after handling: removes entries with these (planId,dueAtMs) pairs. */
    @Synchronized
    fun clear(context: Context, entries: List<DueEntry>) {
        synchronized(lock) {
            val keys = entries.map { it.planId to it.dueAtMs }.toSet()
            val kept = loadLocked(file(context)).filterNot { (it.planId to it.dueAtMs) in keys }
            persistLocked(file(context), kept)
        }
    }

    @Synchronized
    fun clearAll(context: Context) = synchronized(lock) { persistLocked(file(context), emptyList()) }

    private fun loadLocked(target: File): List<DueEntry> = runCatching {
        if (!target.isFile) return emptyList()
        val arr = JSONObject(target.readText()).optJSONArray("due") ?: return emptyList()
        val out = ArrayList<DueEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("planId")
            if (id.isBlank()) continue
            out += DueEntry(id, o.optLong("dueAtMs", 0L), o.optLong("recordedAtMs", 0L), o.optString("source"))
        }
        out
    }.getOrDefault(emptyList())

    private fun persistLocked(target: File, entries: List<DueEntry>) {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(
                JSONObject()
                    .put("planId", e.planId)
                    .put("dueAtMs", e.dueAtMs)
                    .put("recordedAtMs", e.recordedAtMs)
                    .put("source", e.source),
            )
        }
        val text = JSONObject().put("due", arr).toString()
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.writeText(text)
            tmp.delete()
        }
    }
}

/** Honest exact-alarm state for the readiness row (P185). */
data class ExactAlarmState(val exact: Boolean, val supported: Boolean)

/**
 * Readiness rows for the Plans header (P185): exact alarms, battery
 * exemption, screen-off/locked. Battery state comes from the settings-side
 * [com.example.shiina.settings.DeviceAccess] (read-only here); screen state
 * is a plain PowerManager/Keyguard read. Every row carries the Settings
 * intent that fixes it. Nothing here fakes readiness.
 */
data class PlanReadinessRow(
    val id: String,
    val label: String,
    val good: Boolean,
    val detail: String,
    val intent: Intent? = null,
)

object PlanReadiness {
    fun canScheduleExactly(context: Context): Boolean =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) true
        else context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() ?: false

    fun exactAlarmState(context: Context): ExactAlarmState = ExactAlarmState(
        exact = canScheduleExactly(context),
        supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
    )

    /** The system's "Alarms and reminders" permission page (API 31+); below that there is nothing to grant. */
    fun exactAlarmSettingsIntent(context: Context): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
        } else null

    fun rows(context: Context): List<PlanReadinessRow> {
        val exact = canScheduleExactly(context)
        val batteryOk = com.example.shiina.settings.DeviceAccess.ignoringBatteryOptimizations(context)
        val interactive = runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            pm?.isInteractive ?: true
        }.getOrDefault(true)
        val keyguardLocked = runCatching {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
            km?.isKeyguardLocked ?: false
        }.getOrDefault(false)
        return listOf(
            PlanReadinessRow(
                id = "exact_alarms",
                label = "Exact alarms",
                good = exact,
                detail = if (exact) "Plans can run on time" else "Alarms may be late — allow exact alarms for Shiina",
                intent = exactAlarmSettingsIntent(context),
            ),
            PlanReadinessRow(
                id = "battery",
                label = "Unrestricted battery",
                good = batteryOk,
                detail = if (batteryOk) "Background runs are not throttled" else "Screen-off runs may be delayed",
                intent = com.example.shiina.settings.DeviceAccess.batteryOptimizationSettingsIntent(context),
            ),
            PlanReadinessRow(
                id = "screen",
                label = "Screen off / locked",
                good = true,
                detail = when {
                    !interactive -> "Screen is off — plans are recorded as due and run on catch-up"
                    keyguardLocked -> "Device is locked — plans are recorded as due"
                    else -> "Screen on and unlocked"
                },
                intent = null,
            ),
            PlanReadinessRow(
                id = "notifications",
                label = "Notifications",
                good = com.example.shiina.settings.DeviceAccess.notificationsGranted(context),
                detail = if (com.example.shiina.settings.DeviceAccess.notificationsGranted(context)) {
                    "Finished/failed runs can notify you"
                } else "Run results will not appear as notifications",
                intent = com.example.shiina.settings.DeviceAccess.notificationsSettingsIntent(context),
            ),
        )
    }
}

/**
 * Alarm scheduling (P185): a single next-due alarm (earliest enabled plan),
 * exact only when [AlarmManager.canScheduleExactAlarms] allows it, inexact
 * (`setAndAllowWhileIdle`) otherwise. State is reported honestly via
 * [PlanReadiness] — scheduling never claims exactness it does not have.
 *
 * The receivers are declared in AndroidManifest.xml. Callers call [rearm]
 * after any plan create/edit/pause/delete and on app start; the P30
 * keepalive TriggerRuntime shares this same PendingIntent (single alarm).
 */
object PlanScheduler {
    const val ACTION_ALARM = "com.example.shiina.tasks.PLAN_ALARM"
    const val ACTION_DIGEST = "com.example.shiina.tasks.DIGEST_ALARM"
    const val ACTION_BOOT = "com.example.shiina.tasks.PLAN_BOOT"
    // internal (not private): keepalive/TriggerRuntime arms/cancels the same
    // PendingIntent so the two schedulers can never double-arm the receiver.
    internal const val REQUEST_CODE = 87188
    internal const val DIGEST_REQUEST_CODE = 87189

    /** IMP-150: one lock for every plan-alarm arm/cancel. A ReentrantLock:
     *  TriggerRuntime fires and re-arms while holding its own lock, and
     *  PlanScheduler.rearm is called from inside that hold (boot-time
     *  recordDue advances SKIP_MISSED via LocalScheduleAdmin, which
     *  re-arms) — a plain synchronized would deadlock there. */
    internal val alarmLock = ReentrantLock()

    /**
     * IMP-194: arm the next digest slot (morning/evening) on its own
     * PendingIntent so it never displaces the plan alarm. Inexact when
     * exact alarms are unavailable (honest via PlanReadiness). Returns armed ms.
     */
    fun rearmDigest(context: Context, nowMs: Long = System.currentTimeMillis()): Long? {
        val app = context.applicationContext
        val prefs = com.example.shiina.notifications.DigestPrefs(app)
        if (!prefs.enabled) { cancelDigest(app); return null }
        val nextAt = com.example.shiina.notifications.ProactiveDigest.nextSlotMs(nowMs, prefs.morning, prefs.evening) ?: return null
        val intent = Intent(app, DigestAlarmReceiver::class.java).setAction(ACTION_DIGEST)
            .setComponent(ComponentName(app, DigestAlarmReceiver::class.java))
        val pending = PendingIntent.getBroadcast(app, DIGEST_REQUEST_CODE, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val alarms = app.getSystemService(AlarmManager::class.java) ?: return null
        runCatching { alarms.cancel(pending) }
        return runCatching {
            if (PlanReadiness.canScheduleExactly(app)) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAt, pending)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAt, pending)
            nextAt
        }.getOrNull()
    }

    fun cancelDigest(context: Context) {
        val app = context.applicationContext
        val intent = Intent(app, DigestAlarmReceiver::class.java).setAction(ACTION_DIGEST)
            .setComponent(ComponentName(app, DigestAlarmReceiver::class.java))
        val pending = PendingIntent.getBroadcast(app, DIGEST_REQUEST_CODE, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        runCatching { app.getSystemService(AlarmManager::class.java)?.cancel(pending) }
    }

    /** Arm (or cancel, when nothing is enabled) the single earliest-due alarm. Returns the armed time or null.
     *
     *  IMP-150: serialized on [alarmLock] (reentrant — TriggerRuntime may
     *  call this while holding its own lock). The cancel-then-arm pair is
     *  atomic under it, so a stale arm can never overwrite a newer one
     *  with an earlier/past time (the 0ms storm). */
    fun rearm(context: Context, nowMs: Long = System.currentTimeMillis()): Long? =
        alarmLock.withLock { rearmLocked(context, nowMs) }

    private fun rearmLocked(context: Context, nowMs: Long): Long? {
        val plans = PlanStore.loadPlans(context.applicationContext)
        // IMP-150: never arm in the past — a stale nextRunMs must not
        // fire immediately and re-arm in a 0ms wakeup storm. Floor at
        // now + 1 minute; the receiver advances due plans before re-arming.
        val nextAt = plans.filter { it.isEnabled }
            .minOfOrNull { it.definition.executionAtOrAfter(maxOf(it.nextRunMs, nowMs + 60_000L)) }
        val intent = alarmIntent(context)
        val pending = PendingIntent.getBroadcast(
            context.applicationContext, REQUEST_CODE, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val alarms = context.applicationContext.getSystemService(AlarmManager::class.java) ?: return null
        runCatching { alarms.cancel(pending) }
        if (nextAt == null) return null
        val exact = PlanReadiness.canScheduleExactly(context)
        val armed = runCatching {
            if (exact) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAt, pending)
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAt, pending)
            }
            nextAt
        }.getOrNull()
        return armed
    }

    fun cancel(context: Context) = alarmLock.withLock {
        val pending = PendingIntent.getBroadcast(
            context.applicationContext, REQUEST_CODE, alarmIntent(context),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        runCatching {
            context.applicationContext.getSystemService(AlarmManager::class.java)?.cancel(pending)
        }
    }

    private fun alarmIntent(context: Context): Intent =
        Intent(context.applicationContext, PlanAlarmReceiver::class.java)
            .setAction(ACTION_ALARM)
            .setComponent(ComponentName(context.applicationContext, PlanAlarmReceiver::class.java))

    /** Record every enabled plan due at/before [nowMs] into the due ledger. Returns the ids recorded.
     *
     * IMP-183 catch-up policy: plans whose policy is SKIP_MISSED are
     * advanced past their overdue slots instead of entering the ledger,
     * so a skipped run never appears as missed work. CATCH_UP_ONCE
     * enters the ledger once, at the stored slot. RUN_EACH enters once
     * per missed slot (each at its real slot time, capped at 24) so a
     * host drain that simply runs every ledger entry replays each
     * missed run honestly.
     */
    fun recordDue(context: Context, nowMs: Long = System.currentTimeMillis(), source: String = "alarm"): List<String> {
        val app = context.applicationContext
        val due = PlanStore.loadPlans(app).filter { it.isEnabled && it.nextRunMs <= nowMs }
        val recorded = mutableListOf<String>()
        due.forEach { plan ->
            val policy = com.example.shiina.core.trigger.CatchUpPolicy.fromId(plan.definition.catchUpPolicyId)
            if (policy == com.example.shiina.core.trigger.CatchUpPolicy.SKIP_MISSED) {
                // Advance to the next future slot and persist; nothing to catch up.
                // IMP-183: repeating plans advance, one-shots disable (no
                // future slot to advance to — never run them late).
                runCatching {
                    val advanced = com.example.shiina.core.trigger.skipMissedAdvance(plan.definition, nowMs)
                    if (advanced != null) {
                        com.example.shiina.keepalive.LocalScheduleAdmin.upsert(app, advanced)
                    }
                }
            } else if (policy == com.example.shiina.core.trigger.CatchUpPolicy.RUN_EACH) {
                val slots = com.example.shiina.core.trigger.missedSlotTimes(plan.definition, nowMs)
                slots.forEach { slotMs ->
                    DueLedger.record(app, plan.id, slotMs, source, nowMs)
                }
                if (slots.isNotEmpty()) recorded += plan.id
            } else {
                DueLedger.record(app, plan.id, plan.nextRunMs, source, nowMs)
                recorded += plan.id
            }
        }
        return recorded
    }
}

/**
 * Alarm receiver: lets the P30 trigger runtime claim + dispatch due
 * windows (TriggerRuntime.fire is a no-op claiming nothing when no handler
 * is registered), then records any still-due plan ids into
 * `tasks/due.json` (the legacy host-drain ledger) off the broadcast thread.
 *
 * IMP-150: this receiver must NOT re-arm via [PlanScheduler.rearm] after
 * `TriggerRuntime.fire` — both arm the same shared alarm (same
 * PendingIntent), so the second arm overwrote TriggerRuntime's floored
 * retry (a 60s idleOnly re-check became a past-due duplicate that fired
 * again immediately, looping). TriggerRuntime owns all arming (its
 * floor + re-arm inside `fire`/`rearm` survive); the only arming left
 * here is the legacy fallback when no dispatch handler is registered
 * at all (fire() claimed nothing), so the due ledger still progresses.
 *
 * Manifest: `.tasks.PlanAlarmReceiver` is declared in AndroidManifest.xml
 * with the PLAN_ALARM action; SCHEDULE_EXACT_ALARM / RECEIVE_BOOT_COMPLETED
 * are declared there too.
 */
class PlanAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context?.applicationContext ?: return
        if (intent?.action != null && intent.action != PlanScheduler.ACTION_ALARM) return
        // IMP-150: TriggerRuntime owns ALL plan-alarm arming. fire() claims,
        // dispatches (incl. conditionGatedStart) and re-arms floored inside
        // its own lock; this receiver must not re-arm via PlanScheduler.rearm
        // afterwards — same PendingIntent, second arm overwrote the floored
        // retry with a past-due time (0ms wakeup storm). With no handler
        // registered fire() claims and arms nothing (returns before any
        // store read), so the legacy fallback below arms PlanScheduler
        // (floored) under alarmLock and records the due ledger. fire() can
        // block on the suspend condition checker / FGS start, so it runs
        // on goAsync (same pattern as AutoBackupReceiver) instead of the
        // broadcast thread.
        val pending = goAsync()
        Thread {
            try {
                val fired = runCatching { com.example.shiina.keepalive.TriggerRuntime.fire(ctx) }.getOrDefault(0)
                runCatching { PlanScheduler.recordDue(ctx, source = "alarm") }
                if (com.example.shiina.keepalive.TriggerRuntime.dispatchHandler == null) {
                    // No handler: fire() claimed/armed nothing. Legacy path.
                    runCatching { PlanScheduler.rearm(ctx) }
                } else if (fired == 0) {
                    // Handler present but nothing dispatched (idleOnly busy,
                    // condition not met, slot booked, or all due refused):
                    // fire() re-armed floored. Force a fresh runtime arm so
                    // the retry is >=60s out even if the pre-fire arm was
                    // already due; never arm past-due here.
                    runCatching { com.example.shiina.keepalive.TriggerRuntime.rearm(ctx) }
                }
            } catch (_: Throwable) {
                // Never crash a broadcast; next alarm/app start re-arms.
            } finally {
                pending.finish()
            }
        }.start()
    }
}

/**
 * IMP-194 digest alarm: when a slot is due, posts exactly one grouped card
 * (honest empty card when nothing is queued) via NoticeTalks, then re-arms.
 * The slot is claimed BEFORE posting ([DigestPrefs.tryClaimSlot], shared
 * lock) so this receiver, the runtime catch-up and a manual deliver can
 * never post the same slot twice; the claim also opens the next slot's
 * since-last window. Live runtime present: its inbox snapshot,
 * low-priority only (flagged hint keys excluded). Cold start (no runtime
 * in this process): the listener's recorded snapshot through the persisted
 * rules AND the read-apps whitelist (the same gate ingest applies), so a
 * due slot never cards apps the user did not choose to read, and never
 * silently marks the day done with nothing posted. A receiver never writes
 * to the conversation store under alarm pressure beyond that one post.
 */
class DigestAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context?.applicationContext ?: return
        // goAsync: the claim, PackageManager labels (cold path only) and
        // the synchronous NoticeTalks disk post must not run on the
        // broadcast thread — the plan receiver already does this. The
        // pending result keeps the process alive until the post lands.
        val pending = goAsync()
        Thread {
            try {
                onDigestDue(ctx)
            } catch (_: Throwable) {
                // Never crash a broadcast; the slot stays claimed (honest
                // exactly-once) and the next slot fires on time.
            } finally {
                pending.finish()
            }
        }.start()
    }

    private fun onDigestDue(ctx: Context) {
        runCatching { PlanScheduler.rearmDigest(ctx) }
        runCatching {
            val prefs = com.example.shiina.notifications.DigestPrefs(ctx)
            if (!prefs.enabled) return@runCatching
            val now = System.currentTimeMillis()
            val slot = com.example.shiina.notifications.ProactiveDigest.dueSlot(
                now, prefs.morning, prefs.evening, prefs.lastMorningDay, prefs.lastEveningDay,
            ) ?: return@runCatching
            val day = java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toEpochDay()
            // Window opens at the PREVIOUS delivery; read it before the
            // claim rewrites the mark to now.
            val sinceMs = prefs.lastDeliveredMs
            // Claim first (exactly once): the stamp lands before the post,
            // so a crash mid-post can lose one card but never duplicate it.
            if (!prefs.tryClaimSlot(slot, day, now)) return@runCatching
            // Cold start: the in-memory inbox is empty because the listener
            // service never ran in this process. Fall back to the recorded
            // snapshot (the same source the settings page reads), mapped to
            // core records, so a due slot still delivers an honest card
            // instead of silently marking the day done with nothing posted.
            // Live runtime present: use its inbox (admitted + shaped) and
            // drop flagged keys from the hint board (low-priority only).
            // Both paths are windowed to what arrived since the last card.
            val runtime = com.example.shiina.notifications.ProactiveRuntime.current()
            val appLabel: (String) -> String = { pkg ->
                runCatching {
                    val pm = ctx.packageManager
                    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                }.getOrDefault(pkg)
            }
            val records: List<com.example.shiina.core.proactive.NoticeRecord> = if (runtime != null) {
                val flagged = runtime.hints.value.list.filter { !it.seen }.map { it.key }.toSet()
                com.example.shiina.notifications.ProactiveDigest.since(
                    com.example.shiina.notifications.ProactiveDigest.lowPriority(
                        runtime.inbox.snapshot().records, flagged,
                    ),
                    sinceMs,
                )
            } else {
                val recorded = if (com.example.shiina.a11y.ShiinaNotificationListener.isEnabled()) {
                    com.example.shiina.a11y.ShiinaNotificationListener.snapshot()
                } else emptyList()
                val rules = com.example.shiina.notifications.NotificationRulesStore.load(ctx)
                // Same read-apps gate ingest applies (BlockedApps +
                // AppAccessStore blocked set, exactly as the runtime reads
                // it): the cold path must not card apps outside the
                // whitelist just because the listener recorded them.
                val allowed = com.example.shiina.notifications.NoticeAllowStore(
                    com.example.shiina.notifications.NoticeAllowStore.fileIn(ctx.filesDir),
                ).current()
                val blocked = runCatching {
                    com.example.shiina.settings.AppAccessStore.state(ctx).blocked
                }.getOrDefault(emptySet())
                // Same dedup + sanitize the live ingest path applies
                // (NoticeFilter.sanitize in admit; dedupByKey here):
                // raw listener text never reaches the card unsanitized.
                com.example.shiina.notifications.NotificationReadModel.dedupByKey(recorded)
                    .filter { com.example.shiina.notifications.NotificationReadModel.passes(it, rules, now) }
                    .filter { com.example.shiina.notifications.BlockedApps.readable(it.packageName, allowed, blocked) }
                    .map { com.example.shiina.notifications.NotificationReadModel.toCoreRecord(it) }
                    .let { com.example.shiina.notifications.ProactiveDigest.sanitized(it) }
                    .let { com.example.shiina.notifications.ProactiveDigest.since(it, sinceMs) }
            }
            val text = com.example.shiina.notifications.ProactiveDigest.compose(slot, records, appLabel)
                ?: com.example.shiina.notifications.ProactiveDigest.emptyCard(slot)
            com.example.shiina.notifications.NoticeTalks(ctx).post(text, slot.label, now)
        }
    }
}

/**
 * Boot/timezone/package receiver: re-arms alarms (both schedulers share one
 * PendingIntent) and records any plan that came due while the device was
 * off (catch-up input for the host, P186). Execution, when the host has
 * registered a TriggerRuntime dispatch handler, happens on the next alarm
 * fire — this receiver itself only re-arms.
 *
 * Manifest (declared in AndroidManifest.xml):
 * ```xml
 * <receiver android:name=".tasks.PlanBootReceiver" android:exported="true">
 *   <intent-filter>
 *     <action android:name="android.intent.action.BOOT_COMPLETED"/>
 *     <action android:name="android.intent.action.MY_PACKAGE_REPLACED"/>
 *     <action android:name="android.intent.action.TIME_SET"/>
 *     <action android:name="android.intent.action.TIMEZONE_CHANGED"/>
 *   </intent-filter>
 * </receiver>
 * ```
 */
class PlanBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context?.applicationContext ?: return
        val action = intent?.action.orEmpty()
        if (action.isNotEmpty() && action !in BOOT_ACTIONS) return
        // IMP-150: on timezone change, the old zone travels in the intent's
        // "time-zone" extra; move zone-following plan times into the new
        // zone before arming (a bare re-arm keeps old-zone times). Fallback:
        // when the extra is missing/blank, systemDefault() IS the new zone
        // only after the change, so a missing extra can only mean the old
        // zone is unknown — rezone() then no-ops (honest), and the single
        // runtime arm below still floors. Never invent a from-zone.
        if (action == Intent.ACTION_TIMEZONE_CHANGED) {
            runCatching {
                com.example.shiina.keepalive.TriggerRuntime.rezone(ctx, intent?.getStringExtra("time-zone"))
            }
        }
        // IMP-150: TriggerRuntime owns the shared plan alarm (floored).
        // Arm exactly once, after any rezone. recordDue only appends to
        // the due ledger (file I/O + SKIP_MISSED advances via
        // LocalScheduleAdmin, which itself re-arms under the runtime lock)
        // — run it on goAsync so a slow write cannot ANR the boot
        // broadcast, and never arm via PlanScheduler here (overwrote the
        // runtime arm with a past-due time = storm).
        runCatching { com.example.shiina.keepalive.TriggerRuntime.rearm(ctx) }
        runCatching { PlanScheduler.rearmDigest(ctx) }
        val pending = goAsync()
        Thread {
            try {
                runCatching { PlanScheduler.recordDue(ctx, source = "boot") }
            } catch (_: Throwable) {
                // Never crash a broadcast; host drains on next start.
            } finally {
                pending.finish()
            }
        }.start()
    }

    companion object {
        val BOOT_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
        )
    }
}
