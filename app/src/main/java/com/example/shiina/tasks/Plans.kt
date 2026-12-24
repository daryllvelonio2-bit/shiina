package com.example.shiina.tasks

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.core.trigger.CatchUpPolicy
import com.example.shiina.core.trigger.ConditionNotify
import com.example.shiina.core.trigger.ConditionOutcome
import com.example.shiina.core.trigger.PlanDraft
import com.example.shiina.core.trigger.planFireLabel
import com.example.shiina.core.trigger.plansTimeline
import com.example.shiina.core.trigger.PlanExecutionWindow
import com.example.shiina.core.trigger.PlanRepeat
import com.example.shiina.core.trigger.PlanValidationException
import com.example.shiina.core.trigger.formatPlanClock
import com.example.shiina.core.trigger.normalizedClockText
import com.example.shiina.core.trigger.parsePlanEditorTime
import com.example.shiina.core.trigger.planClockEntries
import com.example.shiina.core.trigger.planValidationMessage
import com.example.shiina.core.trigger.TriggerDefinition
import com.example.shiina.core.trigger.TriggerSource
import com.example.shiina.core.trigger.editedTrigger
import com.example.shiina.core.trigger.formatPlanEditorTime
import com.example.shiina.core.trigger.newPlanDraft
import com.example.shiina.core.trigger.toCopyPlanDraft
import com.example.shiina.core.trigger.toPlanDraft
import com.example.shiina.core.trigger.upcoming
import com.example.shiina.keepalive.LocalScheduleAdmin
import com.example.shiina.keepalive.TriggerRuntime
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.SelectChip
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.ui.theme.ShiinaIcons
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/**
 * Chat instruction for the "Ask Shiina" mode: Shiina follows it by creating
 * the plan itself with the existing `schedule_task` tool (op=create) in chat,
 * then confirms what it set up. No plan is written by this dialog in that mode.
 */
internal fun askShiinaPlanPrompt(description: String): String =
    "Set up a scheduled plan for me.\n\n" +
        "Use the schedule_task tool (op=create) to create it: work out the goal, date/time, " +
        "repeats and timezone (this device's timezone unless I say otherwise) from my " +
        "description below, create the plan, then tell me clearly what you created and when " +
        "it will next run. Ask me first only if what to do or when is missing. If I only want " +
        "exact words sent to me, create it as a fixed reminder instead of a task.\n\n" +
        "Plan I want: ${description.trim()}"

/**
 * Plan editor: "what" + "when", plus Show all fields.
 * New plans open on "Ask Shiina" ([askShiinaPlanPrompt]) as the primary
 * entry — one line in, Shiina creates the plan in chat with schedule_task;
 * "Set it myself" reveals the manual form below. Editing/copying always
 * uses the form, with any non-default advanced values already expanded
 * under Show all fields.
 *
 * Built directly on core [PlanDraft] / [editedTrigger] so preview and save
 * share one conversion rule (core PlanEditor contract). Only controls backed
 * by core fields are offered:
 * - Repeat: Once / Interval(minutes) / Daily / Weekly(weekdays).
 * - Multiple clock times for Daily/Weekly (comma field + add-chip from a
 *   time text field; stored via `normalizedCalendarTimes` by core).
 * - First-run date/time text (`yyyy-MM-dd HH:mm`, core EDIT_TIME) with an
 *   IMP-099 Material3 date+time picker, and timezone text with a searchable
 *   zone picker (system-default prefill). Manual typing stays possible in
 *   every field as a fallback.
 * - Condition text + [ConditionNotify] (BecomesMet/EachTimeMet — the only two
 *   core behaviours) + cooldown minutes ("at most once per X").
 * - Execution window: Anytime / DeepSeekOffPeak / Custom(start–end, core
 *   `customExecutionWindow`) + execution timezone.
 * - Wait until idle, enabled, preauthorized call number (core-validated).
 * - Fixed reminder toggle (core `reminderText`; disables condition).
 *
 * Save calls [editedTrigger]; validation errors from core are shown as
 * plain English via [planValidationMessage] (never the raw enum name).
 * On success the definition is
 * persisted via [PlanStore], the scheduler is re-armed, and [onSaved] fires.
 * This dialog never executes anything.
 */
@Composable
fun PlanEditorDialog(
    existing: TriggerDefinition?,
    copying: TriggerDefinition? = null,
    onDismiss: () -> Unit,
    onSaved: (TriggerDefinition) -> Unit = {},
    threadId: String = "local",
    onAskShiina: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val nowMs = remember { System.currentTimeMillis() }
    val initial = remember(existing?.id, copying?.id) {
        when {
            copying != null -> copying.toCopyPlanDraft(nowMs)
            existing != null -> existing.toPlanDraft()
            else -> newPlanDraft(nowMs)
        }
    }
    var content by remember(initial) { mutableStateOf(initial.content) }
    var reminder by remember(initial) { mutableStateOf(initial.reminder) }
    var repeat by remember(initial) { mutableStateOf(initial.repeat) }
    var firstAt by remember(initial) { mutableStateOf(initial.firstAt) }
    var intervalMinutes by remember(initial) { mutableStateOf(initial.intervalMinutes) }
    var clockText by remember(initial) { mutableStateOf(initial.clock) }
    var zone by remember(initial) { mutableStateOf(initial.zone) }
    var executionZone by remember(initial) { mutableStateOf(initial.executionZone) }
    var weekdays by remember(initial) { mutableStateOf(initial.weekdays) }
    var condition by remember(initial) { mutableStateOf(initial.condition) }
    var notifyWhen by remember(initial) { mutableStateOf(initial.notifyWhen) }
    var cooldownMinutes by remember(initial) { mutableStateOf(initial.cooldownMinutes) }
    var whenIdle by remember(initial) { mutableStateOf(initial.whenIdle) }
    var executionWindow by remember(initial) { mutableStateOf(initial.executionWindow) }
    var windowStart by remember(initial) { mutableStateOf(initial.windowStart) }
    var windowEnd by remember(initial) { mutableStateOf(initial.windowEnd) }
    var preauthorizedCall by remember(initial) { mutableStateOf(initial.preauthorizedCallNumber) }
    // IMP-183: missed-run catch-up policy, seeded from the plan itself
    // (toPlanDraft carries it) so edits preserve it; shown in "Show all
    // fields" so a new plan can pick it before first saving.
    var catchUpPolicy by remember(initial) {
        mutableStateOf(CatchUpPolicy.fromId(initial.catchUpPolicyId))
    }
    var error by remember { mutableStateOf<String?>(null) }
    // IMP-099 pickers. The text fields above/below stay editable so manual
    // typing (including "24:00" window ends) remains a fallback.
    var showFirstAtPicker by remember { mutableStateOf(false) }
    var showClockPicker by remember { mutableStateOf(false) }
    var showWindowStartPicker by remember { mutableStateOf(false) }
    var showWindowEndPicker by remember { mutableStateOf(false) }
    var showZonePicker by remember { mutableStateOf(false) }
    var showExecutionZonePicker by remember { mutableStateOf(false) }
    // New plans open on Ask Shiina (the 1-line primary entry); the manual
    // form is the "Set it myself" alternative. Editing/copying has no Ask
    // mode, so it always opens the form.
    var askMode by remember(existing?.id, copying?.id, onAskShiina != null) {
        mutableStateOf(onAskShiina != null && existing == null && copying == null)
    }
    var askText by remember { mutableStateOf("") }
    // Advanced fields stay collapsed for a plain new plan, but open for an
    // existing/copied plan that already uses any of them.
    var showMore by remember(initial) {
        mutableStateOf(
            initial.condition.isNotBlank() || initial.cooldownMinutes.isNotBlank() ||
                initial.executionWindow != PlanExecutionWindow.Anytime || initial.whenIdle ||
                initial.preauthorizedCallNumber.isNotBlank() ||
                CatchUpPolicy.fromId(initial.catchUpPolicyId) != CatchUpPolicy.CATCH_UP_ONCE ||
                initial.zone != ZoneId.systemDefault().id,
        )
    }

    fun currentDraft(): PlanDraft = PlanDraft(
        content = content,
        reminder = reminder,
        condition = if (reminder) "" else condition,
        repeat = repeat,
        firstAt = firstAt,
        intervalMinutes = intervalMinutes,
        clock = clockText,
        zone = zone.ifBlank { ZoneId.systemDefault().id },
        executionZone = executionZone.ifBlank { zone.ifBlank { ZoneId.systemDefault().id } },
        weekdays = weekdays,
        whenIdle = whenIdle,
        enabled = true,
        notifyWhen = notifyWhen,
        cooldownMinutes = if (reminder) "" else cooldownMinutes,
        executionWindow = if (reminder) PlanExecutionWindow.Anytime else executionWindow,
        windowStart = windowStart,
        windowEnd = windowEnd,
        preauthorizedCallNumber = if (reminder) "" else preauthorizedCall,
        catchUpPolicyId = catchUpPolicy.id,
        copiedFirstAt = initial.copiedFirstAt,
    )

    // Live preview uses the same core conversion; failures preview as an error line.
    val previewText: String = remember(content, reminder, repeat, firstAt, intervalMinutes, clockText, zone, weekdays, condition, notifyWhen, cooldownMinutes, executionWindow, windowStart, windowEnd, whenIdle) {
        runCatching {
            val def = editedTrigger(currentDraft(), existing, UUID.randomUUID().toString(), threadId, System.currentTimeMillis())
            val next = upcoming(def, System.currentTimeMillis(), 3)
            if (next.isEmpty()) "No upcoming run computed."
            else "Next: " + next.joinToString(" · ") { formatPlanEditorTime(it, def.calendarZone ?: def.executionWindowZone ?: ZoneId.systemDefault().id) }
        }.getOrElse { e ->
            if (e is PlanValidationException) "Fix: ${planValidationMessage(e.reason)}" else "Preview unavailable."
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = {
            Text(
                when { copying != null -> "Copy plan"; existing != null -> "Edit plan"; else -> "New plan" },
                style = ShiinaType.Title, color = c.ink,
            )
        },
        text = {
            Column(Modifier.heightIn(max = 640.dp).verticalScroll(rememberScrollState())) {
                if (onAskShiina != null && existing == null && copying == null) {
                    Text("How do you want to set this up?", style = ShiinaType.Label, color = c.ink2)
                    Spacer(Modifier.height(6.dp))
                    Row {
                        SelectChip("Ask Shiina", selected = askMode, onClick = { askMode = true })
                        Spacer(Modifier.width(6.dp))
                        SelectChip("Set it myself", selected = !askMode, onClick = { askMode = false })
                    }
                    Spacer(Modifier.height(14.dp))
                }
                if (askMode && onAskShiina != null) {
                    Text("What should Shiina set up?", style = ShiinaType.Label, color = c.ink2)
                    Spacer(Modifier.height(6.dp))
                    TaskTextField(askText, { askText = it }, "e.g. Every weekday at 9:00, check my tasks and remind me of anything urgent", minLines = 3, maxLines = 6)
                    Spacer(Modifier.height(6.dp))
                    Text("Shiina creates the plan in chat and confirms it. You can check or change it here afterwards.", style = ShiinaType.Caption, color = c.ink3)
                    Spacer(Modifier.height(10.dp))
                    Text("Examples — tap one to use it", style = ShiinaType.Caption, color = c.ink3)
                    Spacer(Modifier.height(6.dp))
                    Row {
                        SelectChip("Weekdays 9:00", selected = false, onClick = { askText = "Every weekday at 9:00, check today's tasks and remind me of anything urgent." })
                        Spacer(Modifier.width(6.dp))
                        SelectChip("Daily reminder", selected = false, onClick = { askText = "Every day at 20:00, send me exactly this reminder: Time to stretch." })
                    }
                    Spacer(Modifier.height(6.dp))
                    SelectChip("Once, in 2 hours", selected = false, onClick = { askText = "In 2 hours, check whether my server is back online and tell me the result." })
                } else {
                    Text("What should happen?", style = ShiinaType.Label, color = c.ink2)
                    Spacer(Modifier.height(6.dp))
                    TaskTextField(content, { content = it }, if (reminder) "Reminder text" else "What to do", minLines = 3, maxLines = 6)
                    Spacer(Modifier.height(10.dp))
                    Row {
                        SelectChip("Task for Shiina", selected = !reminder, onClick = { reminder = false })
                        Spacer(Modifier.width(6.dp))
                        SelectChip("Exact reminder", selected = reminder, onClick = { reminder = true })
                    }
                    if (reminder) {
                        Spacer(Modifier.height(4.dp))
                        Text("Sends this exact text at the time. No model run.", style = ShiinaType.Caption, color = c.ink3)
                    }

                    Spacer(Modifier.height(14.dp))
                    Text("When", style = ShiinaType.Label, color = c.ink2)
                    Spacer(Modifier.height(6.dp))
                    Row {
                        PlanRepeat.entries.forEach { r ->
                            SelectChip(
                                text = when (r) {
                                    PlanRepeat.Once -> "Once"
                                    PlanRepeat.Interval -> "Interval"
                                    PlanRepeat.Daily -> "Daily"
                                    PlanRepeat.Weekly -> "Weekly"
                                },
                                selected = repeat == r,
                                onClick = { repeat = r },
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    when (repeat) {
                        PlanRepeat.Once -> {
                            Text("First run (yyyy-MM-dd HH:mm)", style = ShiinaType.Caption, color = c.ink3)
                            Spacer(Modifier.height(4.dp))
                            TaskTextField(firstAt, { firstAt = it }, "2026-12-20 09:00")
                            Spacer(Modifier.height(6.dp))
                            TextButton(onClick = { showFirstAtPicker = true }) { Text("Pick date & time", color = c.accent) }
                        }
                        PlanRepeat.Interval -> {
                            Text("First run (yyyy-MM-dd HH:mm)", style = ShiinaType.Caption, color = c.ink3)
                            Spacer(Modifier.height(4.dp))
                            TaskTextField(firstAt, { firstAt = it }, "2026-12-20 09:00")
                            Spacer(Modifier.height(6.dp))
                            TextButton(onClick = { showFirstAtPicker = true }) { Text("Pick date & time", color = c.accent) }
                            Spacer(Modifier.height(8.dp))
                            Text("Every (minutes)", style = ShiinaType.Caption, color = c.ink3)
                            Spacer(Modifier.height(4.dp))
                            TaskTextField(intervalMinutes, { intervalMinutes = it.filter(Char::isDigit) }, "60")
                        }
                        PlanRepeat.Daily, PlanRepeat.Weekly -> {
                            if (repeat == PlanRepeat.Weekly) {
                                Text("Weekdays", style = ShiinaType.Caption, color = c.ink3)
                                Spacer(Modifier.height(4.dp))
                                Row {
                                    (1..7).forEach { day ->
                                        val selected = day in weekdays
                                        SelectChip(
                                            text = weekdayShort(day),
                                            selected = selected,
                                            onClick = {
                                                weekdays = if (selected) weekdays - day else weekdays + day
                                            },
                                        )
                                        Spacer(Modifier.width(4.dp))
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                            }
                            Text("Times (HH:mm, comma separated)", style = ShiinaType.Caption, color = c.ink3)
                            Spacer(Modifier.height(4.dp))
                            TaskTextField(clockText, { clockText = it }, "08:00, 12:30, 20:00")
                            Spacer(Modifier.height(6.dp))
                            TextButton(onClick = { showClockPicker = true }) { Text("Add a time…", color = c.accent) }
                            Text("The picker adds a time (sorted, de-duplicated). Clear the field first to start over.", style = ShiinaType.Caption, color = c.ink3)
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { showMore = !showMore }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Show all fields", style = ShiinaType.Label, color = c.ink2, modifier = Modifier.weight(1f))
                        Text(if (showMore) "Hide fields" else "Show", style = ShiinaType.Caption, color = c.accent)
                    }
                    if (showMore) {
                        Text("Timezone", style = ShiinaType.Caption, color = c.ink3)
                        Spacer(Modifier.height(4.dp))
                        TaskTextField(zone, { zone = it }, ZoneId.systemDefault().id)
                        Spacer(Modifier.height(6.dp))
                        TextButton(onClick = { showZonePicker = true }) { Text("Choose timezone…", color = c.accent) }

                        if (!reminder) {
                            Spacer(Modifier.height(14.dp))
                            Text("Condition (optional)", style = ShiinaType.Label, color = c.ink2)
                            Spacer(Modifier.height(6.dp))
                            TaskTextField(condition, { condition = it }, "Only run when… (checked read-only first)", minLines = 2, maxLines = 4)
                            if (condition.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                RadioRow(
                                    title = "Run only the first time the condition becomes true",
                                    selected = notifyWhen == ConditionNotify.BecomesMet,
                                    plain = true,
                                    first = true,
                                    onClick = { notifyWhen = ConditionNotify.BecomesMet },
                                )
                                RadioRow(
                                    title = "Run every time the condition is true",
                                    selected = notifyWhen == ConditionNotify.EachTimeMet,
                                    plain = true,
                                    first = false,
                                    onClick = { notifyWhen = ConditionNotify.EachTimeMet },
                                )
                                Spacer(Modifier.height(6.dp))
                                Text("At most once every (minutes, optional)", style = ShiinaType.Caption, color = c.ink3)
                                Spacer(Modifier.height(4.dp))
                                TaskTextField(cooldownMinutes, { cooldownMinutes = it.filter(Char::isDigit) }, "1440 = at most once a day")
                            }
                            Spacer(Modifier.height(10.dp))
                            Text("Preauthorized call number (optional)", style = ShiinaType.Caption, color = c.ink3)
                            Spacer(Modifier.height(4.dp))
                            TaskTextField(preauthorizedCall, { preauthorizedCall = it }, "+63…, digits only")
                        }

                        if (!reminder) {
                            Spacer(Modifier.height(14.dp))
                            Text("Run only during", style = ShiinaType.Label, color = c.ink2)
                            Spacer(Modifier.height(6.dp))
                            Row {
                                SelectChip("Anytime", selected = executionWindow == PlanExecutionWindow.Anytime, onClick = { executionWindow = PlanExecutionWindow.Anytime })
                                Spacer(Modifier.width(6.dp))
                                SelectChip("Off-peak", selected = executionWindow == PlanExecutionWindow.DeepSeekOffPeak, onClick = { executionWindow = PlanExecutionWindow.DeepSeekOffPeak })
                                Spacer(Modifier.width(6.dp))
                                SelectChip("Custom hours", selected = executionWindow == PlanExecutionWindow.Custom, onClick = { executionWindow = PlanExecutionWindow.Custom })
                            }
                            if (executionWindow == PlanExecutionWindow.DeepSeekOffPeak) {
                                Spacer(Modifier.height(4.dp))
                                Text("UTC weekdays outside 01:00–04:00 / 06:00–10:00", style = ShiinaType.Caption, color = c.ink3)
                            }
                        }
                        if (executionWindow == PlanExecutionWindow.Custom && !reminder) {
                            Spacer(Modifier.height(6.dp))
                            Row {
                                Column(Modifier.weight(1f)) {
                                    Text("From HH:mm", style = ShiinaType.Caption, color = c.ink3)
                                    Spacer(Modifier.height(4.dp))
                                    TaskTextField(windowStart, { windowStart = it }, "22:00")
                                    Spacer(Modifier.height(2.dp))
                                    TextButton(onClick = { showWindowStartPicker = true }) { Text("Pick time", color = c.accent) }
                                }
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("To HH:mm (24:00 ok)", style = ShiinaType.Caption, color = c.ink3)
                                    Spacer(Modifier.height(4.dp))
                                    TaskTextField(windowEnd, { windowEnd = it }, "02:00")
                                    Spacer(Modifier.height(2.dp))
                                    TextButton(onClick = { showWindowEndPicker = true }) { Text("Pick time", color = c.accent) }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Text("Window timezone", style = ShiinaType.Caption, color = c.ink3)
                            Spacer(Modifier.height(4.dp))
                            TaskTextField(executionZone, { executionZone = it }, ZoneId.systemDefault().id)
                            Spacer(Modifier.height(6.dp))
                            TextButton(onClick = { showExecutionZonePicker = true }) { Text("Choose timezone…", color = c.accent) }
                        }

                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("Wait until idle", style = ShiinaType.Body, color = c.ink)
                                Text("Only run when no foreground task is running", style = ShiinaType.Caption, color = c.ink3)
                            }
                            ShiinaSwitch(checked = whenIdle, onCheckedChange = { whenIdle = it })
                        }

                        // IMP-183: what happens on wake when slots were
                        // missed while the device was off. One-shot
                        // "Skip missed" drops the run (plan disables);
                        // repeating plans advance or replay per choice.
                        Spacer(Modifier.height(14.dp))
                        Text("Missed runs (device off)", style = ShiinaType.Label, color = c.ink2)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "If runs are missed while the device is off: ${catchUpPolicy.detail}",
                            style = ShiinaType.Caption, color = c.ink3,
                        )
                        Spacer(Modifier.height(6.dp))
                        CatchUpPolicy.entries.forEachIndexed { i, option ->
                            RadioRow(
                                title = option.label,
                                subtitle = option.detail,
                                selected = catchUpPolicy == option,
                                plain = true,
                                first = i == 0,
                                onClick = { catchUpPolicy = option },
                            )
                        }
                    } // showMore

                    Spacer(Modifier.height(12.dp))
                    Text(previewText, style = ShiinaType.Caption, color = c.ink3)
                    if (error != null) {
                        Spacer(Modifier.height(6.dp))
                        Text(error!!, style = ShiinaType.Caption, color = c.bad)
                    }
                } // manual form
            }
        },
        confirmButton = {
            if (askMode && onAskShiina != null) {
                TextButton(enabled = askText.isNotBlank(), onClick = {
                    onAskShiina(askShiinaPlanPrompt(askText))
                    onDismiss()
                }) { Text("Ask Shiina", color = c.accent) }
            } else TextButton(onClick = {
                runCatching {
                    val original = copying ?: existing
                    val def = editedTrigger(
                        draft = currentDraft().copy(enabled = existing?.enabled ?: true),
                        original = if (copying == null) existing else null,
                        newId = if (copying != null || existing == null) UUID.randomUUID().toString() else existing!!.id,
                        newThreadId = threadId,
                        nowMs = System.currentTimeMillis(),
                        source = TriggerSource.User,
                    )
                    // Preserve paused state when editing an existing plan.
                    val toStore = if (existing != null && copying == null) def.copy(enabled = existing.enabled) else def
                    // IMP-150: lock the PlanStore edit under TriggerRuntime.lock
                    // (the engine's claim/dispatch lock) so a due fire cannot
                    // interleave a stale read-modify-write with this save.
                    synchronized(TriggerRuntime.lock) { PlanStore.upsert(context, toStore) }
                    TriggerRuntime.rearm(context)
                    onSaved(toStore)
                    onDismiss()
                }.onFailure { e ->
                    error = if (e is PlanValidationException) "Cannot save: ${planValidationMessage(e.reason)}" else "Cannot save: ${e.message ?: e.javaClass.simpleName}"
                }
            }) { Text("Save plan", color = c.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = c.ink) } },
        properties = DialogProperties(dismissOnClickOutside = false),
    )

    // IMP-099 pickers (rendered only while their flag is set). Confirming
    // writes back into the same text state the manual field edits; cancelling
    // leaves the text untouched. Parsing failures fall back to now / 09:00 /
    // midnight and never throw.
    if (showFirstAtPicker) {
        PlanFirstAtPickerDialog(
            current = firstAt,
            zone = zone.ifBlank { ZoneId.systemDefault().id },
            onConfirm = { firstAt = it },
            onDismiss = { showFirstAtPicker = false },
        )
    }
    if (showClockPicker) {
        PlanClockPickerDialog(
            onConfirm = { picked ->
                val existing = planClockEntries(clockText).orEmpty()
                clockText = normalizedClockText(existing + picked)
            },
            onDismiss = { showClockPicker = false },
        )
    }
    if (showWindowStartPicker) {
        PlanTimePickerDialog(
            title = "Window start",
            initial = planClockEntries(windowStart)?.firstOrNull() ?: LocalTime.of(22, 0),
            onConfirm = { windowStart = formatPlanClock(it) },
            onDismiss = { showWindowStartPicker = false },
        )
    }
    if (showWindowEndPicker) {
        PlanTimePickerDialog(
            title = "Window end",
            initial = planClockEntries(windowEnd)?.firstOrNull() ?: LocalTime.of(2, 0),
            onConfirm = { windowEnd = formatPlanClock(it) },
            onDismiss = { showWindowEndPicker = false },
        )
    }
    if (showZonePicker) {
        PlanZonePickerDialog(
            current = zone,
            onConfirm = { zone = it },
            onDismiss = { showZonePicker = false },
        )
    }
    if (showExecutionZonePicker) {
        PlanZonePickerDialog(
            current = executionZone,
            onConfirm = { executionZone = it },
            onDismiss = { showExecutionZonePicker = false },
        )
    }
}

/**
 * Plans root: grouped Enabled / One-time / Disabled rows with
 * what/when/last-result/next-run, pause/resume (honest via core canToggle),
 * copy, delete (confirm), edit, run-history (last 10), overdue labels, and
 * readiness rows with Settings intents.
 *
 * Run now goes through the shared trigger runtime
 * ([LocalScheduleAdmin.runNow]): it claims a window and dispatches via the
 * registered handler (reminders post their notification, goals start the
 * task service), so condition/idle/execution-window semantics and the
 * history ledger behave exactly as a due fire. The outcome is reported
 * plainly (started / already running / could not start) — never faked.
 * [onRunNow], when non-null, overrides that path (host seam); the shipped
 * mount passes null and uses the runtime path.
 * [onEditFromChat] is invoked from the row menu ("Edit from chat") so the
 * host can open the same plan inside the originating conversation.
 */
@Composable
fun PlansRoot(
    onBack: () -> Unit,
    onRunNow: ((Plan) -> Unit)? = null,
    onEditFromChat: ((Plan) -> Unit)? = null,
    threadId: String = "local",
    onAskShiina: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var tick by remember { mutableStateOf(0) }
    val plans = remember(tick) { PlanStore.loadPlans(context) }
    val nowMs = remember(tick) { System.currentTimeMillis() }
    var editing by remember { mutableStateOf<TriggerDefinition?>(null) }
    var copying by remember { mutableStateOf<TriggerDefinition?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Plan?>(null) }
    var historyFor by remember { mutableStateOf<Plan?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    // IMP-183: List (grouped rows, default) vs Timeline (next-5 calendar).
    var timelineMode by remember { mutableStateOf(false) }

    fun refresh() { tick++ }

    // IMP-099: Readiness (and the plan list) re-read on ON_RESUME, so granting
    // Exact alarms in system Settings and returning flips the row to "On"
    // without re-entering the screen. Same DisposableEffect +
    // LifecycleEventObserver pattern as KeepAliveRoot/PluginRegistryRoot.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) tick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    PlainPage(
        title = "Plans",
        onBack = onBack,
        right = {
            Icon(
                ShiinaIcons.Plus, contentDescription = "New plan", tint = c.ink,
                modifier = Modifier.padding(end = 8.dp).clickable { creating = true },
            )
        },
    ) {
        // Readiness (P185): exact alarms / battery / screen / notifications.
        GroupLabel("Readiness")
        GroupCard {
            remember(tick) { PlanReadiness.rows(context) }.forEachIndexed { i, row ->
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .then(if (row.intent != null && !row.good) Modifier.clickable {
                            runCatching { context.startActivity(row.intent) }
                        } else Modifier)
                        .padding(horizontal = 16.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(row.label, style = ShiinaType.Body, color = c.ink)
                        Text(row.detail, style = ShiinaType.Caption, color = c.ink3)
                    }
                    Text(
                        if (row.good) "On" else "Off",
                        style = ShiinaType.Value,
                        color = if (row.good) c.ink3 else c.warn,
                    )
                }
                if (i < 3) PlanDivider()
            }
        }
        if (notice != null) {
            Spacer(Modifier.height(8.dp))
            Text(notice!!, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(horizontal = 16.dp))
        }
        Spacer(Modifier.height(4.dp))

        // IMP-183 timeline: next 5 honest fire times per plan, soonest
        // first, with overdue counts and each plan's catch-up policy.
        // Timeline mode shows this strip INSTEAD of the grouped rows
        // below; List mode shows the rows (plus this compact strip).
        if (plans.isNotEmpty()) {
            val timeline = remember(plans, tick) {
                plansTimeline(plans.map { it.definition }, nowMs, count = 5)
            }
            val overdueCount = timeline.count { it.overdueSlots > 0 }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (timelineMode) "Timeline — next 5 per plan" else "Upcoming (next 5 per plan)",
                    style = ShiinaType.Caption, color = c.ink3,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { timelineMode = !timelineMode }) {
                    Text(if (timelineMode) "List" else "Timeline", color = c.accent)
                }
            }
            GroupLabel("Run history & upcoming")
            GroupCard {
                timeline.forEachIndexed { index, entry ->
                    val def = entry.definition
                    val policy = CatchUpPolicy.fromId(def.catchUpPolicyId)
                    val missedState = planDueState(
                        Plan(def, emptyList()), nowMs,
                    )
                    // IMP-183: tapping a timeline entry opens its Run
                    // history, so history stays reachable in Timeline
                    // mode (where the grouped rows are hidden below).
                    val entryPlan = plans.firstOrNull { it.id == def.id }
                    Column(
                        Modifier.fillMaxWidth()
                            .clickable(enabled = entryPlan != null) { entryPlan?.let { historyFor = it } }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text(
                            def.reminderText ?: def.goal.take(80),
                            style = ShiinaType.Body, color = c.ink, maxLines = 1,
                        )
                        if (entry.overdueSlots > 0 || missedState.overdue) {
                            Text(
                                if (entry.overdueSlots > 0) {
                                    missedState.label + " · ${entry.overdueSlots} missed slot(s)"
                                } else {
                                    missedState.label
                                },
                                style = ShiinaType.Caption, color = c.warn,
                            )
                        } else if (!def.enabled) {
                            Text("Paused", style = ShiinaType.Caption, color = c.ink3)
                        } else {
                            Text("Active", style = ShiinaType.Caption, color = c.ok)
                        }
                        Text(
                            entry.upcomingMs.joinToString(" · ") { at ->
                                planFireLabel(at, nowMs)
                            } + (if (!def.enabled) " · paused" else ""),
                            style = ShiinaType.Caption, color = c.ink3,
                        )
                        Text(
                            "Catch-up: ${policy.label} — ${policy.detail}",
                            style = ShiinaType.Caption, color = c.ink3,
                        )
                    }
                    if (index < timeline.lastIndex) PlanDivider()
                }
            }
            if (overdueCount > 0) {
                Text(
                    "$overdueCount plan(s) have missed runs. Their catch-up policy above decides what happens on wake.",
                    style = ShiinaType.Caption, color = c.warn,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
        }

        // IMP-183: List mode shows the grouped plan rows below; Timeline
        // mode shows only the next-5 calendar strip above (the rows are
        // hidden so the upcoming fire times read as one calendar). The
        // empty card ignores the mode: with no plans there is no strip
        // (and no toggle), so it must still render.
        if (plans.isEmpty()) {
            GroupCard {
                Column(Modifier.padding(16.dp)) {
                    Text("No plans yet.", style = ShiinaType.Body, color = c.ink2)
                    Spacer(Modifier.height(6.dp))
                    Text("Create one above. Plans run through the chat runner when due and can also be run now from each row.",
                        style = ShiinaType.Caption, color = c.ink3)
                }
            }
        } else if (!timelineMode) {
            val groups = listOf(
                PlanGroup.Enabled to "Enabled",
                PlanGroup.OneTime to "One-time",
                PlanGroup.Disabled to "Disabled",
            )
            groups.forEach { (group, label) ->
                val inGroup = plans.filter { it.group == group }.sortedBy { it.nextRunMs }
                if (inGroup.isNotEmpty()) {
                    GroupLabel(label)
                    GroupCard {
                        inGroup.forEachIndexed { index, plan ->
                            PlanRow(
                                plan = plan,
                                nowMs = nowMs,
                                onRunNow = {
                                    val override = onRunNow
                                    if (override != null) {
                                        override(plan)
                                        notice = "Run requested."
                                    } else {
                                        val window = runCatching {
                                            LocalScheduleAdmin.runNow(context, plan.id)
                                        }.getOrNull()
                                        notice = when {
                                            window != null -> "Started — “${plan.title.take(60)}” is running now. Its next scheduled time is unchanged."
                                            LocalScheduleAdmin.get(context, plan.id) == null -> "This plan no longer exists."
                                            else -> "Could not start it now — it may already be running, or the runner refused. Its schedule is unchanged; try again in a moment."
                                        }
                                        if (window != null) refresh()
                                    }
                                },
                                onToggle = { enabled ->
                                    // IMP-150: locked under TriggerRuntime.lock
                                    // (same lock the engine claims/dispatches under).
                                    val ok = synchronized(TriggerRuntime.lock) {
                                        PlanStore.setEnabled(context, plan.id, enabled)
                                    }
                                    notice = if (ok) null else "This one-time plan already ran its slot — edit its time or run it now instead."
                                    if (ok) { TriggerRuntime.rearm(context); refresh() }
                                },
                                onEdit = { editing = plan.definition },
                                onCopy = { copying = plan.definition },
                                onDelete = { deleting = plan },
                                onHistory = { historyFor = plan },
                                onEditFromChat = onEditFromChat?.let { cb -> { cb(plan) } },
                                onCatchUpPolicy = { option ->
                                    val updated = plan.definition.copy(catchUpPolicyId = option.id)
                                    runCatching {
                                        LocalScheduleAdmin.upsert(context, updated)
                                    }.onSuccess {
                                        // IMP-150: LocalScheduleAdmin.upsert already
                                        // locks; single TriggerRuntime arm.
                                        TriggerRuntime.rearm(context)
                                        notice = "Catch-up set to ${option.label.lowercase()}."
                                        refresh()
                                    }.onFailure {
                                        notice = "Could not save the catch-up policy — ${it.message ?: "try again"}."
                                    }
                                },
                            )
                            if (index < inGroup.lastIndex) PlanDivider()
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        ShiinaButton(text = "New plan", onClick = { creating = true })
        Text(
            "Alarms may not run on time if exact alarms or unrestricted battery are off (see Readiness above). Overdue plans are marked and catch up per their Missed-run policy on wake.",
            style = ShiinaType.Caption, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }

    if (creating) {
        PlanEditorDialog(existing = null, onDismiss = { creating = false }, onSaved = { refresh() }, threadId = threadId, onAskShiina = onAskShiina)
    }
    editing?.let { def ->
        PlanEditorDialog(existing = def, onDismiss = { editing = null }, onSaved = { refresh() }, threadId = threadId)
    }
    copying?.let { def ->
        PlanEditorDialog(existing = null, copying = def, onDismiss = { copying = null }, onSaved = { refresh() }, threadId = threadId)
    }
    deleting?.let { plan ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            containerColor = c.surface,
            title = { Text(plan.title.take(60), style = ShiinaType.Title, color = c.ink) },
            text = { Text("Delete this plan? It will no longer be scheduled.", style = ShiinaType.Body, color = c.ink2) },
            confirmButton = {
                TextButton(onClick = {
                    // IMP-150: locked under TriggerRuntime.lock.
                    synchronized(TriggerRuntime.lock) { PlanStore.remove(context, plan.id) }
                    TriggerRuntime.rearm(context)
                    deleting = null
                    refresh()
                }) { Text("Delete", color = c.bad) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel", color = c.ink) } },
        )
    }
    historyFor?.let { plan ->
        AlertDialog(
            onDismissRequest = { historyFor = null },
            containerColor = c.surface,
            title = { Text("Run history", style = ShiinaType.Title, color = c.ink) },
            text = {
                Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                    if (plan.history.isEmpty()) {
                        Text("No stored runs yet. Results appear here after a run finishes.",
                            style = ShiinaType.Caption, color = c.ink3)
                    } else {
                        plan.history.take(10).forEach { rec ->
                            Text(
                                "${formatPlanTime(rec.atMs, null)} · ${rec.status}" +
                                    if (rec.summary.isNotBlank()) " · ${rec.summary.take(120)}" else "",
                                style = ShiinaType.Caption, color = c.ink2,
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { historyFor = null }) { Text("Close", color = c.ink) } },
        )
    }
}

@Composable
private fun PlanDivider() {
    val c = LocalShiinaColors.current
    androidx.compose.foundation.layout.Box(
        Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(c.hair),
    )
}

@Composable
private fun PlanRow(
    plan: Plan,
    nowMs: Long,
    onRunNow: (() -> Unit)?,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    onHistory: () -> Unit,
    onEditFromChat: (() -> Unit)?,
    onTestCondition: (() -> Unit)? = null,
    onCatchUpPolicy: ((CatchUpPolicy) -> Unit)? = null,
) {
    val c = LocalShiinaColors.current
    val due = planDueState(plan, nowMs)
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var testResult by remember(plan.id) { mutableStateOf<String?>(null) }
    var testing by remember(plan.id) { mutableStateOf(false) }
    var policyPicker by remember(plan.id) { mutableStateOf(false) }
    var overflowMenu by remember(plan.id) { mutableStateOf(false) }
    val policy = CatchUpPolicy.fromId(plan.definition.catchUpPolicyId)
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    plan.title.take(120),
                    style = ShiinaType.Body.copy(color = if (plan.isEnabled) c.ink else c.ink3, fontWeight = FontWeight.Medium),
                    maxLines = 2,
                )
                if (plan.what != plan.title) {
                    Text(plan.what.take(160), style = ShiinaType.Caption, color = c.ink3, maxLines = 2)
                }
                Text(planWhenLabel(plan, nowMs), style = ShiinaType.Caption, color = if (due.overdue) c.warn else c.ink3)
                Text(
                    "Next ${formatPlanTime(plan.nextRunMs, plan.definition.calendarZone ?: plan.definition.executionWindowZone)}" +
                        plan.lastResult?.let { " · Last: ${it.status} ${formatPlanTime(it.atMs, null)}" }.orEmpty(),
                    style = ShiinaType.Caption, color = c.ink3,
                )
                if (plan.definition.conditionGoal != null) {
                    Text("Condition: ${plan.definition.conditionGoal!!.take(80)}", style = ShiinaType.Caption, color = c.ink3, maxLines = 1)
                }
            }
            ShiinaSwitch(checked = plan.isEnabled, onCheckedChange = onToggle)
        }
        // Actions row (IMP-069): Run now + Edit stay inline; the six-plus
        // secondary actions live in a ⋯ overflow menu (repo Box+DropdownMenu
        // convention, cf. MiniAppsScreen/FileLibraryScreen), so nothing clips
        // on narrow phones. Callbacks/labels are unchanged — only placement.
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onEdit) { Text("Edit", color = c.ink2) }
            TextButton(onClick = { onRunNow?.invoke() }) { Text("Run now", color = c.accent) }
            Box {
                Box(
                    Modifier.size(40.dp).clickable { overflowMenu = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        ShiinaIcons.MoreDots,
                        contentDescription = "More actions for ${plan.title.take(60)}",
                        tint = c.ink3,
                        modifier = Modifier.size(22.dp),
                    )
                }
                DropdownMenu(
                    expanded = overflowMenu,
                    onDismissRequest = { overflowMenu = false },
                ) {
                    // IMP-183 dry-run: available on every plan (validates the
                    // schedule even without a condition). It never runs the goal.
                    DropdownMenuItem(
                        text = { Text(if (testing) "Testing…" else "Test condition", color = c.accent) },
                        enabled = !testing,
                        onClick = {
                            overflowMenu = false
                            if (onTestCondition != null) {
                                onTestCondition()
                                return@DropdownMenuItem
                            }
                            testing = true
                            testResult = null
                            scope.launch {
                                val dry = runCatching {
                                    LocalScheduleAdmin.dryRunPlan(context, plan.id, nowMs)
                                }.getOrElse { e ->
                                    com.example.shiina.core.trigger.PlanDryRun(
                                        scheduleOk = false,
                                        scheduleMessage = e.message ?: e.javaClass.simpleName,
                                        upcomingMs = emptyList(),
                                        condition = null,
                                        wouldFireNow = false,
                                    )
                                }
                                testing = false
                                val conditionText = when (val cond = dry.condition) {
                                    null -> if (plan.definition.conditionGoal.isNullOrBlank()) {
                                        "No condition on this plan — schedule checked only."
                                    } else {
                                        "Condition not checked."
                                    }
                                    is ConditionOutcome.Checked ->
                                        if (cond.met) "Condition met${cond.evidence?.let { " — $it" }.orEmpty()}"
                                        else "Condition not met${cond.evidence?.let { " — $it" }.orEmpty()}"
                                    is ConditionOutcome.Error -> cond.reason
                                }
                                val verdict = when {
                                    !dry.scheduleOk -> "Schedule problem: ${dry.scheduleMessage}"
                                    dry.wouldFireNow -> "Dry-run only (nothing ran): schedule OK, condition allows firing now. ${dry.scheduleMessage}"
                                    else -> "Dry-run only (nothing ran): ${dry.scheduleMessage}"
                                }
                                testResult = "$verdict $conditionText"
                            }
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Catch-up: ${policy.label}", color = c.ink2) },
                        onClick = { overflowMenu = false; policyPicker = true },
                    )
                    DropdownMenuItem(
                        text = { Text("History", color = c.ink2) },
                        onClick = { overflowMenu = false; onHistory() },
                    )
                    DropdownMenuItem(
                        text = { Text("Copy", color = c.ink2) },
                        onClick = { overflowMenu = false; onCopy() },
                    )
                    if (onEditFromChat != null) {
                        DropdownMenuItem(
                            text = { Text("Edit from chat", color = c.ink2) },
                            onClick = { overflowMenu = false; onEditFromChat() },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Delete", color = c.bad) },
                        onClick = { overflowMenu = false; onDelete() },
                    )
                }
            }
        }
        if (testResult != null) {
            Text(testResult!!, style = ShiinaType.Caption, color = c.ink2,
                modifier = Modifier.padding(top = 4.dp))
        }
        if (policyPicker) {
            AlertDialog(
                onDismissRequest = { policyPicker = false },
                title = { Text("Missed-run catch-up", style = ShiinaType.Title, color = c.ink) },
                text = {
                    Column {
                        CatchUpPolicy.entries.forEach { option ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    policyPicker = false
                                    onCatchUpPolicy?.invoke(option)
                                }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    option.label,
                                    style = ShiinaType.Body,
                                    color = if (option == policy) c.accent else c.ink,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(option.detail, style = ShiinaType.Caption, color = c.ink3)
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { policyPicker = false }) { Text("Close", color = c.ink) } },
                containerColor = c.surface,
            )
        }
    }
}

// IMP-099 pickers. Each dialog only reads its starting value once (remember
// on the current text), writes back on OK, and leaves the text untouched on
// Cancel. The text fields in the form stay editable, so manual typing
// (including a "24:00" window end, which TimePicker cannot express) remains
// possible everywhere a picker is offered.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlanFirstAtPickerDialog(
    current: String,
    zone: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val initialDateTime = remember(current, zone) {
        parsePlanEditorTime(current, zone) ?: LocalDateTime.now()
    }
    val zoneId = remember(zone) {
        runCatching { ZoneId.of(zone.trim()) }.getOrNull() ?: ZoneId.systemDefault()
    }
    val initialUtcMillis = remember(initialDateTime, zoneId) {
        initialDateTime.atZone(zoneId).toInstant().toEpochMilli()
    }
    // DatePicker works in UTC millis; rememberDatePickerState's default range
    // is wide, so set the initial date via the selectable-dates-agnostic param.
    val dateState = rememberDatePickerState(initialSelectedDateMillis = initialUtcMillis)
    var timeText by remember(initialDateTime) {
        mutableStateOf(formatPlanClock(initialDateTime.toLocalTime()))
    }
    var showTime by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text("Pick date & time", style = ShiinaType.Title, color = c.ink) },
        text = {
            Column {
                if (showTime) {
                    val parts = timeText.split(":")
                    val hour = parts.getOrNull(0)?.toIntOrNull() ?: 9
                    val minute = parts.getOrNull(1)?.toIntOrNull() ?: 0
                    val timeState = rememberTimePickerState(
                        initialHour = hour,
                        initialMinute = minute,
                        is24Hour = true,
                    )
                    TimePicker(state = timeState)
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Time: $timeText", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            timeText = "%02d:%02d".format(timeState.hour, timeState.minute)
                            showTime = false
                        }) { Text("Use this time", color = c.accent) }
                    }
                } else {
                    DatePicker(state = dateState)
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Time: $timeText", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                        TextButton(onClick = { showTime = true }) { Text("Change time", color = c.accent) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val dateMillis = dateState.selectedDateMillis ?: initialUtcMillis
                val date: LocalDate = Instant.ofEpochMilli(dateMillis).atZone(ZoneOffset.UTC).toLocalDate()
                val time = runCatching { LocalTime.parse(timeText) }.getOrNull() ?: LocalTime.of(9, 0)
                onConfirm(formatPlanEditorTime(LocalDateTime.of(date, time)))
                onDismiss()
            }) { Text("OK", color = c.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = c.ink) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlanTimePickerDialog(
    title: String,
    initial: LocalTime,
    onConfirm: (LocalTime) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val timeState = rememberTimePickerState(
        initialHour = initial.hour,
        initialMinute = initial.minute,
        is24Hour = true,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text(title, style = ShiinaType.Title, color = c.ink) },
        text = { TimePicker(state = timeState) },
        confirmButton = {
            TextButton(onClick = {
                onConfirm(LocalTime.of(timeState.hour, timeState.minute))
                onDismiss()
            }) { Text("OK", color = c.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = c.ink) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlanClockPickerDialog(
    onConfirm: (LocalTime) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val timeState = rememberTimePickerState(initialHour = 9, initialMinute = 0, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text("Add a time", style = ShiinaType.Title, color = c.ink) },
        text = { TimePicker(state = timeState) },
        confirmButton = {
            TextButton(onClick = {
                onConfirm(LocalTime.of(timeState.hour, timeState.minute))
                onDismiss()
            }) { Text("Add", color = c.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = c.ink) } },
    )
}

@Composable
private fun PlanZonePickerDialog(
    current: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val systemZone = remember { ZoneId.systemDefault().id }
    val allZones = remember { ZoneId.getAvailableZoneIds().sorted() }
    var query by remember { mutableStateOf("") }
    val filtered = remember(query, allZones) {
        if (query.isBlank()) allZones
        else allZones.filter { it.contains(query.trim(), ignoreCase = true) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
        title = { Text("Choose timezone", style = ShiinaType.Title, color = c.ink) },
        text = {
            Column(Modifier.heightIn(max = 480.dp)) {
                TaskTextField(query, { query = it }, "Search zones, e.g. Manila or Europe")
                Spacer(Modifier.height(6.dp))
                Text("…or keep typing a zone in the field (e.g. Europe/London).", style = ShiinaType.Caption, color = c.ink3)
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = {
                    onConfirm(systemZone)
                    onDismiss()
                }) { Text("Use this device: $systemZone", color = c.accent) }
                LazyColumn {
                    items(filtered) { zoneOption ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                onConfirm(zoneOption)
                                onDismiss()
                            }.padding(vertical = 10.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                zoneOption,
                                style = ShiinaType.Body,
                                color = if (zoneOption == current) c.accent else c.ink,
                                modifier = Modifier.weight(1f),
                            )
                            if (zoneOption == current) {
                                Text("Current", style = ShiinaType.Caption, color = c.accent)
                            }
                        }
                    }
                }
                if (filtered.isEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "No zones match. Check the spelling or use this device's zone.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = c.ink) } },
    )
}
