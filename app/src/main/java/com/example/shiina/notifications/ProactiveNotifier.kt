package com.example.shiina.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.example.shiina.MainActivity
import com.example.shiina.chat.ConversationStore
import com.example.shiina.core.agent.DeskTurn
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.proactive.NoticeHint
import com.example.shiina.core.proactive.NoticeRecord
import com.example.shiina.diagnostics.DiagLog
import com.example.shiina.task.FollowUpHostGlue
import com.example.shiina.task.TaskService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * IMP-191: proactive poster + quick-reply receiver.
 *
 * Posts one grouped shade entry per source app for the hints the
 * triage runner flagged ("worth reminding"), instead of leaving the
 * only proactive surface as the in-app capsule count. Children share
 * group `shiina.proactive.<package>`; a summary per package collapses
 * them. Each child carries a RemoteInput quick-reply action ("Reply
 * to Shiina") plus an "Open" action into the hint talk, reusing the
 * existing [NoticeTalks] / [ProactiveRuntime.openHintTalk] path.
 *
 * Silence rule (goal): while Shiina itself is in the foreground
 * ([AppForeground.appInForeground]) nothing is posted — the capsule
 * count and hint talk already show the same items. Records are NOT
 * dropped: posting is retried on the next sync/refresh, and the inbox
 * remains the source of truth.
 *
 * Quick-reply: the receiver appends the typed text as a user turn in
 * today's hint talk and persists it as the next task of that
 * conversation through the existing follow-up queue
 * ([FollowUpHostGlue.defer] over `task/follow-ups.json`, drained by
 * TaskService on next foreground). It never calls a model itself and
 * never claims a reply was generated — the stored turn is the pending
 * user words, which is exactly what a chat send persists before its
 * run starts.
 */
object ProactiveNotifier {

    const val CHANNEL_ID = "shiina_proactive"
    const val GROUP_PREFIX = "com.example.shiina.PROACTIVE."
    const val EXTRA_PACKAGE = "proactive_package"
    const val KEY_REPLY = "proactive_reply"
    const val ACTION_REPLY = "com.example.shiina.notifications.PROACTIVE_REPLY"
    const val ACTION_OPEN_HINTS = "com.example.shiina.notifications.PROACTIVE_OPEN"

    const val TAG = "ShiinaProactiveNotify"
    const val MAX_REPLY_CHARS = 500
    private const val REQUEST_REPLY_BASE = 61_000
    private const val REQUEST_OPEN_BASE = 62_000
    private const val SUMMARY_BASE = 63_000
    private const val CHILD_BASE = 64_000
    private const val MOD = 8_000

    /** Stable shade id for [key] (Android ids are global; keep ranges disjoint from task ids). */
    fun childId(key: String): Int = CHILD_BASE + (key.hashCode() and (MOD - 1))

    /** Stable shade id of the per-package summary for [pkg]. */
    fun summaryId(pkg: String): Int = SUMMARY_BASE + (pkg.hashCode() and (MOD - 1))

    /** Group key shared by every proactive child of [pkg]. */
    fun groupKey(pkg: String): String = GROUP_PREFIX + pkg

    /** Category bucket for [record]: messaging first, then category, then misc. Pure, testable. */
    fun bucket(record: NoticeRecord): String = when {
        record.conversation || record.messages.isNotEmpty() -> "message"
        !record.category.isNullOrBlank() -> record.category!!
        else -> "misc"
    }

    /** Group key used when a bucket summary is wanted; package group is primary. */
    fun bucketSummaryText(pkg: String, count: Int): String =
        if (count == 1) "1 notice from $pkg" else "$count notices from $pkg"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val app = context.applicationContext
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Proactive notices", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = "Flagged notifications from other apps, grouped by app." }
            )
        }
    }

    /**
     * Post (or refresh) grouped banners for [hints]. Returns the number
     * of children silenced because Shiina is foregrounded; zero when
     * everything posted. A silenced refresh cancels nothing already in
     * the shade — it simply does not add noise while the user watches.
     */
    fun postAll(context: Context, hints: List<NoticeHint>): Int {
        if (hints.isEmpty()) return 0
        if (AppForeground.appInForeground) {
            DiagLog.record(TAG, "foreground: ${hints.size} proactive hint(s) kept in-app, no banner posted")
            return hints.size
        }
        val app = context.applicationContext
        ensureChannels(app)
        val manager = app.getSystemService(NotificationManager::class.java) ?: return hints.size
        val pending = NotificationManagerCompat.from(app)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                app, android.Manifest.permission.POST_NOTIFICATIONS,
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            DiagLog.record(TAG, "POST_NOTIFICATIONS not granted; ${hints.size} hint(s) stay in-app only")
            return hints.size
        }
        // IMP-191 verify: track posted rows for stale reconciliation
        // even when postAll is called directly (not via postHints).
        postedChildren = postedChildren + hints.associate { it.key to it.packageName }
        val byPkg = hints.groupBy { it.packageName }
        for ((pkg, items) in byPkg) {
            val label = appLabel(app, pkg)
            for (hint in items) {
                manager.notify(childId(hint.key), childNotification(app, pkg, label, hint))
            }
            runCatching { pending.notify(summaryId(pkg), summaryNotification(app, pkg, label, items.size)) }
                .onFailure { DiagLog.warn(TAG, "proactive summary post failed for $pkg", it) }
        }
        return 0
    }

    /** Group unseen hints by source package, preserving first-seen order. */
    fun groupByPackage(hints: List<NoticeHint>): List<Pair<String, List<NoticeHint>>> =
        hints.filter { !it.seen }.groupBy { it.packageName }.map { it.key to it.value }

    fun summaryTitle(label: String, count: Int): String =
        if (count == 1) "1 new notice from $label" else "$count new notices from $label"

    /** Summary body: the grouped app + honest child count (no model text). */
    fun summaryBody(label: String, count: Int): String =
        if (count == 1) "1 new notice from $label" else "$count new notices from $label"

    fun shouldPostHints(appInForeground: Boolean, unseenCount: Int): Boolean =
        !appInForeground && unseenCount > 0

    fun cleanReplyText(text: String?): String =
        text?.trim().orEmpty().take(MAX_REPLY_CHARS)

    fun replyIntentKey(pkg: String): String = pkg.take(64)

    /**
     * IMP-191 verify: pure stale-reconciliation plan. [previouslyPosted]
     * is the set of (key -> pkg) the shade currently shows; [fresh] is
     * the current hint list. Returns (keys to cancel, pkgs whose summary
     * to cancel): a child is stale when its key is gone or now seen; a
     * summary is stale when its package has no unseen hint left.
     */
    fun stalePlan(
        previouslyPosted: Map<String, String>,
        fresh: List<NoticeHint>,
    ): Pair<List<String>, List<String>> {
        val freshKeys = fresh.filter { !it.seen }.map { it.key }.toSet()
        val freshPkgs = fresh.filter { !it.seen }.map { it.packageName }.toSet()
        val cancelKeys = previouslyPosted.keys.filter { it !in freshKeys }
        val cancelPkgs = previouslyPosted.values.toSet().filter { it !in freshPkgs }
        return cancelKeys to cancelPkgs
    }

    /** Shade rows this process has posted (key -> pkg), for stale reconciliation. */
    @Volatile private var postedChildren: Map<String, String> = emptyMap()

    /** Runtime entry point: post unseen flagged hints, silenced while foregrounded. */
    fun postHints(context: Context, hints: List<NoticeHint>, unseenCount: Int = hints.count { !it.seen }) {
        // IMP-191 verify: reconcile stale shade rows on EVERY refresh —
        // including foreground-silenced and empty refreshes — or a hint
        // that became seen/dismissed keeps its banner forever next to a
        // husk summary. Cancellation is not a banner: it never wakes
        // the user, so it runs even while silenced.
        val fresh = hints.filter { !it.seen }
        val (cancelKeys, cancelPkgs) = stalePlan(postedChildren, hints)
        if (cancelKeys.isNotEmpty() || cancelPkgs.isNotEmpty()) {
            val manager = context.applicationContext
                .getSystemService(NotificationManager::class.java)
            cancelKeys.forEach { manager?.cancel(childId(it)) }
            cancelPkgs.forEach { manager?.cancel(summaryId(it)) }
            postedChildren = postedChildren - cancelKeys.toSet()
        }
        if (!shouldPostHints(AppForeground.appInForeground, unseenCount)) return
        // postAll records the rows it actually posts (it re-checks
        // foreground/permission and may no-op), so the next refresh
        // reconciles against what the shade really shows.
        postAll(context, fresh)
    }

    /** Forget one posted row without touching the shade (receiver bookkeeping). */
    fun forgetPosted(key: String, pkg: String) {
        if (postedChildren[key] == pkg) postedChildren = postedChildren - key
    }

    /** Currently tracked posted rows (key -> pkg); test seam. */
    fun postedSnapshot(): Map<String, String> = postedChildren

    /** Drop the banner children+summary of one hint key/package (hint seen or dismissed). */
    fun cancel(context: Context, pkg: String, key: String) {
        val manager = context.applicationContext
            .getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(childId(key))
        manager.cancel(summaryId(pkg))
        postedChildren = postedChildren - key
    }

    /**
     * IMP-191: cancel one package's whole group (children of [keys] +
     * summary) — used on refresh when the package no longer has unseen
     * hints, so stale children do not linger next to an empty husk.
     */
    fun clearPackage(context: Context, pkg: String, keys: List<String>) {
        val manager = context.applicationContext
            .getSystemService(NotificationManager::class.java) ?: return
        keys.forEach { manager.cancel(childId(it)) }
        manager.cancel(summaryId(pkg))
        val drop = keys.toSet()
        postedChildren = postedChildren.filterKeys { it !in drop }
    }

    private fun childNotification(app: Context, pkg: String, label: String, hint: NoticeHint): Notification {
        val title = hint.title.ifBlank { label }
        val body = hint.text.ifBlank { hint.reason }
        val group = groupKey(pkg)
        return NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(smallIcon(app))
            .setContentTitle(title)
            .setContentText(body.take(140))
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setGroup(group)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(openPending(app, pkg))
            .addAction(replyAction(app, pkg, hint.key))
            .addAction(openAction(app, pkg))
            .build()
    }

    private fun summaryNotification(app: Context, pkg: String, label: String, count: Int): Notification =
        NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(smallIcon(app))
            .setContentTitle(summaryTitle(label, count))
            .setContentText(summaryBody(label, count))
            .setAutoCancel(true)
            .setGroup(groupKey(pkg))
            .setGroupSummary(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(openPending(app, pkg))
            .setStyle(NotificationCompat.InboxStyle()
                .addLine(summaryBody(label, count))
                .setSummaryText("Proactive notices"))
            .build()

    private fun openPending(app: Context, pkg: String): PendingIntent {
        val intent = Intent(app, ProactiveReplyReceiver::class.java)
            .setAction(ACTION_OPEN_HINTS)
            .putExtra(EXTRA_PACKAGE, pkg)
        return PendingIntent.getBroadcast(
            app, REQUEST_OPEN_BASE + (pkg.hashCode() and (MOD - 1)), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun openAction(app: Context, pkg: String): NotificationCompat.Action =
        NotificationCompat.Action.Builder(0, "Open", openPending(app, pkg)).build()

    private fun replyAction(app: Context, pkg: String, key: String): NotificationCompat.Action {
        // RemoteInput must write into the intent, so the PendingIntent is
        // MUTABLE (same contract as the task reply action).
        val input = RemoteInput.Builder(KEY_REPLY)
            .setLabel("Reply to Shiina")
            .build()
        val intent = Intent(app, ProactiveReplyReceiver::class.java)
            .setAction(ACTION_REPLY)
            .putExtra(EXTRA_PACKAGE, pkg)
            .setData(android.net.Uri.parse("shiina-proactive://reply/$key"))
        val pending = PendingIntent.getBroadcast(
            app, REQUEST_REPLY_BASE + (key.hashCode() and (MOD - 1)), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        return NotificationCompat.Action.Builder(0, "Reply", pending).addRemoteInput(input).build()
    }

    private fun smallIcon(app: Context): Int =
        app.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info

    private fun appLabel(app: Context, pkg: String): String = runCatching {
        val pm = app.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString().ifBlank { pkg }
    }.getOrDefault(pkg)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Persist one quick-reply: appends the user turn to today's hint
     * talk (creating it when needed) and defers it as the next task of
     * that conversation, then asks TaskService to drain when able.
     * Returns true only when both writes landed.
     */
    fun submitReply(app: Context, pkg: String, text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return false
        val ctx = app.applicationContext
        val now = System.currentTimeMillis()
        val hintId = runCatching {
            val talks = NoticeTalks(ctx)
            val existing = talks.today(now)
            val id = existing ?: ConversationStore.of(ctx).create(title = "Notices", atMs = now).id
            val appended = ConversationStore.of(ctx).appendTurn(
                id,
                Turn(trimmed, "", DeskTurn.STATUS, runId = null, atMs = now),
                now,
            )
            if (!appended) return@runCatching null
            if (existing == null) {
                runCatching {
                    ProactivePrefs(ctx).hintTalk = id to
                        java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.systemDefault())
                            .toLocalDate().toEpochDay()
                }
            }
            id
        }.getOrNull() ?: return false
        val deferred = runCatching {
            // IMP-191: reuse the live glue TaskService built (a second
            // queue over the same file would diverge in memory). Cold
            // process (no glue yet): the turn above is already stored;
            // the next resume drain picks follow-ups up once the
            // service registers its glue, so report honestly below.
            val glue = com.example.shiina.task.TaskService.liveGlue
                ?: return@runCatching false
            glue.defer(trimmed, hintId, id = UUID.randomUUID().toString())
        }.getOrDefault(false)
        if (!deferred) {
            DiagLog.warn(TAG, "quick-reply turn stored but follow-up defer failed for $hintId")
            return false
        }
        runCatching { TaskService.drainFollowUps(ctx, hintId) }
        DiagLog.record(TAG, "quick-reply stored for pkg=$pkg conversation=$hintId chars=${trimmed.length}")
        return true
    }

    internal fun submitAsync(app: Context, pkg: String, text: String) {
        scope.launch { submitReply(app, pkg, text) }
    }
}

/**
 * Manifest receiver for proactive quick-replies and hint opens.
 * OPEN: forwards to MainActivity (its PendingIntents consumer opens
 * the hint talk). REPLY: reads the RemoteInput text and persists it
 * through [ProactiveNotifier.submitReply]; no model call here.
 */
class ProactiveReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext
        when (intent?.action) {
            ProactiveNotifier.ACTION_REPLY -> {
                val pkg = intent.getStringExtra(ProactiveNotifier.EXTRA_PACKAGE).orEmpty()
                val raw = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(ProactiveNotifier.KEY_REPLY)?.toString().orEmpty()
                val text = ProactiveNotifier.cleanReplyText(raw)
                if (text.isNotBlank()) {
                    ProactiveNotifier.submitAsync(app, pkg, text)
                    // Cancel the answered child too (the intent data
                    // carries its hint key); without this a stale child
                    // would linger next to the summary husk.
                    val key = intent.data?.lastPathSegment
                    if (!key.isNullOrBlank()) {
                        NotificationManagerCompat.from(app).cancel(ProactiveNotifier.childId(key))
                        ProactiveNotifier.forgetPosted(key, pkg)
                    }
                    NotificationManagerCompat.from(app).cancelAllProactiveChildren(pkg)
                }
            }
            ProactiveNotifier.ACTION_OPEN_HINTS -> {
                val launch = app.packageManager.getLaunchIntentForPackage(app.packageName)
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    runCatching { app.startActivity(launch) }
                        .onFailure { DiagLog.warn(ProactiveNotifier.TAG, "open-hints launch failed", it) }
                }
            }
        }
    }
}

private fun NotificationManagerCompat.cancelAllProactiveChildren(pkg: String) {
    // Summary id is stable; children are cancelled by the runtime when
    // their hints are marked seen. Cancel the summary here so the
    // shade does not keep an empty group husk after a reply.
    cancel(ProactiveNotifier.summaryId(pkg))
}
