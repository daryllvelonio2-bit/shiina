package com.example.shiina.notifications

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.example.shiina.a11y.ShiinaNotificationListener
import com.example.shiina.core.model.usage.ProactiveBudget
import com.example.shiina.core.proactive.CatchUp
import com.example.shiina.core.proactive.LiveUpdates
import com.example.shiina.core.proactive.NoticeDedup
import com.example.shiina.core.proactive.NoticeFilter
import com.example.shiina.core.proactive.NoticeHints
import com.example.shiina.core.proactive.NoticeInbox
import com.example.shiina.core.proactive.NoticeRecord
import com.example.shiina.core.proactive.NoticeShapes
import com.example.shiina.core.proactive.TriageConsent
import com.example.shiina.core.proactive.TriageTarget
import com.example.shiina.diagnostics.DiagLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * P191/P193 app-side proactive runtime (Shiina `ProactiveRuntime` structure,
 * LearnRunner omitted — see below). One serial coroutine
 * (`limitedParallelism(1)`) owns ingest; the listener service only posts
 * into it. Screen-off/locked means: stop reading, note the lock time, ask
 * the system to unbind the listener; unlock rebinds and catch-up admits
 * what is still in the shade. Switching off deletes everything read:
 * inbox, triage results, dedup table, hints (P193 off-state cleanup).
 *
 * Retained/not-owned pieces, named exactly for the host:
 * - The encrypted 2-day journal + digests (`NoticeJournal` persistence,
 *   LearnRunner) are NOT wired here. P192 already shipped its honest empty
 *   UI against `DigestPool`/`ContactPool`; the journal writer belongs with
 *   that wave. Ingest still calls [onAdmitted] for admitted records so the
 *   host can journal them without re-walking the pipeline.
 * - `ListenerGrant` helper authorization (shell command) is not called
 *   here; the Notifications page already links the system grant page.
 * - Light-model role: [TriageHooks] is built by the host from
 *   ProviderModelFactory; with no light role persisted, target = main pick
 *   or null (gate NoModel says so).
 * - P193 diagnostics producer (wave 11J): triage log lines now go to
 *   DiagLog as `proactive_triage` events ONLY when the persisted
 *   diagnostics-log switch (`SettingsPrefs.getDiagnosticsLog`) is on —
 *   previously they went to logcat unconditionally and the switch gated
 *   nothing. Lines carry result class + counts only, never text (the
 *   TriageRunner contract), so the diag screen's "Diagnostics log On/Off"
 *   row is now truthful. The ProactiveDiag page itself lives in
 *   settings2/ProactiveRoots.kt (not owned here) and reads this runtime.
 * - P193 sensitive inference: TriageRunner/core never produce health/
 *   finance/etc. inferences (no LearnRunner exists to produce them), so
 *   "never kept" holds by construction — there is no filter to bypass.
 *
 * The switch is [SettingsPrefs.getReadNotifications] (existing persisted
 * flag). This class owns its transitions: [start] at process start when on,
 * [setEnabled] from the settings toggle (host calls both).
 */
class ProactiveRuntime(
    context: Context,
    private val hooks: TriageHooks,
    // IMP-156: blocked-apps source read fresh per record (the P104 App
    // Access store). Defaults to the AppAccessStore read; tests inject a
    // fixed set. This replaces the old hardcoded emptySet() gate.
    private val blockedApps: () -> Set<String> = {
        runCatching { com.example.shiina.settings.AppAccessStore.state(context.applicationContext).blocked }
            .getOrDefault(emptySet())
    },
) {
    private val app = context.applicationContext
    val prefs = ProactivePrefs(app)
    val allowed = NoticeAllowStore(NoticeAllowStore.fileIn(app.filesDir))

    init { AllowEdits.replay(allowed, prefs) }

    private val keyguard = app.getSystemService(KeyguardManager::class.java)
    private val component = ComponentName(app, ShiinaNotificationListener::class.java)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))

    val inbox = NoticeInbox()
    private val dedup: NoticeDedup = NoticeDedup.decode(prefs.dedup)
    private val live = LiveUpdates()

    private val _enabled = MutableStateFlow(false)
    /** Master switch as this runtime sees it (persisted flag AND watching). */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** Journal seam: called with each admitted (sanitized, shaped) record + its new messages. */
    @Volatile var onAdmitted: ((NoticeRecord, List<com.example.shiina.core.proactive.NoticeMessage>) -> Unit)? = null

    private val triage = TriageRunner(
        inbox, hooks,
        on = { _enabled.value },
        consent = ::consentNow,
        budgetLimit = { ProactiveBudget.DEFAULT_DAILY_LIMIT },
        language = ::triageLanguage,
        // P193 diag producer: counts-only lines -> DiagLog, gated on the
        // persisted diagnostics-log switch (device debug logcat is not
        // written here: warnings/errors go through the one M32 logger).
        log = { line ->
            if (runCatching {
                    com.example.shiina.settings.SettingsPrefs.getDiagnosticsLog(app)
                }.getOrDefault(false)
            ) {
                DiagLog.record("proactive_triage", line.take(400))
            }
        },
    )
    val triageState: StateFlow<TriageState> = triage.state

    private val _appsAuto = MutableStateFlow(prefs.appsAuto)
    val appsAuto: StateFlow<Boolean> = _appsAuto.asStateFlow()

    private val hintBoard = NoticeHints()
    /** Flagged (Surface), still-in-inbox hints; [NoticeHints.State.unseen] is the capsule count. */
    val hints: StateFlow<NoticeHints.State> = hintBoard.state

    private val talks = NoticeTalks(app)

    @Volatile private var service: ShiinaNotificationListener? = null
    private val connected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = connected.asStateFlow()

    private var watching: Job? = null
    private var receiver: BroadcastReceiver? = null
    private var reconnecting: Job? = null
    @Volatile private var screenOn = true

    init {
        ShiinaNotificationListener.current()?.let {
            service = it
            connected.value = true
        }
        scope.launch {
            combine(inbox.state, triage.state, _enabled) { box, t, on -> Triple(box.records, t.marks, on) }
                .collect { (records, marks, on) -> hintBoard.sync(records, marks, on) }
        }
        // IMP-191: post flagged hints as grouped shade notifications with
        // inline quick-reply, silenced while Shiina is foregrounded.
        // The collector runs for the runtime lifetime; the poster itself
        // decides silence, grouping and de-duplication by notification id.
        scope.launch {
            hints.collect { st -> ProactiveNotifier.postHints(app, st.list, st.unseen) }
        }
    }

    // ---------------------------------------------------------------- switch

    private fun wanted(): Boolean = runCatching { com.example.shiina.settings.SettingsPrefs.getReadNotifications(app) }.getOrDefault(false)

    /** Process start: call once when the persisted flag is on (host does this in ShiinaApplication). */
    fun start() {
        val on = wanted()
        _enabled.value = on
        if (on) scope.launch { begin() }
    }

    /**
     * The one switch entry (settings toggle calls this after persisting the
     * flag... actually it calls this INSTEAD: this persists via the same
     * SettingsPrefs write so page and runtime never disagree).
     * On: preselect apps, stamp enabled-at (backlog before this is never
     * admitted), watch. Off (P193 cleanup): stop watching, unbind, clear
     * inbox/triage/hints/dedup/live and the persisted dedup table.
     */
    fun setEnabled(on: Boolean) {
        runCatching { com.example.shiina.settings.SettingsPrefs.setReadNotifications(app, on) }
        if (on) preselectApps()
        _enabled.value = on
        scope.launch {
            if (on) {
                prefs.enabledAtMs = System.currentTimeMillis()
                mirrorWatermarks()
                begin()
            } else {
                end()
                unbind()
                inbox.clear()
                triage.clear()
                hintBoard.sync(emptyList(), emptyMap(), triageOn = false)
                dedup.clear()
                live.clear()
                prefs.clearDedup()
            }
        }
    }

    /** Keeps the P192 catch-up UI's watermarks file truthful (it only reads). */
    private fun mirrorWatermarks() {
        runCatching {
            CatchUpWatermarksStore.save(
                app,
                CatchUpWatermarks(enabledAtMs = prefs.enabledAtMs, lastLockedAtMs = prefs.lastLockedAtMs),
            )
        }
    }

    fun authorized(): Boolean = runCatching {
        app.getSystemService(android.app.NotificationManager::class.java)
            .isNotificationListenerAccessGranted(component)
    }.getOrDefault(false)

    private fun consentNow(): TriageConsent? =
        if (_enabled.value) hooks.target()?.let(TriageConsent::of) else null

    fun triageTarget(): TriageTarget? = hooks.target()

    fun retryTriage() { scope.launch { triage.retryFailed() } }

    fun triageUsage(): Pair<Long, Long> = hooks.tokensToday() to hooks.callsToday()

    fun usageVersion(): StateFlow<Long> = hooks.usageVersion

    private fun triageLanguage(): String {
        val locale = app.resources.configuration.locales[0] ?: Locale.ENGLISH
        return classifierLanguage(locale)
    }

    // ------------------------------------------------------------------ apps

    /**
     * User checked/unchecked an app (ProactiveApps page): reading follows
     * immediately; unchecking also drops what was already taken. Returns
     * whether the list was saved (page prompts a re-pick when false).
     */
    fun setAppReading(packageName: String, read: Boolean): Boolean {
        prefs.setAppsEditedAndAuto(edited = true, auto = false)
        _appsAuto.value = false
        val saved = AllowEdits.set(allowed, prefs, packageName, read)
        if (!saved && read) return false
        scope.launch {
            if (!read) {
                inbox.removePackages { it != packageName }
                triage.dropApps { it != packageName }
            } else {
                triage.poke()
            }
        }
        return saved
    }

    private fun preselectApps() {
        val sms = runCatching { Telephony.Sms.getDefaultSmsPackage(app) }.getOrNull()
        val picked = AppAutoPick.onEnable(prefs.appsEdited, allowed.current(), sms) ?: return
        prefs.appsAuto = true
        _appsAuto.value = true
        picked.forEach { allowed.setAllowed(it, true) }
    }

    private fun autoPick(sbn: StatusBarNotification, pkg: String) {
        if (!_appsAuto.value || pkg in allowed.current()) return
        if (AppAutoPick.adds(true, pkg, allowed.current(), NoticeMapper.isMessage(sbn))) {
            allowed.setAllowed(pkg, true)
        }
    }

    // ------------------------------------------------------------ hint talk

    // ---------------------------------------------------------- notification rules (IMP-156)

    /**
     * IMP-156: the persisted notification rules that gate ingest. Re-read
     * from [NotificationRulesStore] on every candidate record so edits in
     * the Read-notifications page take effect without a restart (the store
     * is a plain JSON file read — cheap next to the record shaping).
     * Enforced by [passesNotificationRules] below (via
     * [ProactiveRulesGate]): muted packages and keywords never even
     * shape a record, and quiet hours mute arrivals inside the window.
     */
    private fun notificationRules(): NotificationRules =
        runCatching { NotificationRulesStore.load(app) }.getOrDefault(NotificationRules())

    /**
     * IMP-156 pure half of the ingest gate: false when [pkg] is muted by
     * [rules], matches a muted keyword in [title]/[text], or the posted
     * time [postedAtMs] falls in quiet hours. Mirrors the read-model's
     * `passes` semantics (quiet hours test the POST time, not now —
     * a notification that arrived during the window stays muted even
     * after it ends) without the now-check, which only made sense for
     * display filtering. Delegates to [ProactiveRulesGate] so the JVM
     * tests pin the exact logic ingest runs.
     */
    internal fun passesNotificationRules(
        pkg: String,
        title: String,
        text: String,
        postedAtMs: Long,
        rules: NotificationRules,
    ): Boolean = ProactiveRulesGate.passes(pkg, title, text, postedAtMs, rules)

    /**
     * Capsule/notification tap on flagged items: writes ONE Shiina message
     * with the unseen hints into today's talk conversation and returns its
     * id for the host to open. No model call. Null when nothing is unseen
     * and no talk exists yet (or the write failed — hints stay unseen then).
     */
    suspend fun openHintTalk(): String? {
        val now = System.currentTimeMillis()
        return try {
            talks.open(hintBoard, now) { fresh ->
                com.example.shiina.core.proactive.NoticeTalk.compose(
                    fresh.map { talkItem(it, now) },
                    talkCopy(),
                )?.let { composed ->
                    NoticeTalks.Draft(
                        composed.text,
                        "Notices · ${java.text.SimpleDateFormat("d MMM", Locale.ENGLISH).format(java.util.Date(now))}",
                        composed.shown,
                    )
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            DiagLog.warn(TAG, "could not open the notice talk: ${e.javaClass.simpleName}")
            null
        }
    }

    /** Today's hint-talk conversation id, when one was already opened. */
    fun hintTalkToday(): String? = talks.today(System.currentTimeMillis())

    private fun talkItem(h: com.example.shiina.core.proactive.NoticeHint, now: Long) =
        com.example.shiina.core.proactive.NoticeTalk.Item(
            app = appLabel(h.packageName),
            time = sameDayTime(h.postedAtMs, now),
            title = h.title, text = h.text, reason = h.reason,
        )

    private fun talkCopy() = com.example.shiina.core.proactive.NoticeTalk.Copy(
        intro = { n -> "Things from your notifications worth a look ($n):" },
        reason = { r -> "Why: $r" },
        more = { n -> "…and $n more — open this again to see them." },
        outro = "Reply here if you want me to act on any of these.",
    )

    private fun appLabel(pkg: String): String = runCatching {
        val pm = app.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun sameDayTime(atMs: Long, nowMs: Long): String {
        val zone = ZoneId.systemDefault()
        val at = Instant.ofEpochMilli(atMs).atZone(zone)
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val fmt = if (at.toLocalDate() == now.toLocalDate()) TIME_FMT else DAY_TIME_FMT
        return fmt.format(at)
    }

    // ------------------------------------------------------- listener hooks

    /** Listener connected (called by ShiinaNotificationListener via [ShiinaProactiveBridge]). */
    internal fun onConnected(s: ShiinaNotificationListener) = scope.launch {
        service = s
        connected.value = true
        // IMP-031: a (re)connect can land while the keyguard flipped with
        // no broadcast seen (e.g. rebind after lock) — refresh before the
        // lock decision so lockedState never lags the decision. One read
        // drives both the published state and the branch below, so the
        // two can never disagree.
        val lockedNow = readLocked()
        lockedState.value = lockedNow
        if (watching == null) {
            unbind()
            return@launch
        }
        if (lockedNow) {
            noteLocked()
            unbind()
        } else {
            catchUp(s)
        }
    }

    internal fun onDisconnected(s: ShiinaNotificationListener) = scope.launch {
        if (service === s) {
            service = null
            connected.value = false
        }
    }

    internal fun onPosted(sbn: StatusBarNotification) = scope.launch {
        if (watching == null) return@launch
        // IMP-031: a post while the keyguard flipped mid-watch (no
        // broadcast processed yet) must not leave lockedState stale.
        // One read drives both the published state and the branch.
        val lockedNow = readLocked()
        lockedState.value = lockedNow
        if (lockedNow) {
            noteLocked()
            return@launch
        }
        ingest(sbn)
    }

    internal fun onRemoved(key: String) = scope.launch {
        if (watching == null) return@launch
        hintBoard.dismissed(key)
        inbox.remove(key)
        live.ended(key)
    }

    // ---------------------------------------------------------------- intern

    private fun readLocked(): Boolean {
        val km = keyguard
        val locked = (km?.isKeyguardLocked == true) || !screenOn
        return locked
    }

    private fun noteLocked() {
        prefs.lastLockedAtMs = System.currentTimeMillis()
        mirrorWatermarks()
    }

    private fun begin() {
        if (watching != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                scope.launch {
                    // IMP-031: a broadcast queued just before end() can land
                    // here after `watching` was cancelled — drop it so off
                    // stays off. Otherwise the broadcast IS the lock
                    // transition: set the screenOn latch from this intent
                    // alone (SCREEN_OFF -> off; SCREEN_ON/USER_PRESENT ->
                    // on), then one readLocked() refreshes lockedState and
                    // drives the branch, so triage.watch re-evaluates at
                    // once (no 2s poll needed to notice).
                    if (watching == null) return@launch
                    screenOn = intent.action != Intent.ACTION_SCREEN_OFF
                    val lockedNow = readLocked()
                    lockedState.value = lockedNow
                    if (lockedNow) {
                        triage.poke() // locked: runner cancels in-flight, batch stays pending
                        noteLocked()
                        unbind()
                    } else {
                        triage.poke()
                        val s = service
                        if (s != null && connected.value) catchUp(s) else rebind()
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            app.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            app.registerReceiver(r, filter)
        }
        receiver = r
        screenOn = runCatching {
            (app.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive ?: true
        }.getOrDefault(true)
        // IMP-031: seed lockedState from a fresh readLocked() before the
        // watcher collects it, so a re-enable after off starts truthful
        // (and a locked start goes straight to the Locked publish).
        lockedState.value = readLocked()
        watching = scope.launch {
            launch {
                allowed.state.collect { set ->
                    inbox.removePackages { it in set }
                    triage.dropApps { it in set }
                    triage.poke()
                }
            }
            launch { triage.watch(lockedFlow(), ::readLocked) }
            // IMP-031: branch on the just-seeded lockedState, not a second
            // readLocked() that could disagree with what watch collected.
            if (lockedState.value) {
                noteLocked()
                unbind()
            } else {
                service?.let { catchUp(it) }
            }
        }
    }

    private fun end() {
        // IMP-031: cancel every watcher job begin() started. `watching` is
        // the parent job; cancelling it cancels its children (the
        // allowed.state collector and triage.watch, whose own collectors
        // and timers die with it), and `reconnecting` is a separate
        // process-scope job. There is no poll job to cancel: the old
        // uncancelled 2s loop is gone, so nothing here can leak wakeups
        // after off. lockedState simply stops being refreshed until a
        // later begin() re-seeds it from a fresh readLocked().
        reconnecting?.cancel()
        reconnecting = null
        watching?.cancel()
        watching = null
        receiver?.let { runCatching { app.unregisterReceiver(it) } }
        receiver = null
    }

    private val lockedState = MutableStateFlow(true)

    private fun lockedFlow(): StateFlow<Boolean> {
        // IMP-031: no polling. lockedState is recomputed from readLocked()
        // at every transition that can change it — begin() seeds it, the
        // SCREEN_OFF/SCREEN_ON/USER_PRESENT receiver refreshes it,
        // onConnected/onPosted refresh it before their lock decisions, and
        // admit() refreshes it after ingest (see those call sites).
        // TriageRunner ALSO re-reads readLocked() before every send, so a
        // stale value can only delay a batch, never send while locked.
        // A fresh begin() (re-enable) re-seeds via begin()'s lockedState
        // write; end() cancels the watching/reconnecting jobs and needs
        // no poll job to cancel because there is none.
        return lockedState
    }

    private fun unbind() {
        runCatching { NotificationListenerService.requestUnbind(component) }
            .onFailure { DiagLog.warn(TAG, "unbind refused", it) }
        service = null
        connected.value = false
    }

    private fun rebind() {
        runCatching { NotificationListenerService.requestRebind(component) }
            .onFailure { DiagLog.warn(TAG, "rebind refused", it) }
        reconnectLater()
    }

    private fun reconnectLater() {
        reconnecting?.cancel()
        reconnecting = scope.launch {
            delay(RECONNECT_WAIT_MS)
            if (watching != null && !connected.value && !readLocked() && authorized() &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            ) {
                runCatching {
                    NotificationListenerService.requestUnbind(component)
                    NotificationListenerService.requestRebind(component)
                }.onSuccess { Log.i(TAG, "listener not bound after rebind, asked the system to register it again") }
                    .onFailure { DiagLog.warn(TAG, "re-register refused", it) }
            }
        }
    }

    /** Unlock/connect catch-up: reconcile with the shade, then admit what is still there. */
    private fun catchUp(s: ShiinaNotificationListener) {
        val active = ShiinaNotificationListener.activeOrNull() ?: run {
            DiagLog.warn(TAG, "catch-up read failed, still owed")
            return
        }
        val dropped = inbox.retainKeys(active.mapNotNullTo(HashSet()) { it.key })
        if (dropped > 0) Log.i(TAG, "catch-up dropped $dropped records no longer in the shade")
        val records = active.mapNotNull { sbn -> gatedRecord(sbn) }
        CatchUp.select(records, prefs.enabledAtMs, prefs.lastLockedAtMs - CATCH_UP_SLACK_MS).forEach(::admit)
    }

    private fun ingest(sbn: StatusBarNotification) {
        val r = gatedRecord(sbn) ?: return
        if (r.postedAtMs > prefs.enabledAtMs) admit(r)
    }

    /** Package gate BEFORE reading content: unlisted/self/blocked apps' text is never read. */
    private fun gatedRecord(sbn: StatusBarNotification): NoticeRecord? {
        val pkg = sbn.packageName ?: return null
        autoPick(sbn, pkg)
        if (!BlockedApps.readable(pkg, allowed.current(), blockedApps())) return null
        // IMP-156: NotificationRulesStore is enforced at ingest, not just
        // as the page's read-time display filter: muted packages are
        // dropped before their text is ever read; muted keywords and
        // quiet hours are checked on the shaped record in admit()
        // (keywords need the shaped title/text). The package check here
        // is the cheap pre-read half; admit() re-checks keywords/quiet
        // hours on the sanitized record.
        if (pkg in notificationRules().mutedPackages) return null
        return NoticeMapper.read(sbn)?.toRecord()
    }

    private fun admit(raw: NoticeRecord) {
        inbox.noteReceived()
        val r = NoticeShapes.apply(NoticeFilter.sanitize(raw))
        if (!BlockedApps.admits(r, allowed.current(), blockedApps())) return
        // IMP-156: rules (muted keywords, quiet hours on the shaped text)
        // gate before dedup/inbox/triage, so a muted record is never read
        // into the inbox, never triaged, and never journaled via
        // onAdmitted. Already-admitted records are unaffected (rules are
        // read-time ingest gates, not retroactive purges).
        val rules = notificationRules()
        if (!passesNotificationRules(r.packageName, r.title, r.text, r.postedAtMs, rules)) return
        when (live.observe(r)) {
            LiveUpdates.Verdict.Normal -> {}
            LiveUpdates.Verdict.Live -> return
            LiveUpdates.Verdict.BecameLive -> {
                Log.i(TAG, "status display, not taken: ${r.packageName} silent=${r.silent}")
                hintBoard.withdraw(r.key)
                inbox.remove(r.key)
                return
            }
        }
        val admitted = dedup.admit(r) ?: return
        prefs.dedup = dedup.encode()
        inbox.add(r)
        lockedState.value = readLocked()
        onAdmitted?.invoke(r, admitted.newMessages)
        checkDigestDue()
    }

    /**
     * IMP-194 runtime due-check: when the digest is enabled and a morning/
     * evening slot is due (passed its time, not yet delivered today), post
     * one grouped card (honest empty card when nothing is queued) for the
     * low-priority inbox records posted since the last delivery, and stamp
     * the delivered day + window start. Runs on the serial ingest scope
     * after each admitted record, so a slot missed while the process was
     * dead is delivered at the next admitted record (or by the alarm
     * receiver) instead of never. The alarm remains the primary trigger;
     * this is the in-process catch-up. Exactly once: the slot is claimed
     * ([DigestPrefs.tryClaimSlot]) BEFORE its card posts, under the shared
     * delivery lock, so alarm + runtime + manual can never double-post.
     * Flagged hint keys stay out (low-priority only); records stay in the
     * inbox until the user opens/dismisses them.
     */
    private fun checkDigestDue() {
        runCatching {
            val digestPrefs = DigestPrefs(app)
            if (!digestPrefs.enabled) return
            val now = System.currentTimeMillis()
            val slot = ProactiveDigest.dueSlot(
                now, digestPrefs.morning, digestPrefs.evening,
                digestPrefs.lastMorningDay, digestPrefs.lastEveningDay,
            ) ?: return
            val day = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
            // Window opens at the PREVIOUS delivery; read it before the
            // claim rewrites the mark to now.
            val sinceMs = digestPrefs.lastDeliveredMs
            // Claim first: the stamp lands before the post, so a crash
            // mid-post can lose one card but can never duplicate it.
            if (!digestPrefs.tryClaimSlot(slot, day, now)) return
            val flagged = hintBoard.state.value.list.filter { !it.seen }.map { it.key }.toSet()
            val records = ProactiveDigest.since(
                ProactiveDigest.lowPriority(inbox.snapshot().records, flagged),
                sinceMs,
            )
            val text = ProactiveDigest.compose(slot, records, ::appLabel)
                ?: ProactiveDigest.emptyCard(slot)
            NoticeTalks(app).post(text, slot.label, now)
        }
    }

    /** Test/host seam: feed an already-mapped record (unit tests, share-in). Runs on the serial scope. */
    fun admitForTest(record: NoticeRecord) {
        scope.launch { admit(record) }
    }

    companion object {
        private const val TAG = "ShiinaProactive"
        private const val CATCH_UP_SLACK_MS = 5_000L
        private const val RECONNECT_WAIT_MS = 3_000L
        private val TIME_FMT = java.time.format.DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
        private val DAY_TIME_FMT = java.time.format.DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH)

        @Volatile private var instance: ProactiveRuntime? = null

        /** Process-wide runtime built from the host's triage hooks (first hooks win). */
        fun get(context: Context, hooks: TriageHooks): ProactiveRuntime =
            instance ?: synchronized(this) {
                instance ?: ProactiveRuntime(context, hooks).also { instance = it }
            }

        fun current(): ProactiveRuntime? = instance

        /**
         * IMP-156: lazily build (and start, when the persisted flag is on)
         * the process-wide runtime, so the settings toggle can switch
         * proactive reading on without a process restart. The old toggle
         * called `ProactiveRuntime.current()?.setEnabled(on)` only —
         * when the runtime had never been built in this process (flag was
         * off at launch, so ShiinaApplication never built it), the toggle
         * persisted the flag and nothing watched: notifications were
         * never read until the next cold start.
         *
         * [busy] is the host's task-running flow (the same one
         * ShiinaApplication passes to [ProactiveTriageHooks.build]); a
         * null busy means "never busy". Returns the live runtime — the
         * caller then applies ON via [setEnabled] (or OFF cleanup).
         */
        fun ensureStarted(
            context: Context,
            busy: kotlinx.coroutines.flow.StateFlow<Boolean>? = null,
        ): ProactiveRuntime {
            current()?.let { return it }
            val app = context.applicationContext
            val hooks = ProactiveTriageHooks.build(app, busy ?: kotlinx.coroutines.flow.MutableStateFlow(false))
            val runtime = get(app, hooks)
            runtime.start()
            return runtime
        }
    }
}

/**
 * Shiina "app access" gate for proactive reading. Shiina blocks apps via
 * its AppAccessState — the persisted block list
 * (`PhoneOpsPrefs.getBlockedPackages`, `blocked_packages`) read fresh
 * through [AppAccessStore.state] on every record (the runtime passes
 * the fresh set in; see `ProactiveRuntime.blockedApps`), so toggling a
 * package on the App Access page takes effect immediately — the same
 * fresh-read contract [AppAccessStore] documents for the device-access
 * policy. IMP-156: this used to hardcode an empty blocked set because
 * "Shiina has no per-app blocked list yet" — that store has landed
 * (P104), so the gate now reads it. Blocked wins over allowed; a blank
 * package never reads.
 */
internal object BlockedApps {
    fun readable(pkg: String, allowed: Set<String>, blocked: Set<String>): Boolean = gated(pkg, allowed, blocked)

    fun admits(r: NoticeRecord, allowed: Set<String>, blocked: Set<String>): Boolean =
        gated(r.packageName, allowed, blocked)

    /** Pure: decides one package against allowed/blocked. Blocked wins; blank never reads. */
    internal fun gated(pkg: String, allowed: Set<String>, blocked: Set<String>): Boolean =
        pkg.isNotBlank() && pkg in allowed && pkg !in blocked

    /**
     * Pure: composes the persisted blocked set with the allowed set —
     * the result is what ingest checks. (Kept as the named seam the
     * unit tests pin: blocked packages are excluded even when allowed.)
     */
    internal fun blockedAllowed(allowed: Set<String>, blocked: Set<String>): Set<String> = allowed - blocked
}

/** "Do not read" edits whose list write failed, applied first at start (Shiina AllowEdits). */
internal object AllowEdits {
    fun set(store: NoticeAllowStore, prefs: ProactivePrefs, pkg: String, allowed: Boolean): Boolean {
        val saved = store.setAllowed(pkg, allowed)
        val pending = prefs.allowRevoked
        val next = when {
            !allowed && !saved -> pending + pkg
            saved -> pending - pkg
            else -> pending
        }
        if (next != pending) prefs.allowRevoked = next
        return saved
    }

    fun replay(store: NoticeAllowStore, prefs: ProactivePrefs) {
        val pending = prefs.allowRevoked
        if (pending.isEmpty()) return
        val left = pending.filterNot { store.setAllowed(it, false) }.toSet()
        if (left != pending) prefs.allowRevoked = left
    }
}

/** Language name for triage reasons (Shiina classifierLanguage, trimmed). */
internal fun classifierLanguage(locale: Locale): String = when {
    locale.language == "zh" && (locale.script == "Hant" || (locale.script.isEmpty() && locale.country in setOf("TW", "HK", "MO"))) ->
        "Traditional Chinese"
    locale.language == "zh" -> "Simplified Chinese"
    else -> locale.getDisplayLanguage(Locale.ENGLISH)
}

/**
 * IMP-156: the pure ingest gate for [NotificationRules] — the exact
 * predicate [ProactiveRuntime] runs on every shaped record (muted
 * packages and keywords case-insensitive on title+text; quiet hours on
 * the POST time, not now). Top-level so the JVM tests pin the real
 * logic without building a runtime (which needs a Context).
 */
internal object ProactiveRulesGate {
    fun passes(
        pkg: String,
        title: String,
        text: String,
        postedAtMs: Long,
        rules: NotificationRules,
    ): Boolean {
        if (pkg in rules.mutedPackages) return false
        if (rules.mutedKeywords.isNotEmpty()) {
            val hay = "$title\n$text".lowercase()
            if (rules.mutedKeywords.any { it.isNotBlank() && hay.contains(it.lowercase()) }) return false
        }
        if (rules.quietHoursOn) {
            val minute = Instant.ofEpochMilli(postedAtMs).atZone(ZoneId.systemDefault()).let { it.hour * 60 + it.minute }
            if (rules.inQuietHours(minute)) return false
        }
        return true
    }
}

/** File helper kept with the runtime (journal files land beside watermarks later). */
internal fun notificationsDir(filesDir: File): File = File(filesDir, "notifications").apply { mkdirs() }
