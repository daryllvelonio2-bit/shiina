package com.example.shiina.task

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.example.shiina.capsule.CapsuleStateHolder
import com.example.shiina.core.agent.RunProgress
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.run.RunDeliveryIds
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.run.TaskChip
import com.example.shiina.core.safety.gate.ConfirmationCopy
import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.notifications.AppForeground

/**
 * P24/P31 — real task notifications for [TaskService].
 *
 * Shiina's `notifications/` package is a *reading* UI (NotificationCenter
 * reads other apps' notifications through the listener) and has no task
 * posting helper, so — as instructed — the posting lives here: genuine
 * NotificationCompat builds posted through NotificationManager, channels
 * created before first use (API 26+), ids/request codes per run slot
 * (Shiina's SLOT_STRIDE scheme, reduced).
 *
 * Buttons carry the run key ([TaskRun.key]) so a cancel/answer/confirm
 * intent only ever acts on its own run, and act through the service ->
 * TaskRunControl -> runner path. The RemoteInput reply action uses a
 * MUTABLE PendingIntent (system-filled input requires it, as in Shiina).
 */
class TaskNotifications(private val context: Context) {

    private val nm: NotificationManager? =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    // IMP-191: the conversation the user is actively viewing, and
    // whether Shiina is on screen at all, live in
    // [com.example.shiina.notifications.AppForeground] (single process
    // truth). This instance delegates there; the old instance field
    // shadowed the companion copy ChatScreen sets, so silence never
    // fired for TaskService's notifier.
    /** Whether a notification for [conversationId] should stay silent (user is viewing that chat). */
    fun isSilenced(conversationId: String?): Boolean =
        AppForeground.taskSilenced(conversationId, AppForeground.conversationId)

    /** IMP-191: group key shared by every task notification of this build. */
    fun groupKey(): String = GROUP_KEY

    fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = nm ?: return
        if (manager.getNotificationChannel(CHANNEL_PROGRESS) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_PROGRESS, "Task progress", NotificationManager.IMPORTANCE_LOW)
                    .apply { description = "Shows while a Shiina task is running or queued." }
            )
        }
        if (manager.getNotificationChannel(CHANNEL_ATTENTION) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ATTENTION, "Task needs you", NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = "A running task is waiting for your answer or confirmation." }
            )
        }
        if (manager.getNotificationChannel(CHANNEL_RESULT) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_RESULT, "Task results", NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = "A Shiina task finished (done, failed, or stopped)." }
            )
        }
    }

    fun progressId(run: TaskRun): Int = ID_PROGRESS_FIRST + run.slot
    fun attentionId(run: TaskRun): Int = ID_ATTENTION_FIRST + run.slot
    fun resultId(run: TaskRun): Int = ID_RESULT_FIRST + run.slot

    /** Notification used only to enter foreground before any run exists. */
    fun preparingNotification(): Notification = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
        .setSmallIcon(smallIcon())
        .setContentTitle("Shiina")
        .setContentText("Preparing task")
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(contentIntent())
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .build()

    fun progressNotification(
        run: TaskRun,
        state: TaskState?,
        activeCount: Int,
        queued: Boolean,
    ): Notification {
        val text = when {
            queued -> "Queued"
            state != null -> describeText(state)
            else -> "Preparing"
        }
        // P31: the collapsed line is core TaskChip's copy (waiting /
        // takeover / held states outrank running text; no stage is plumbed
        // into notifications, so running reads Preparing/Running). The
        // expanded big text keeps the detailed describeText above. Non-Ui
        // origins (channel runs, by their channelPeer) have no chip (null)
        // and keep the described text on both lines.
        val chip = if (queued) null else state?.let {
            TaskChip.chip(if (run.channelPeer != null) RunOrigin.Channel else RunOrigin.Ui, it)
        }
        val category = categoryOf(state, queued)
        val builder = NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(smallIcon())
            .setContentTitle(run.goal.take(MAX_TITLE_CHARS))
            .setContentText(chip ?: text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setGroup(unifiedGroupKey(channel = run.channelPeer != null))
            .setContentIntent(contentIntent(run, runId = run.runnerRunId, openTakeover = state is TaskState.WaitingTakeover))
        if (activeCount >= 2) builder.setSubText("$activeCount tasks running")
        if (state is TaskState.WaitingInput) {
            builder.addAction(replyAction(run, state.options, askId = run.runner?.activeAskId()))
        }
        builder.addAction(serviceAction(run, "Stop", TaskService.ACTION_CANCEL, REQUEST_CANCEL))
        return builder.build()
    }

    /**
     * IMP-191: unified group ("Shiina tasks") collapsing every task
     * notification in this build — progress/attention/result and channel
     * runs share ONE summary row (posted separately per category below),
     * so the shade never fragments into per-bucket husks on Home.
     */
    fun summaryNotification(counts: Map<String, Int>): Notification {
        val title = summaryTitle(counts)
        val body = summaryBody(counts)
        return NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(smallIcon())
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(summaryStyle(body, counts))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setGroup(GROUP_KEY)
            .setGroupSummary(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentIntent())
            .build()
    }

    private fun summaryStyle(body: String, counts: Map<String, Int>): NotificationCompat.InboxStyle {
        val style = NotificationCompat.InboxStyle().addLine(body)
        val detail = categoryLines(counts).joinToString("\n")
        if (detail.isNotBlank()) style.addLine(detail)
        return style
    }

    /** Back-compat: a bare running count (tests/callers without a snapshot). */
    fun summaryNotification(activeCount: Int): Notification =
        summaryNotification(mapOf(CATEGORY_RUNNING to activeCount))

    fun summaryId(): Int = ID_SUMMARY
    fun categorySummaryId(category: String): Int = ID_CATEGORY_SUMMARY_BASE + (category.hashCode() and 0x3FF)

    /**
     * IMP-191 per-category group summary: collapses one bucket
     * (running / needs-you / queued / result / channel) under one row.
     * Uses the same InboxStyle line shape as the overall summary.
     */
    fun categorySummaryNotification(category: String, count: Int): Notification =
        NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(smallIcon())
            .setContentTitle(categorySummaryTitle(category, count))
            .setContentText(categorySummaryBody(category, count))
            .setStyle(NotificationCompat.InboxStyle())
            .setGroup(unifiedGroupKey())
            .setGroupSummary(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentIntent())
            .build()

    /**
     * The "needs you" notification for states that wait on the user, or
     * null for every other state. WaitingTakeover gets only Stop here: the
     * takeover UI itself is chat-owned (chat/RunDetailPage.kt
     * InteractiveOperationScreen over ChatLoopRunner.manualControl), and this
     * notification carries no PendingIntent into it, so none is faked here.
     */
    fun attentionNotification(run: TaskRun, state: TaskState): Notification? {
        val category = categoryOf(state, queued = false)
        val (title, text) = when (state) {
            is TaskState.WaitingInput -> "Answer needed" to state.prompt
            is TaskState.WaitingConfirmation -> ConfirmationCopy.title(state.request) to confirmText(state)
            is TaskState.WaitingTakeover -> "Task needs you" to
                listOfNotNull(state.message.takeIf { it.isNotBlank() }, state.reason.takeIf { it.isNotBlank() })
                    .joinToString("\n")
            else -> return null
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_ATTENTION)
            .setSmallIcon(smallIcon())
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setOnlyAlertOnce(true)
            .setAutoCancel(false)
            .setGroup(unifiedGroupKey(channel = run.channelPeer != null))
            .setContentIntent(contentIntent(run, runId = run.runnerRunId, openTakeover = state is TaskState.WaitingTakeover))
        when (state) {
            is TaskState.WaitingInput -> builder.addAction(replyAction(run, state.options, askId = run.runner?.activeAskId()))
            is TaskState.WaitingConfirmation -> {
                val key = ConfirmationNotifier.requestKey(state)
                val askId = run.runner?.activeAskId()
                builder.addAction(confirmAction(run, "Allow once", key, approve = true, requestCodeOffset = REQUEST_CONFIRM_ONCE, askId = askId))
                // Task-wide grant, mirroring the chat card's rule
                // (ChatModels): only when the gate allows it for this
                // request, and never for money actions.
                if (state.taskWide && state.request.action != IrrevAction.pay) {
                    builder.addAction(confirmAction(run, "Allow for this task", key, approve = true, forTask = true, requestCodeOffset = REQUEST_CONFIRM_TASK, askId = askId))
                }
                builder.addAction(confirmAction(run, "Deny", key, approve = false, requestCodeOffset = REQUEST_CONFIRM_DENY, askId = askId))
            }
            else -> Unit
        }
        builder.addAction(serviceAction(run, "Stop", TaskService.ACTION_CANCEL, REQUEST_CANCEL))
        return builder.build()
    }

    /**
     * Terminal result notification (local runs; channel runs are delivered via
     * ResultDelivery). Returns true only when the notification was actually
     * posted — callers must not mark a result delivered on false.
     */
    fun postResult(run: TaskRun, state: TaskState): Boolean {
        val manager = nm ?: return false
        // IMP-191: silence-when-foreground — the user is looking at this
        // exact chat, so no result banner (the chat card already shows it).
        if (isSilenced(run.conversationId)) return true
        val category = categoryOf(state, queued = false)
        val text = describeText(state)
        val notification = NotificationCompat.Builder(context, CHANNEL_RESULT)
            .setSmallIcon(smallIcon())
            .setContentTitle(describeTitle(state))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setGroup(unifiedGroupKey(channel = run.channelPeer != null))
            .setContentIntent(contentIntent(run, runId = run.runnerRunId))
            // IMP-191 quick-reply on the result banner: the run is over,
            // so there is no live ask to answer; TaskService routes the
            // text into the run's conversation as a new turn (FollowUp).
            .addAction(replyAction(run, options = null, askId = null))
            .addAction(serviceAction(run, "Stop", TaskService.ACTION_CANCEL, REQUEST_CANCEL))
            .build()
        manager.notify(resultId(run), notification)
        return true
    }

    /**
     * IMP-191 verify: re-post the unified summary (and clear stale
     * category summaries) from a live-count snapshot. Called after a
     * run finishes/cancels so the group row never keeps showing
     * "running" for a terminal run, and after unregister when no runs
     * remain the caller cancels instead (see cancelRunNotifications).
     * No-op when nothing is left to show.
     */
    fun refreshSummary(counts: Map<String, Int>) {
        val manager = nm ?: return
        for (c in CATEGORIES) runCatching { manager.cancel(categorySummaryId(c)) }
        if (counts.values.sum() <= 0) {
            manager.cancel(summaryId())
            return
        }
        manager.notify(summaryId(), summaryNotification(counts))
    }

    fun postProgress(run: TaskRun, notification: Notification, activeCount: Int = 1) {
        postProgress(run, notification, categoryCounts = mapOf(CATEGORY_RUNNING to activeCount))
    }

    /**
     * IMP-191: post a child + refresh the unified summary and the
     * matching per-category summary, all in ONE group key so Home shows
     * a single "Shiina tasks" row. [categoryCounts] is the service's
     * snapshot of live runs by category (honest counts, not the child
     * count); when empty, the single running child is the count.
     */
    fun postProgress(
        run: TaskRun,
        notification: Notification,
        categoryCounts: Map<String, Int>,
        queued: Boolean = false,
    ) {
        // IMP-191: silenced while the user views this run's conversation.
        if (isSilenced(run.conversationId)) {
            nm?.cancel(progressId(run))
            return
        }
        nm?.notify(progressId(run), notification)
        val counts = categoryCounts.ifEmpty { mapOf(CATEGORY_RUNNING to 1) }
        // IMP-191 verify: ONE group summary owns GROUP_KEY. Category
        // summaries are no longer posted here — Android shows only the
        // last-posted summary per group, so posting both made the
        // per-bucket row hide the unified "N tasks" row (and vice versa).
        // Per-bucket detail still rides the unified summary's InboxStyle
        // (summaryNotification/categoryLines). Clear any stale category
        // summaries from older builds so they cannot linger as husks.
        nm?.notify(summaryId(), summaryNotification(counts))
        for (c in CATEGORIES) runCatching { nm?.cancel(categorySummaryId(c)) }
    }

    fun postAttention(run: TaskRun, notification: Notification?) {
        val manager = nm ?: return
        // IMP-191: attention banners are also silenced in the viewed chat
        // (confirmations/questions are answerable right there).
        if (notification != null && isSilenced(run.conversationId)) {
            manager.cancel(attentionId(run))
            return
        }
        if (notification == null) manager.cancel(attentionId(run)) else manager.notify(attentionId(run), notification)
    }

    /** IMP-191 verify: cancel only this run's children, keeping the unified summary for the runs that remain. */
    fun cancelProgressAndAttention(run: TaskRun) {
        val manager = nm ?: return
        manager.cancel(progressId(run))
        manager.cancel(attentionId(run))
    }

    fun cancelRunNotifications(run: TaskRun) {
        val manager = nm ?: return
        cancelProgressAndAttention(run)
        // IMP-191: with no runs left the summary goes too (callers that
        // still have runs re-post it on the next progress refresh).
        manager.cancel(summaryId())
        for (c in CATEGORIES) runCatching { manager.cancel(categorySummaryId(c)) }
    }

    /** Delivery id ResultDelivery would use for this run's result (core RunDeliveryIds). */
    fun resultDeliveryId(runKey: String): String = RunDeliveryIds.result(runKey)

    private fun serviceAction(
        run: TaskRun,
        title: String,
        action: String,
        requestCodeOffset: Int,
        confirmChoice: String? = null,
    ): NotificationCompat.Action {
        val intent = Intent(context, TaskService::class.java)
            .setAction(action)
            .putExtra(TaskService.EXTRA_RUN, run.key)
            .apply { if (confirmChoice != null) putExtra(TaskService.EXTRA_CONFIRM_CHOICE, confirmChoice) }
        val pending = PendingIntent.getService(
            context,
            run.slot * REQUEST_STRIDE + requestCodeOffset,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Action.Builder(0, title, pending).build()
    }

    /** Confirm button stamped with the request identity ([ConfirmationNotifier.EXTRA_REQUEST]
     *  + askId + unique data URI + CANCEL_CURRENT), so a tap on a superseded notification can
     *  never answer the next confirmation (Shiina stale-tap guard, IMP-129). */
    private fun confirmAction(
        run: TaskRun,
        title: String,
        requestKey: Int,
        approve: Boolean,
        forTask: Boolean = false,
        requestCodeOffset: Int,
        askId: String? = null,
    ): NotificationCompat.Action {
        val intent = Intent(context, TaskService::class.java)
            .setAction(TaskService.ACTION_CONFIRM)
            .setData(android.net.Uri.parse(ConfirmationNotifier.intentData(requestKey, approve, forTask, askId)))
            .putExtra(TaskService.EXTRA_RUN, run.key)
            .putExtra(TaskService.EXTRA_CONFIRM_CHOICE, if (!approve) "deny" else if (forTask) "task" else "once")
            .putExtra(ConfirmationNotifier.EXTRA_REQUEST, requestKey)
            .apply { if (askId != null) putExtra(ConfirmationNotifier.EXTRA_ASK_ID, askId) }
        val pending = PendingIntent.getService(
            context,
            run.slot * REQUEST_STRIDE + requestCodeOffset,
            intent,
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Action.Builder(0, title, pending).build()
    }

    private fun replyAction(run: TaskRun, options: List<String>?, askId: String? = null): NotificationCompat.Action {
        val input = RemoteInput.Builder(TaskService.KEY_REPLY)
            .setLabel("Reply")
            .apply { if (!options.isNullOrEmpty()) setChoices(options.toTypedArray()) }
            .build()
        val intent = Intent(context, TaskService::class.java)
            .setAction(TaskService.ACTION_ANSWER)
            .setData(android.net.Uri.parse(ConfirmationNotifier.replyData(askId)))
            .putExtra(TaskService.EXTRA_RUN, run.key)
            // IMP-191: carry the conversation so an orphan reply (finished
            // run) can still be persisted into its chat when no live run
            // remains to answer.
            .putExtra(TaskService.EXTRA_CONVERSATION, run.conversationId)
            .apply { if (askId != null) putExtra(ConfirmationNotifier.EXTRA_ASK_ID, askId) }
        val pending = PendingIntent.getService(
            context,
            run.slot * REQUEST_STRIDE + REQUEST_REPLY,
            intent,
            PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        return NotificationCompat.Action.Builder(0, "Reply", pending).addRemoteInput(input).build()
    }

    private fun contentIntent(run: TaskRun? = null, runId: String? = null, openTakeover: Boolean = false): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        val conversationId = run?.conversationId
        val intent = Intent(launch).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            // IMP-191: deep-link the tapping user into the run's conversation
            // (and IMP-188: a checkpoint resume is offered there).
            // IMP-084: also carry the run and, for a takeover wait, the
            // open-takeover flag so the tap lands on the live task itself;
            // summary rows (run == null) keep the plain conversation link.
            if (!conversationId.isNullOrBlank()) putExtra(TaskService.EXTRA_CONVERSATION, conversationId)
            if (!runId.isNullOrBlank()) putExtra(TaskService.EXTRA_RUN_ID, runId)
            if (openTakeover) putExtra(TaskService.EXTRA_OPEN_TAKEOVER, true)
        }
        return PendingIntent.getActivity(
            context, conversationId?.hashCode() ?: 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun smallIcon(): Int =
        context.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info

    /**
     * P31: confirmation wording delegates to [ConfirmationNotifier]
     * (Shiina parity); root confirmations are worded by core
     * ConfirmationCopy ("the whole phone") regardless of the app label.
     */
    private fun appLabel(pkg: String): String = ConfirmationNotifier.appLabel(context, pkg)

    /**
     * Expanded confirmation text (core ConfirmationCopy.detail): one
     * field per line, model-written fields sanitized by core. This is
     * the notification's big text; [describeText] carries the collapsed
     * one-line body.
     */
    private fun confirmText(state: TaskState.WaitingConfirmation): String =
        ConfirmationNotifier.detail(context, state.request)

    /** Body text for a state, from its real fields (ChatModels' progress mapping). */
    private fun describeText(state: TaskState): String = when (state) {
        TaskState.Idle -> ""
        is TaskState.Running -> {
            val progressText = when (val p = state.progress) {
                is RunProgress.Task -> p.display.takeIf { it.isNotBlank() }
                is RunProgress.Replay -> "Step ${p.step}/${p.total}"
                is RunProgress.Batch -> "Batch of ${p.steps} steps"
                is RunProgress.WaitingForApp -> "Waiting for ${p.app}"
                null -> null
            }
            // IMP-105: sub-status (batch drain / retry / switch) outranks the
            // outer label; the live preview stream still wins in the chat card.
            val subText = state.subStatus?.text?.takeIf { it.isNotBlank() }
            subText ?: progressText ?: state.narration?.takeIf { it.isNotBlank() }
            ?: state.reason?.takeIf { it.isNotBlank() }
            ?: state.note
        }
        is TaskState.Held -> state.reason.why.ifBlank { "Waiting" }
        is TaskState.WaitingTakeover -> state.message.ifBlank { state.reason }
        is TaskState.WaitingInput -> state.prompt
        is TaskState.WaitingConfirmation ->
            ConfirmationCopy.body(state.request, appLabel(state.request.app))
        is TaskState.Succeeded -> state.answer
        is TaskState.Failed -> state.reason
        TaskState.Cancelled -> "Stopped"
    }

    companion object {
        const val CHANNEL_PROGRESS = "shiina_task_progress"
        const val CHANNEL_ATTENTION = "shiina_task_attention"
        const val CHANNEL_RESULT = "shiina_task_result"

        /** IMP-191: shared group key for every task notification in this build. */
        const val GROUP_KEY = "com.example.shiina.TASKS"

        const val ID_PROGRESS_FIRST = 24_000
        const val ID_ATTENTION_FIRST = 25_000
        const val ID_RESULT_FIRST = 26_000
        const val ID_SUMMARY = 27_000
        const val ID_CATEGORY_SUMMARY_BASE = 27_100

        /** IMP-191 task categories (grouping buckets). */
        val CATEGORIES: List<String> = listOf(
            CATEGORY_RUNNING, CATEGORY_NEEDS_YOU, CATEGORY_QUEUED, CATEGORY_RESULT, CATEGORY_CHANNEL,
        )
        const val CATEGORY_RUNNING = "running"
        const val CATEGORY_NEEDS_YOU = "needs_you"
        const val CATEGORY_QUEUED = "queued"
        const val CATEGORY_RESULT = "result"
        const val CATEGORY_CHANNEL = "channel"

        /** IMP-191: pure category of a run state (unit-testable without Android). */
        fun categoryOf(state: TaskState?, queued: Boolean): String = when {
            queued -> CATEGORY_QUEUED
            state is TaskState.WaitingInput || state is TaskState.WaitingConfirmation ||
                state is TaskState.WaitingTakeover || state is TaskState.Held -> CATEGORY_NEEDS_YOU
            state is TaskState.Succeeded || state is TaskState.Failed || state is TaskState.Cancelled ->
                CATEGORY_RESULT
            else -> CATEGORY_RUNNING
        }

        fun groupKeyFor(category: String, channel: Boolean = false): String =
            if (channel) GROUP_KEY + "." + CATEGORY_CHANNEL else GROUP_KEY + "." + category

        /**
         * IMP-191 unified grouping: every task child (progress /
         * attention / result, channel or not) collapses under ONE summary
         * row keyed [GROUP_KEY]. Category summaries detail each bucket
         * inside that same group — they are not separate groups, or the
         * shade fragments into per-bucket husks.
         */
        fun unifiedGroupKey(channel: Boolean = false): String = GROUP_KEY

        /** Pure: honest per-category counts from a live-run snapshot. */
        fun categoryCounts(
            runs: List<Pair<TaskState?, Boolean>>,
        ): Map<String, Int> {
            val counts = mutableMapOf<String, Int>()
            for ((state, queued) in runs) {
                val c = categoryOf(state, queued)
                counts[c] = (counts[c] ?: 0) + 1
            }
            return counts
        }

        /** Unified summary title from a category-count snapshot. */
        fun summaryTitle(counts: Map<String, Int>): String {
            val total = counts.values.sum()
            val needs = counts[CATEGORY_NEEDS_YOU] ?: 0
            return when {
                needs == 1 -> "1 task needs you"
                needs > 1 -> "$needs tasks need you"
                total == 1 -> "1 task"
                total == 0 -> "Shiina tasks"
                else -> "$total tasks"
            }
        }

        /** Unified summary body: total + per-bucket detail, honest only. */
        fun summaryBody(counts: Map<String, Int>): String {
            val total = counts.values.sum()
            if (total == 0) return "No tasks"
            val parts = categoryLines(counts)
            val head = if (total == 1) "1 task" else "$total tasks"
            return if (parts.isEmpty()) head else "$head · ${parts.joinToString(", ")}"
        }

        /** One short line per non-empty bucket, in category order. */
        fun categoryLines(counts: Map<String, Int>): List<String> =
            CATEGORIES.mapNotNull { c ->
                val n = counts[c] ?: 0
                if (n <= 0) null else when (c) {
                    CATEGORY_RUNNING -> if (n == 1) "1 running" else "$n running"
                    CATEGORY_NEEDS_YOU -> if (n == 1) "1 needs you" else "$n need you"
                    CATEGORY_QUEUED -> if (n == 1) "1 queued" else "$n queued"
                    CATEGORY_RESULT -> if (n == 1) "1 result" else "$n results"
                    CATEGORY_CHANNEL -> if (n == 1) "1 channel task" else "$n channel tasks"
                    else -> if (n == 1) "1 task" else "$n tasks"
                }
            }

        fun categorySummaryTitle(category: String, count: Int): String = when (category) {
            CATEGORY_NEEDS_YOU -> if (count == 1) "Answer needed" else "$count tasks need you"
            CATEGORY_QUEUED -> if (count == 1) "1 task queued" else "$count tasks queued"
            CATEGORY_RESULT -> if (count == 1) "1 task result" else "$count task results"
            CATEGORY_CHANNEL -> "Channel tasks"
            else -> "Shiina tasks"
        }

        fun categorySummaryBody(category: String, count: Int): String =
            if (count == 1) "1 task" else "$count tasks"

        /** Re-export for callers that already read this (ChatScreen set it). */
        var foregroundConversationId: String?
            get() = AppForeground.conversationId
            set(v) { AppForeground.conversationId = v }

        private const val REQUEST_STRIDE = 10
        private const val REQUEST_CANCEL = 2
        private const val REQUEST_REPLY = 6
        private const val REQUEST_CONFIRM_ONCE = 7
        private const val REQUEST_CONFIRM_DENY = 8
        private const val REQUEST_CONFIRM_TASK = 9
        private const val MAX_TITLE_CHARS = 60

        /** IMP-191 pure helpers (unit-testable without Android). Delegates to AppForeground. */
        fun isSilenced(conversationId: String?, foregroundId: String?): Boolean =
            AppForeground.taskSilenced(conversationId, foregroundId)

        fun shouldPost(conversationId: String?, foregroundId: String?, posted: Boolean): Boolean =
            AppForeground.shouldPostTask(conversationId, foregroundId, posted)

        fun describeTitle(state: TaskState): String = when (state) {
            TaskState.Idle -> "Task"
            is TaskState.Running -> "Task running"
            is TaskState.Held -> "Task held"
            is TaskState.WaitingTakeover -> "Your turn"
            is TaskState.WaitingInput -> "Answer needed"
            is TaskState.WaitingConfirmation -> "Confirm action"
            is TaskState.Succeeded -> "done"
            is TaskState.Failed -> "Task failed"
            TaskState.Cancelled -> "Task stopped"
        }
    }
}
