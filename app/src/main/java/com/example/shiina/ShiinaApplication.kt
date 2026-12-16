package com.example.shiina

import android.app.Application
import android.content.Context
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.cap.phone.setup.BootRestoreHandler
import com.example.shiina.cap.phone.setup.RestoreWishSync
import com.example.shiina.capsule.CapsuleShortcutsPrefs
import com.example.shiina.core.device.shell.RecoveryConsent
import com.example.shiina.core.net.NetProxy
import com.example.shiina.files.SandboxPortImpl
import com.example.shiina.keepalive.DeviceStateWatcher
import com.example.shiina.keepalive.TriggerRuntime
import com.example.shiina.settings.AccountStore
import com.example.shiina.settings.PROVIDER_CHATGPT
import com.example.shiina.settings.PROVIDER_OPENROUTER
import com.example.shiina.settings.PROVIDER_XAI
import com.example.shiina.settings.ProviderModelFactory
import com.example.shiina.settings.ProviderStore
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.task.TaskHostPort
import com.example.shiina.task.TaskService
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

    /** Whether a phone task is running (restore-wish + proactive triage busy gate).
     *  ShiinaApp flips this from ChatState.working (see ShiinaRoot). */
    private val taskBusy = MutableStateFlow(false)

    fun setTaskBusy(running: Boolean) { taskBusy.value = running }

    /** Shared sandbox port for service-created task runners (P24). */
    private val taskSandbox: SandboxPortImpl by lazy { SandboxPortImpl(this) }

    override fun onCreate() {
        super.onCreate()
        // P48: wire the persisted network proxy (SettingsPrefs.networkProxy,
        // sealed at rest) into core NetProxy.shared once at process start;
        // clients built via NetProxy.shared.client(...) then honour it.
        // Settings-page changes re-read through the same supplier on the
        // next client build (NetProxy caches by raw string).
        runCatching {
            NetProxy.sharedSource = {
                SettingsPrefs.getNetworkProxy(this@ShiinaApplication) ?: ""
            }
            NetProxy.shared.installSocksAuth()
        }
        // P24/P31: register the TaskService host port once at process
        // start, before any start intent or notification action can
        // arrive (the system instantiates the Service with no
        // constructor, so the port is the only way in). Honest limits:
        // - the model is the persisted main pick via ProviderModelFactory,
        //   unmetered (ChatState's meteredModel/effort seams are private
        //   to ChatModels; service runs don't sink usage there);
        // - generated-media callbacks are absent, so media from a
        //   service-created run does not stamp onto chat cards;
        // - starting the service from the background is still rejected
        //   on API 31+ (TaskService.start returns false and the caller
        //   persists via FollowUpHostGlue.defer; ShiinaApp drains on
        //   resume). Chat sends still run through ChatState's direct
        //   runner until ChatModels routes them via TaskService.start.
        if (TaskService.hostPort == null) {
            val appScope = scope
            val appContext = applicationContext
            val sharedSandbox = taskSandbox
            // P138: start (or join) the first-run sandbox rootfs install in
            // the background; run() does not install (Mika semantics), so
            // without this the runtime would only appear once a sandbox
            // tool first waits in awaitReady. Failures stay in status().
            appScope.launch {
                runCatching { sharedSandbox.awaitReady(5 * 60_000L) }
            }
            TaskService.hostPort = object : TaskHostPort {
                override fun createRunner(
                    context: Context,
                    conversationId: String,
                ): com.example.shiina.chat.ChatLoopRunner =
                    com.example.shiina.chat.ChatLoopRunner(
                        appScope,
                        context.applicationContext,
                        sandbox = sharedSandbox,
                        conversationId = conversationId,
                    )

                override fun modelFor(context: Context): com.example.shiina.core.model.ChatModel? {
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
                    List<com.example.shiina.core.agent.Turn> =
                    com.example.shiina.chat.ConversationStore
                        .of(appContext).turns(conversationId).takeLast(10)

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
        // DeviceStateWatcher.start is itself idempotent (@Synchronized).
        runCatching {
            if (TriggerRuntime.dispatchHandler == null) {
                TriggerRuntime.dispatchHandler = TriggerRuntime.defaultTaskHandler()
            }
            if (TriggerRuntime.idleProvider == null) {
                TriggerRuntime.idleProvider = { !taskBusy.value }
            }
            DeviceStateWatcher.start(applicationContext)
        }
        runCatching { phone.shellManager.start() }
        runCatching { phone.recovery.start() }
        runCatching {
            RestoreWishSync(
                phone.hub,
                capsuleAlways = MutableStateFlow(CapsuleShortcutsPrefs.isCapsuleEnabled(this)),
                taskRunning = taskBusy,
                consent = phone.recoverySettings.consent,
                accessibility = phone.recovery.accessibility,
            ).start(scope)
        }
        // Boot restore also runs from the receiver; nothing else to kick here.
        BootRestoreHandler::class.java

        // P191/P193: proactive runtime (only builds/starts when the persisted
        // Read-notifications flag is on; the listener bridge is inert until
        // ProactiveRuntime.current() exists).
        runCatching {
            val busy = taskBusy
            val hooks = com.example.shiina.notifications.ProactiveTriageHooks.build(this, busy)
            val runtime = com.example.shiina.notifications.ProactiveRuntime.get(this, hooks)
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
            com.example.shiina.channels.ShiinaChannels.installOutbox(this, com.example.shiina.channels.ShiinaChannelsOutbox.of(this))
            com.example.shiina.channels.ShiinaChannels.ensureRunningAll(this)
        }

        // P86: the retired personal-assistant history import runs from
        // ShiinaApp's root (LaunchedEffect keyed on the ConversationStore,
        // once per store on IO) — the single mount. It was also launched
        // here; both calls were identical and the importer is inert on
        // repeat (never overwrites, deletes the legacy dir only after a
        // successful move), so this copy is removed to keep exactly one.
    }
}
