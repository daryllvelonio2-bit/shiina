package com.example.shiina

import android.app.Application
import android.content.Context
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.cap.phone.setup.BootRestoreHandler
import com.example.shiina.cap.phone.setup.RestoreWishSync
import com.example.shiina.capsule.CapsuleShortcutsPrefs
import com.example.shiina.chat.SourcePixelStore
import com.example.shiina.core.device.shell.RecoveryConsent
import com.example.shiina.diagnostics.AgentScreenLog
import com.example.shiina.diagnostics.DiagLog
import com.example.shiina.core.net.NetProxy
import com.example.shiina.core.run.record.RunMetricsStore
import com.example.shiina.core.trigger.conditionCheckGoal
import com.example.shiina.files.SandboxPortImpl
import com.example.shiina.files.sandbox.ZenFreeTransport
import com.example.shiina.keepalive.DeviceStateWatcher
import com.example.shiina.keepalive.TriggerRuntime
import com.example.shiina.settings.AccountStore
import com.example.shiina.settings.PROVIDER_CHATGPT
import com.example.shiina.settings.PROVIDER_OPENROUTER
import com.example.shiina.settings.PROVIDER_XAI
import com.example.shiina.settings.ProviderModelFactory
import com.example.shiina.settings.ProviderStore
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.task.ChatRunSpec
import com.example.shiina.task.PendingChatRuns
import com.example.shiina.task.TaskHostPort
import com.example.shiina.task.TaskService
import com.example.shiina.voice.SherpaModelCache
import com.example.shiina.voice.shouldReleaseSherpaForTrim
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Process entry point. Owns the single [PhoneServices] (helper hub, pairing
 * watchdog, recovery) and starts the watchdog + recovery observers once, so
 * pairing/connect survives leaving the setup screen (P94-P100).
 */
class ShiinaApplication : Application(), PhoneServices.Owner {

    override val phone: PhoneServices by lazy { PhoneServices(this) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // IMP-005: deferred background startup on IO. Everything that reads the
    // sealed settings snapshot (Keystore decrypt on first load), touches
    // filesDir, talks to PackageManager/ContentResolver, or binds services
    // runs here instead of synchronously in onCreate() on the Main thread.
    // Order inside the block is preserved from the old synchronous sequence;
    // the registrations the system can reach before this runs (TaskService
    // host port, TriggerRuntime handlers, NetProxy source) stay synchronous
    // in onCreate() below.
    private val deferredScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // IMP-024: Application.onTrimMemory fires for the whole process; this is
    // the single owner of the warm-sherpa release hook (activities/services
    // churn, the Application lives as long as the model cache does). Only
    // genuine pressure levels drop the 150-230MB warm model (see
    // shouldReleaseSherpaForTrim); a Home press keeps it warm so the next
    // utterance does not pay the native reload.
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (shouldReleaseSherpaForTrim(level)) {
            runCatching { SherpaModelCache.release() }
        }
    }

    /** Whether a phone task is running (restore-wish + proactive triage busy gate).
     *  ShiinaApp flips this from ChatState.working (see ShiinaRoot). */
    private val taskBusy = MutableStateFlow(false)

    fun setTaskBusy(running: Boolean) { taskBusy.value = running }

    /** Shared sandbox port for service-created task runners (P24). */
    private val taskSandbox: SandboxPortImpl by lazy { SandboxPortImpl(this) }

    /**
     * M35 — the single run-record metrics store, owned by the app root
     * for the whole process (`filesDir/run-metrics.jsonl`, core-owned
     * format). `RunEventsStore` (persist) and the run-stats page (read)
     * both ask this instance for it instead of constructing their own,
     * so the one in-process lock in [RunMetricsStore] really serializes
     * every read/write pair. Constructed lazily: the file is only
     * touched when a run actually finishes or stats are opened.
     */
    val runMetricsStore: RunMetricsStore by lazy {
        RunMetricsStore(java.io.File(applicationContext.filesDir, RunMetricsStore.FILE_NAME))
    }

    override fun onCreate() {
        super.onCreate()
        // IMP-005: only cheap, race-sensitive registrations stay synchronous
        // here (see the deferred block at the bottom): the log bind only
        // stores the context and queues the stored-ring merge on each
        // log's writer thread (no file read on Main), ZenFreeTransport.bind
        // is a field write, the TaskService host port + TriggerRuntime
        // handlers must exist before any start intent/notification action
        // can arrive, and NetProxy.sharedSource only installs a supplier
        // lambda (the decrypt happens on the IO thread that first builds a
        // client, never here). DeviceStateWatcher's receiver registration
        // is deferred with the rest of startup (no
        // onStateChanged consumer is installed anywhere yet).
        //
        // Bind both debug logs at process start so the agent-screen log and
        // the diagnostics ring are live from the first event (helper connect,
        // display create, first launch) instead of only after a screen opens.
        DiagLog.bind(applicationContext)
        AgentScreenLog.bind(applicationContext)
        AgentScreenLog.record("process_start", "app process started; agent-screen log bound")
        // IMP-005: SourcePixelStore.bindDisk only wires the dir field (+ a
        // version tick) synchronously so an early put still persists; the
        // mkdirs + disk eviction scan run on its disk writer thread.
        // Bind the Zen free-tier transport's context once; the forwarder process itself
        // starts lazily on the first free-model call (and needs the sandbox ready then).
        ZenFreeTransport.bind(applicationContext)
        // IMP-005: wire the pixel store's disk dir synchronously (field write
        // + version tick only; mkdirs/eviction run on its writer thread) so
        // a frame put before the deferred block runs still persists.
        runCatching { SourcePixelStore.bindDisk(applicationContext) }
        // P48: wire the persisted network proxy (SettingsPrefs.networkProxy,
        // sealed at rest) into core NetProxy.shared once at process start;
        // clients built via NetProxy.shared.client(...) then honour it.
        // Settings-page changes re-read through the same supplier on the
        // next client build (NetProxy caches by raw string).
        // IMP-005: the supplier lambda is installed synchronously (the
        // decrypt happens on whichever thread first builds a client, not
        // here), and installSocksAuth only registers the Authenticator —
        // it reads no settings itself.
        runCatching {
            NetProxy.sharedSource = {
                SettingsPrefs.getNetworkProxy(this@ShiinaApplication) ?: ""
            }
            NetProxy.shared.installSocksAuth()
        }
        // IMP-104: refresh model facts live from the repo-hosted catalog.json at most once per day; the
        // last good copy is cached, with the bundled catalog.json as the offline fallback.
        scope.launch(Dispatchers.IO) {
            runCatching {
                com.example.shiina.core.model.ModelFactsCatalogRefresh(
                    http = NetProxy.shared.client(),
                    cacheFile = java.io.File(applicationContext.filesDir, "models/catalog.json"),
                ).let { refresh ->
                    val url = BuildConfig.REPO_URL + "/raw/main/core/src/main/resources/models/catalog.json"
                    if (!refresh.loadCached()) refresh.refresh(url)
                }
            }
        }
        // P24/P31: register the TaskService host port once at process
        // start, before any start intent or notification action can
        // arrive (the system instantiates the Service with no
        // constructor, so the port is the only way in).
        // Chat sends (ChatState.startTaskRunner) register a ChatRunSpec
        // — metered/effort-resolved model, exact prior turns, session
        // media callbacks, guest flag + member, ChatState's sandbox —
        // and createRunner below claims it for the matching service run,
        // so a chat-originated service run carries the identical spec
        // the direct runner used (ChatState bridges the service runner's
        // state/event streams back to its session; see ChatModels).
        // Scheduled/channel runs register no spec and keep the previous
        // behaviour below (persisted main pick, unmetered, shared
        // sandbox, no media stamping). Starting the service from the
        // background is still rejected on API 31+: TaskService.start
        // returns false and ChatState falls back to its direct runner
        // (scheduled callers persist via FollowUpHostGlue.defer and
        // ShiinaApp drains on resume).
        if (TaskService.hostPort == null) {
            val appScope = scope
            val appContext = applicationContext
            val sharedSandbox = taskSandbox
            // P138: start (or join) the first-run sandbox rootfs install in
            // the background; run() does not install (Shiina semantics), so
            // without this the runtime would only appear once a sandbox
            // tool first waits in awaitReady. Failures stay in status().
            appScope.launch {
                runCatching { sharedSandbox.awaitReady(5 * 60_000L) }
            }
            TaskService.hostPort = object : TaskHostPort {
                /**
                 * Spec claimed by the immediately preceding createRunner call.
                 * TaskRunControl.begin calls createRunner -> modelFor ->
                 * priorTurnsFor synchronously on one (main) thread, so this
                 * stash spans exactly one begin(); priorTurnsFor clears it.
                 * A claimed spec's model is never null, so begin() cannot
                 * abort between modelFor and priorTurnsFor and strand it.
                 */
                @Volatile private var claimedSpec: ChatRunSpec? = null

                override fun createRunner(
                    context: Context,
                    conversationId: String,
                ): com.example.shiina.chat.ChatLoopRunner? {
                    // Goal-match the claim when the service snapshot knows
                    // the run being begun (chat specs queue FIFO per
                    // conversation; a scheduled run for the same
                    // conversation must not steal a chat spec).
                    val goal = TaskService.liveSnapshot()?.runForConversation(conversationId)?.goal
                    val spec = claimChatRun(conversationId, goal)
                    // IMP-134: a spec whose runToken was withdrawn (the
                    // watchdog's grace expired and the direct runner owns
                    // the goal) must never be claimed or built here — a
                    // late begin after a >3s cold start would otherwise run
                    // the same goal a second time. Returning null makes
                    // TaskRunControl.begin refuse, and the service aborts
                    // the registration instead of double-running it.
                    if (spec != null && PendingChatRuns.isWithdrawnToken(spec)) {
                        claimedSpec = null
                        return null
                    }
                    claimedSpec = spec
                    val runner = if (spec != null) {
                        // The identical spec ChatState's direct runner used:
                        // its sandbox, session media callbacks and guest flag.
                        com.example.shiina.chat.ChatLoopRunner(
                            appScope,
                            context.applicationContext,
                            sandbox = spec.sandbox,
                            conversationId = conversationId,
                            onGeneratedAudio = spec.onGeneratedAudio,
                            onGeneratedPhoto = spec.onGeneratedPhoto,
                            onGeneratedVideo = spec.onGeneratedVideo,
                            guest = spec.guest,
                            guestMemberId = spec.guestMemberId,
                            attendance = spec.attendance,
                            channelPeer = spec.channelPeer,
                            // IMP-182: publish asks (with buttons) to the origin channel.
                            channelInteraction = spec.channelInteraction,
                            channelUnlock = spec.channelUnlock,
                            onTaskUnlocked = spec.onTaskUnlocked,
                            goalImageFiles = spec.goalImageFiles,
                            conversationMeter = spec.conversationMeter,
                            workers = spec.workers,
                            // IMP-188: the claimed spec's resume seed.
                            resumeFrom = spec.resumeFrom,
                        )
                    } else {
                        com.example.shiina.chat.ChatLoopRunner(
                            appScope,
                            context.applicationContext,
                            sandbox = sharedSandbox,
                            conversationId = conversationId,
                        )
                    }
                    // Synchronous: ChatState attaches/bridges its session now,
                    // before TaskRunControl calls runner.start(...).
                    spec?.markClaimed(runner)
                    return runner
                }

                override fun modelFor(context: Context): com.example.shiina.core.model.ChatModel? {
                    // Claimed chat spec: ChatState's metered, effort-resolved
                    // model (usage sinks into ChatState + SettingsPrefs there).
                    claimedSpec?.let { return it.meteredModel }
                    val app = context.applicationContext
                    ProviderModelFactory.resolve(app, null, null)?.chatModel?.let { return it }
                    // P37 second chance: resolve() already tries this same
                    // account fallback internally for the wanted id
                    // (ProviderModelFactory resolveAccountFallback); kept
                    // explicit at this seam so a service-first run still
                    // honours a signed-in account — never inventing a model:
                    // the id is the persisted main pick only, and a
                    // signed-out account is skipped.
                    val wanted = ProviderStore.loadMainModel(app)
                    return listOf(PROVIDER_CHATGPT, PROVIDER_XAI, PROVIDER_OPENROUTER)
                        .firstNotNullOfOrNull { providerId ->
                            if (AccountStore.loadByProvider(app, providerId)?.signedIn == true) {
                                ProviderModelFactory.resolveAccount(app, providerId, wanted)
                            } else {
                                null
                            }
                        }?.chatModel
                }

                override fun priorTurnsFor(conversationId: String):
                    List<com.example.shiina.core.agent.Turn> {
                    // Claimed chat spec: the exact prior turns ChatState built
                    // for its send. Cleared here — last port call of begin().
                    claimedSpec?.let { spec ->
                        claimedSpec = null
                        return spec.priorTurns
                    }
                    return com.example.shiina.chat.ConversationStore
                        .of(appContext).turns(conversationId).takeLast(10)
                }

                override fun channelFor(peer: com.example.shiina.core.run.ChannelPeer):
                    com.example.shiina.core.run.Channel? =
                    com.example.shiina.channels.ShiinaChannels.channelFor(
                        appContext, peer.channelId,
                    )

                override val outbox: com.example.shiina.core.run.Outbox =
                    com.example.shiina.channels.ShiinaChannelsOutbox.of(appContext)
            }
        }
        // P30: trigger-runtime registration, right after the host port it
        // dispatches through. Idempotent (guarded on null; onCreate runs
        // once per process): dispatchHandler is the default executor, so
        // the honest false path is unchanged — on API 31+ a rejected
        // background FGS start makes TaskService.start return false, the
        // window goes Unknown, and the host defer/drain owns the goal
        // (see TriggerRuntime KDoc). idleProvider is core's "no foreground
        // task running" check (TriggerRuntime.idleProvider): the taskBusy
        // flow ShiinaApp flips from ChatState.working — deliberately NOT
        // ScreenAccessibility.mainInteractionCount(), a monotonic counter
        // with no baseline at this seam (it feeds TaskRelockHost instead).
        // DeviceStateWatcher.start is itself idempotent (@Synchronized);
        // IMP-005 deferred it into the IO block below with the rest of
        // startup — its receiver registration is a Binder call, and no
        // onStateChanged consumer is installed before that block runs.
        runCatching {
            if (TriggerRuntime.dispatchHandler == null) {
                TriggerRuntime.dispatchHandler = TriggerRuntime.defaultTaskHandler()
            }
            if (TriggerRuntime.idleProvider == null) {
                TriggerRuntime.idleProvider = { !taskBusy.value }
            }
            // IMP-183: real condition checker for plan dry-runs (and any
            // future scheduler use). Resolves the same persisted main
            // model the scheduled runner uses; when no provider/account
            // model exists it returns an honest Error instead of guessing.
            // It runs the core read-only conditionCheckGoal prompt through
            // a single plain completion and parses the JSON verdict with
            // ConditionOutcome.parse. It never dispatches the plan goal.
            if (TriggerRuntime.conditionChecker == null) {
                val checkerApp = applicationContext
                TriggerRuntime.conditionChecker = checker@{ def ->
                    val goal = def.conditionCheckGoal(java.time.ZoneId.systemDefault())
                    if (goal == null) {
                        return@checker com.example.shiina.core.trigger.ConditionOutcome.Error(
                            "This plan has no condition to test.",
                        )
                    }
                    val model = runCatching {
                        ProviderModelFactory.resolve(checkerApp, null, null)?.chatModel
                    }.getOrNull() ?: listOf(PROVIDER_CHATGPT, PROVIDER_XAI, PROVIDER_OPENROUTER)
                        .firstNotNullOfOrNull { providerId ->
                            if (AccountStore.loadByProvider(checkerApp, providerId)?.signedIn == true) {
                                ProviderModelFactory.resolveAccount(
                                    checkerApp, providerId, ProviderStore.loadMainModel(checkerApp),
                                )
                            } else {
                                null
                            }
                        }?.chatModel
                    if (model == null) {
                        return@checker com.example.shiina.core.trigger.ConditionOutcome.Error(
                            "No model is connected, so this condition cannot be tested yet.",
                        )
                    }
                    runCatching {
                        val reply = model.complete(
                            "Read-only condition check. Output only the JSON verdict described in the goal.",
                            listOf(
                                com.example.shiina.core.model.Message(
                                    com.example.shiina.core.model.Role.User,
                                    listOf(com.example.shiina.core.model.Part.Text(goal)),
                                    com.example.shiina.core.model.Author.User,
                                ),
                            ),
                            emptyList(),
                        )
                        val text = reply.parts.filterIsInstance<com.example.shiina.core.model.Part.Text>()
                            .joinToString("\n") { it.text }
                        com.example.shiina.core.trigger.ConditionOutcome.parse(text)
                    }.getOrElse { e ->
                        com.example.shiina.core.trigger.ConditionOutcome.Error(
                            e.message ?: e.javaClass.simpleName,
                        )
                    }
                }
            }
        }
        // Boot restore also runs from the receiver; nothing else to kick here.
        BootRestoreHandler::class.java
        // P86: the retired personal-assistant history import runs from
        // ShiinaApp's root (LaunchedEffect keyed on the ConversationStore,
        // once per store on IO) — the single mount. It was also launched
        // here; both calls were identical and the importer is inert on
        // repeat (never overwrites, deletes the legacy dir only after a
        // successful move), so this copy is removed to keep exactly one.

        // ------------------------------------------------------------------
        // IMP-005: deferred background startup (IO thread, after onCreate
        // returns). Everything below used to run synchronously on the Main
        // thread in onCreate: first SettingsPrefs load (Keystore decrypt),
        // SourcePixelStore disk eviction, shellManager.start (usb script,
        // root refresh, ContentObserver), self-hosted Shizuku refresh
        // (keystore/files), recovery.start, RestoreWishSync wiring, the
        // proactive runtime build + start (UsageLedger file load), and
        // channel runtime construction (filesDir outbox) + ensureRunningAll.
        // Order is preserved; each block is still runCatching-isolated.
        // ------------------------------------------------------------------
        val app = applicationContext
        deferredScope.launch {
            // IMP-023: warm the SQLite memory DB off-Main after startup.
            // storeDb()/store() construction opens the DB (schema/FTS/index)
            // and loads/migrates Global rows; doing it here keeps that cost
            // off Application.onCreate and first composition. Synchronous
            // lazy init in MemoryRuntime still covers callers that arrive
            // before this runs (chat run prep on IO, Main-thread talker
            // writes) — same synchronized instance, no second open.
            runCatching { com.example.shiina.memory.MemoryRuntime.of(app).ensureDbWarm() }
            runCatching { DeviceStateWatcher.start(app) }
            runCatching { SourcePixelStore.bindDisk(app) }
            // IMP-175: produce a scheduled encrypted auto-backup when one is
            // due (the alarm receiver only re-arms; the sealed scheduling
            // passphrase is opened here, off the main thread).
            runCatching { com.example.shiina.backup.EncryptedBackupScheduler.drainDue(app) }
            // IMP-194: (re)arm the next morning/evening digest slot when the
            // digest is enabled, so it fires on time without the user opening
            // Read notifications. A missed slot (device off past its time)
            // is delivered by the receiver on the next fire using dueSlot +
            // last-delivered marks, not by an immediate past-due alarm here,
            // so app start after the slot time does not spam a late card.
            runCatching { com.example.shiina.tasks.PlanScheduler.rearmDigest(app) }

            runCatching { phone.shellManager.start() }
            runCatching {
                phone.selfHostedShizuku.refresh()
                phone.selfHostedShizuku.autoStartIfEnabled()
            }
            runCatching { phone.recovery.start() }
            runCatching {
                // Live capsule flow (see CapsuleShortcutsPrefs): toggling the
                // capsule in Settings or the QS tile reaches the helper's
                // restore wish without a process restart.
                RestoreWishSync(
                    phone.hub,
                    capsuleAlways = CapsuleShortcutsPrefs.ensureCapsuleEnabledFlow(app),
                    taskRunning = taskBusy,
                    consent = phone.recoverySettings.consent,
                    accessibility = phone.recovery.accessibility,
                ).start(scope)
            }

            // P191/P193: proactive runtime (only builds/starts when the persisted
            // Read-notifications flag is on; the listener bridge is inert until
            // ProactiveRuntime.current() exists).
            runCatching {
                val busy = taskBusy
                val hooks = com.example.shiina.notifications.ProactiveTriageHooks.build(app, busy)
                val runtime = com.example.shiina.notifications.ProactiveRuntime.get(app, hooks)
                runtime.start()
                // P191 capsule: flagged count -> NeedsYou; tap -> hint talk (host
                // navigation stays in ShiinaApp via onOpenHints registration).
                scope.launch {
                    runtime.hints.collect { state ->
                        if (state.unseen > 0) {
                            com.example.shiina.capsule.CapsuleStateHolder.publishNeedsYou(
                                state.list.firstOrNull { !it.seen }?.let { h ->
                                    listOfNotNull(h.title.takeIf { it.isNotBlank() }, h.text.takeIf { it.isNotBlank() })
                                        .joinToString(": ").ifBlank { "Flagged notification" }
                                } ?: "Flagged notification",
                                state.unseen,
                            )
                            com.example.shiina.capsule.CapsuleStateHolder.publishChipLabel("${state.unseen} flagged")
                        } else {
                            com.example.shiina.capsule.CapsuleStateHolder.clearNeedsYou()
                            com.example.shiina.capsule.CapsuleStateHolder.publishChipLabel("")
                        }
                    }
                }
            }

            // P199: channel runtimes (durable outbox installed; gateway loops
            // start for bound+enabled channels via their keep-alive services
            // when the host declares them — see wave report manifest block).
            // The ChatState-backed task route is installed by ShiinaApp once
            // its ChatState exists (installTaskRoute call there).
            runCatching {
                com.example.shiina.channels.ShiinaChannels.installOutbox(app, com.example.shiina.channels.ShiinaChannelsOutbox.of(app))
                com.example.shiina.channels.ShiinaChannels.ensureRunningAll(app)
            }
        }
    }
}
