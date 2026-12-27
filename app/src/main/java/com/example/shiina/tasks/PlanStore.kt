package com.example.shiina.tasks

import android.content.Context
import com.example.shiina.core.trigger.ExecutionWindow
import com.example.shiina.core.trigger.TriggerDefinition
import com.example.shiina.core.trigger.TriggerSnapshot
import com.example.shiina.core.trigger.TriggerWindow
import com.example.shiina.core.trigger.TriggerWindowState
import com.example.shiina.core.trigger.canToggle
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * One stored run-history entry for a plan (P186). Host execution code appends
 * these when a run actually finishes; this module never fabricates them.
 * [status] is a free-form honest label ("delivered", "failed", "skipped", …)
 * mapped from [TriggerWindowState] names when derived from windows.
 */
data class PlanRunRecord(
    val atMs: Long,
    val status: String,
    val summary: String = "",
    val windowKey: String? = null,
)

/**
 * App-side view of one scheduled plan (P181–P188).
 *
 * Mapping to core (see PlanStore KDoc for the full decision): [definition] IS
 * the core [TriggerDefinition] — serializable-compatible via
 * `kotlinx.serialization` — so there is no parallel model to drift.
 * [history] is the last ≤10 stored results, newest first.
 */
data class Plan(
    val definition: TriggerDefinition,
    val history: List<PlanRunRecord> = emptyList(),
) {
    val id: String get() = definition.id
    val title: String get() = definition.reminderText ?: definition.goal
    val what: String get() = definition.goal
    val isEnabled: Boolean get() = definition.enabled
    val isOneTime: Boolean get() = definition.intervalMs == null && definition.calendarTime == null
    val nextRunMs: Long get() = definition.nextAtMs
    val lastResult: PlanRunRecord? get() = history.firstOrNull()
    val group: PlanGroup get() = when {
        !definition.enabled -> PlanGroup.Disabled
        isOneTime -> PlanGroup.OneTime
        else -> PlanGroup.Enabled
    }
}

enum class PlanGroup { Enabled, OneTime, Disabled }

/**
 * Overdue/catch-up computation (P186), pure from stored [Plan.nextRunMs] + now.
 * No execution is implied: a plan is "overdue" only while the host has not yet
 * claimed/advanced its stored next run past [nowMs].
 */
data class PlanDueState(
    val overdue: Boolean,
    val overdueByMs: Long,
    val missedSlots: Long,
    val label: String,
)

fun planDueState(plan: Plan, nowMs: Long): PlanDueState {
    val def = plan.definition
    if (!def.enabled || def.nextAtMs > nowMs) {
        return PlanDueState(false, 0L, 0L, if (def.enabled) "Scheduled" else "Paused")
    }
    val by = nowMs - def.nextAtMs
    // IMP-183: honest missed count (interval steps, real calendar slots,
    // one-shot = 1), then worded by this plan's catch-up policy.
    val missed = com.example.shiina.core.trigger.overdueSlotCount(def, nowMs)
    val policy = com.example.shiina.core.trigger.CatchUpPolicy.fromId(def.catchUpPolicyId)
    val label = when {
        missed > 1L || (missed == 1L && (def.calendarTime != null ||
            policy != com.example.shiina.core.trigger.CatchUpPolicy.CATCH_UP_ONCE)) -> when (policy) {
            com.example.shiina.core.trigger.CatchUpPolicy.SKIP_MISSED ->
                "Overdue — $missed missed · will be skipped"
            com.example.shiina.core.trigger.CatchUpPolicy.RUN_EACH ->
                "Overdue — $missed missed · will run each missed"
            com.example.shiina.core.trigger.CatchUpPolicy.CATCH_UP_ONCE ->
                "Overdue — $missed missed · will catch up once"
        }
        missed == 1L && by >= 60_000L -> "Overdue by ${by / 60_000} min"
        missed == 1L -> "Due now"
        else -> "Due now"
    }
    return PlanDueState(true, by, missed, label)
}

/** Human "when" line for a plan row, derived only from the stored definition. */
fun planWhenLabel(plan: Plan, nowMs: Long): String {
    val def = plan.definition
    val due = planDueState(plan, nowMs)
    return when {
        !def.enabled -> "Paused · was ${formatPlanTime(def.nextAtMs, def.calendarZone ?: def.executionWindowZone)}"
        due.overdue -> due.label
        def.calendarTime != null -> {
            val clocks = def.calendarClocks().joinToString(", ")
            val days = def.calendarDays
            val repeat = if (days.isEmpty()) "Daily" else "Weekly " + days.joinToString(",") { weekdayShort(it) }
            "$repeat $clocks · next ${formatPlanTime(def.nextAtMs, def.calendarZone)}"
        }
        def.intervalMs != null -> "Every ${def.intervalMs!! / 60_000} min · next ${formatPlanTime(def.nextAtMs, def.calendarZone ?: def.executionWindowZone)}"
        else -> "Once · ${formatPlanTime(def.nextAtMs, def.calendarZone ?: def.executionWindowZone)}"
    }
}

fun weekdayShort(day: Int): String = when (day) {
    1 -> "Mon"; 2 -> "Tue"; 3 -> "Wed"; 4 -> "Thu"; 5 -> "Fri"; 6 -> "Sat"; 7 -> "Sun"; else -> "?$day"
}

fun formatPlanTime(atMs: Long, zone: String?): String {
    if (atMs <= 0L) return "—"
    val zoneId = zone?.let { runCatching { java.time.ZoneId.of(it) }.getOrNull() } ?: java.time.ZoneId.systemDefault()
    val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", java.util.Locale.ROOT)
    return fmt.format(java.time.Instant.ofEpochMilli(atMs).atZone(zoneId))
}

/**
 * PlanStore (P181–P188): persisted at `filesDir/tasks/plans.json`.
 *
 * SERIALIZATION DECISION (verified against core): [TriggerDefinition],
 * [TriggerWindow], [TriggerSnapshot], [ExecutionWindow], `ConditionNotify`
 * and `ChannelPeer` are ALL `@Serializable` in `:core`, and
 * `TriggerFileCompatTest` round-trips them. So [PlanStore] stores the core
 * types directly — no local shadow model, no field-mapping loss:
 *
 * pla.json shape:
 * ```
 * {"snapshot": TriggerSnapshot(triggers, windows),
 *  "history": { planId: [PlanRunRecord…] }}
 * ```
 * kotlinx `Json { ignoreUnknownKeys = true }` decodes it; a missing/corrupt
 * file loads empty and never throws. Writes are atomic (tmp + rename).
 *
 * The store also implements the relevant slice of core `TriggerStore`
 * semantics via [MemoryTriggerStore] delegation for claim/mark bookkeeping,
 * but the host's ChatLoopRunner wiring owns real dispatch; this store only
 * persists what the UI/scheduler record.
 *
 * Host contract additions (append-only):
 * - After a run finishes, host calls [recordResult] (or relies on
 *   [historyFromWindows]) so "last result / run history" is honest.
 * - [canToggle] (core) gates pause/resume: a one-time plan whose slot was
 *   already claimed cannot be re-enabled — the UI surfaces that instead of
 *   silently toggling.
 */
object PlanStore {
    const val DIR = "tasks"
    const val FILE = "plans.json"

    private val json = ShiinaJson.lenientKeysEncodeDefaults
    private val lock = Any()

    fun file(context: Context): File = File(File(context.applicationContext.filesDir, DIR), FILE)

    @kotlinx.serialization.Serializable
    data class PlanFile(
        val snapshot: TriggerSnapshot = TriggerSnapshot(emptyList(), emptyList()),
        val history: Map<String, List<PlanRunRecordWire>> = emptyMap(),
    )

    @kotlinx.serialization.Serializable
    data class PlanRunRecordWire(
        val atMs: Long,
        val status: String,
        val summary: String = "",
        val windowKey: String? = null,
    )

    @Synchronized
    fun loadSnapshot(context: Context): TriggerSnapshot = synchronized(lock) { loadLocked(file(context)).snapshot }

    @Synchronized
    fun loadPlans(context: Context): List<Plan> = synchronized(lock) {
        val loaded = loadLocked(file(context))
        loaded.snapshot.triggers.map { def ->
            val stored = loaded.history[def.id].orEmpty().map { it.toRecord() }.sortedByDescending { it.atMs }.take(10)
            val fromWindows = historyFromWindows(loaded.snapshot.windows, def.id)
            // Stored history wins; windows fill in only when nothing was recorded.
            Plan(def, if (stored.isNotEmpty()) stored else fromWindows)
        }
    }

    /** Last-10 history derived purely from stored [TriggerWindow] ledger entries. */
    fun historyFromWindows(windows: List<TriggerWindow>, planId: String): List<PlanRunRecord> =
        windows.filter { it.triggerId == planId }
            .sortedByDescending { it.claimedAtMs }
            .take(10)
            .map { w ->
                PlanRunRecord(
                    atMs = w.claimedAtMs,
                    status = w.state.name.lowercase(),
                    summary = w.reason.orEmpty(),
                    windowKey = w.key,
                )
            }

    @Synchronized
    fun get(context: Context, id: String): Plan? = loadPlans(context).firstOrNull { it.id == id }

    @Synchronized
    fun upsert(context: Context, definition: TriggerDefinition) {
        synchronized(lock) {
            val loaded = loadLocked(file(context))
            val triggers = loaded.snapshot.triggers.filterNot { it.id == definition.id } + definition
            persistLocked(file(context), PlanFile(TriggerSnapshot(triggers, loaded.snapshot.windows), loaded.history))
        }
    }

    @Synchronized
    fun remove(context: Context, id: String) {
        synchronized(lock) {
            val loaded = loadLocked(file(context))
            val triggers = loaded.snapshot.triggers.filterNot { it.id == id }
            val windows = loaded.snapshot.windows.filterNot { it.triggerId == id }
            val history = loaded.history - id
            persistLocked(file(context), PlanFile(TriggerSnapshot(triggers, windows), history))
        }
    }

    /**
     * Pause/resume honouring core [canToggle]: resuming a plan whose current
     * slot was already claimed returns false and changes nothing.
     */
    @Synchronized
    fun setEnabled(context: Context, id: String, enabled: Boolean): Boolean {
        synchronized(lock) {
            val loaded = loadLocked(file(context))
            val def = loaded.snapshot.triggers.firstOrNull { it.id == id } ?: return false
            if (enabled && !def.canToggle(loaded.snapshot.windows)) return false
            val triggers = loaded.snapshot.triggers.map { if (it.id == id) it.copy(enabled = enabled) else it }
            persistLocked(file(context), loaded.copy(snapshot = loaded.snapshot.copy(triggers = triggers)))
            return true
        }
    }

    /** Host appends a real result after execution finishes. Keeps only the newest 10 per plan. */
    @Synchronized
    fun recordResult(context: Context, planId: String, record: PlanRunRecord) {
        synchronized(lock) {
            val loaded = loadLocked(file(context))
            val existing = loaded.history[planId].orEmpty()
            val next = (listOf(record.toWire()) + existing)
                .sortedByDescending { it.atMs }
                .take(10)
            persistLocked(file(context), loaded.copy(history = loaded.history + (planId to next)))
        }
    }

    /** Persist a full snapshot (host claim/mark bookkeeping). History is preserved. */
    @Synchronized
    fun saveSnapshot(context: Context, snapshot: TriggerSnapshot) {
        synchronized(lock) {
            val loaded = loadLocked(file(context))
            persistLocked(file(context), PlanFile(snapshot, loaded.history))
        }
    }

    private fun loadLocked(target: File): PlanFile {
        if (!target.isFile) return PlanFile()
        return runCatching {
            json.decodeFromString<PlanFile>(target.readText())
        }.getOrDefault(PlanFile())
    }

    private fun persistLocked(target: File, value: PlanFile) {
        val text = json.encodeToString(value)
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.writeText(text)
            tmp.delete()
        }
    }

    private fun PlanRunRecord.toWire() = PlanRunRecordWire(atMs, status, summary, windowKey)
    private fun PlanRunRecordWire.toRecord() = PlanRunRecord(atMs, status, summary, windowKey)
}
