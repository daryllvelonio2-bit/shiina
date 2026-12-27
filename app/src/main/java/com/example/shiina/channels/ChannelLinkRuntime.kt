package com.example.shiina.channels

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.run.Channel
import com.example.shiina.core.run.ChannelGateway
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.MemoryOwnerIdentity
import com.example.shiina.core.run.OwnerIdentity
import com.example.shiina.core.run.RunId
import com.example.shiina.diagnostics.DiagLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.min

/** P199 app-side connection state shown in channel settings (Shiina ChannelConnectionState). */
sealed interface ChannelConnectionState {
    data object NeedsBinding : ChannelConnectionState
    data object Off : ChannelConnectionState
    data object Connecting : ChannelConnectionState
    data object Connected : ChannelConnectionState
    data class Failed(val message: String) : ChannelConnectionState
}

/**
 * P199 app-side: what a channel task looks like to the gateway route —
 * the seam where Shiina's task engine plugs in. The host implementation is
 * [ChatChannelTaskRoute] (ChatState-backed: new task per owner message,
 * answer/confirm into the waiting run, stop by runId, stop-whole-thread
 * with a reply), installed once by ShiinaApp via
 * [ShiinaChannels.installTaskRoute]. Before that install (and in tests),
 * [UnavailableChannelTaskRoute] is the default and refuses every call
 * honestly — the gateway acks nothing as started.
 */
interface ChannelTaskRoute {
    /** The Delivery.Ask waiting on [threadId], or null. Feeds reply-1 approvals. */
    fun activeAsk(threadId: String): Delivery.Ask?

    suspend fun newTask(peer: ChannelPeer, messageId: String, text: String)
    suspend fun answer(threadId: String, askId: String, text: String): Boolean
    suspend fun confirm(threadId: String, askId: String, choice: ConfirmChoice): Boolean
    suspend fun stop(runId: RunId)
    /** Stop everything running/queued in this thread; best-effort reply. Returns true when it replied. */
    suspend fun stopThread(peer: ChannelPeer, messageId: String, text: String): Boolean
    suspend fun cancelAsk(threadId: String)
}

/** Honest pre-install default: refuse, ack nothing, say so in DiagLog. */
object UnavailableChannelTaskRoute : ChannelTaskRoute {
    override fun activeAsk(threadId: String): Delivery.Ask? = null
    override suspend fun newTask(peer: ChannelPeer, messageId: String, text: String) {
        DiagLog.record("channel_task_unavailable", "newTask refused: no task host wired")
    }
    override suspend fun answer(threadId: String, askId: String, text: String): Boolean = false
    override suspend fun confirm(threadId: String, askId: String, choice: ConfirmChoice): Boolean = false
    override suspend fun stop(runId: RunId) = Unit
    override suspend fun stopThread(peer: ChannelPeer, messageId: String, text: String): Boolean = false
    override suspend fun cancelAsk(threadId: String) = Unit
}

/**
 * P199 app-side: one remote channel's runtime (Shiina `ChannelLinkRuntime`
 * + `ChannelRuntime`, adapted): owns the core [ChannelGateway]
 * registration (owner check + reply-1 confirmations live in core),
 * the monitor loop with backoff, revoked-credential stop, connection
 * state, and the keep-alive service start/stop. Each channel supplies
 * binding/enabled state from [ChannelStore] and its session runner.
 *
 * Reply-1 approvals (P199): core `ChannelGateway` already routes a bare
 * "1" from the owner to `confirm(Once)` while a Confirm ask waits
 * (calls/resets), and any other reply to Deny — this class only forwards
 * to [ChannelTaskRoute]. The host's route implementation is what makes
 * approvals actually resume the waiting run.
 */
abstract class ChannelLinkRuntime(protected val context: Context) {

    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    protected val owners = MemoryOwnerIdentity()
    protected val app: Context get() = context.applicationContext

    /** Host task route; ShiinaApp registers the ChatState-backed one. Default refuses honestly. */
    @Volatile var taskRoute: ChannelTaskRoute = UnavailableChannelTaskRoute

    private val identity = object : OwnerIdentity {
        override fun isOwner(peer: ChannelPeer): Boolean =
            if (peer.group != null) groups?.accepts(peer) == true else owners.isOwner(peer)
    }

    private val taskGateway by lazy {
        ChannelGateway(owners = identity, activeAsk = { taskRoute.activeAsk(it) }, route = object : ChannelGateway.Route {
            override suspend fun newTask(peer: ChannelPeer, messageId: String, text: String) {
                ChannelActivity.touch(app, peer.channelId)
                // Forwarded unconditionally (P194 guest parity): a group
                // sender the switches keep off phone tasks never gets a
                // phone task — ChatChannelTaskRoute.newTask marks their
                // conversation guest (RunSpec.guest, chat-only) instead.
                // The gateway route only ever carries ChannelInput.Text
                // turns here; media/unsupported shapes are refused by the
                // channel adapters before this seam, unchanged.
                // Before ShiinaApp installs the real route, refusing honestly
                // must NOT look like acceptance: the gateway acknowledges
                // after newTask, so throw to leave the journal entry pending
                // for replay once the route is installed.
                if (taskRoute === UnavailableChannelTaskRoute) {
                    DiagLog.record("channel_task_unavailable", "newTask refused: no task host wired")
                    throw IllegalStateException("channel task route not installed")
                }
                taskRoute.newTask(peer, messageId, text)
            }
            override suspend fun answer(threadId: String, askId: String, text: String): Boolean {
                ChannelActivity.touch(app, channel.id)
                return taskRoute.answer(threadId, askId, text)
            }
            override suspend fun confirm(threadId: String, askId: String, choice: ConfirmChoice): Boolean {
                ChannelActivity.touch(app, channel.id)
                return taskRoute.confirm(threadId, askId, choice)
            }
            override suspend fun stop(runId: RunId) = taskRoute.stop(runId)
            override suspend fun stopThread(peer: ChannelPeer, messageId: String, text: String) {
                if (taskRoute.stopThread(peer, messageId, text)) {
                    channel.acknowledge(messageId)
                } else {
                    // Nothing was running to stop: the text is a new turn.
                    // Same forwarding as newTask — the route guest-marks
                    // senders the switches keep off phone tasks.
                    newTask(peer, messageId, text)
                }
            }
            override suspend fun cancelAsk(threadId: String) = taskRoute.cancelAsk(threadId)
        })
    }

    /** Group switches; null for channels without groups (WeChat). */
    protected open val groups: ChannelGroups? = null

    val groupPolicy: StateFlow<ChannelGroupPolicy> by lazy {
        groups?.policy ?: MutableStateFlow(ChannelGroupPolicy()).asStateFlow()
    }

    fun allowsPhoneTasks(peer: ChannelPeer): Boolean =
        groups?.allowsPhoneTasks(peer) ?: (peer.group == null)

    fun isOwnerSender(peer: ChannelPeer): Boolean =
        groups?.isOwner(peer) ?: (peer.group == null)

    fun setGroupPolicy(policy: ChannelGroupPolicy) {
        val g = groups ?: return
        val wasListening = g.policy.value.allowGroupMentions
        g.set(policy)
        if (g.policy.value.allowGroupMentions != wasListening) restartMonitor()
    }

    abstract val channel: Channel
    abstract val service: Class<out android.app.Service>
    protected abstract val tag: String
    protected open val sessionRestartMs: Long = 0L

    protected abstract fun isBound(): Boolean
    protected abstract fun isEnabled(): Boolean
    protected abstract fun saveEnabled(enabled: Boolean)
    protected abstract fun ownerPeer(): ChannelPeer?
    open fun ownerDeliveryPeer(): ChannelPeer? = if (isBound() && isEnabled()) ownerPeer() else null
    protected abstract fun clearBinding()
    protected abstract suspend fun runSession(connected: () -> Unit)
    protected abstract fun isRevoked(e: Exception): Boolean
    protected open suspend fun onSessionFailure(e: Exception) {}
    protected open fun failureMessage(e: Exception): String = e.message ?: e::class.simpleName.orEmpty()
    protected open fun onMonitorStart() {}

    /** Outbox notices (image failures, unsupported) share the task-result retry path. */
    protected suspend fun reportNotice(peer: ChannelPeer, notice: Delivery.Notice) {
        outbox().deliver(channel, peer, notice)
    }

    /** The process outbox (ShiinaApplication installs the file-backed one via
     *  ShiinaChannels.installOutbox / [ShiinaChannelsOutbox]); in-memory only
     *  until that install. */
    @Volatile private var outboxOverride: com.example.shiina.core.run.Outbox? = null
    fun installOutbox(outbox: com.example.shiina.core.run.Outbox) { outboxOverride = outbox }
    fun outbox(): com.example.shiina.core.run.Outbox =
        outboxOverride ?: com.example.shiina.core.run.Outbox()

    private var registration: AutoCloseable? = null
    private var monitor: Job? = null
    private val mutableState by lazy {
        MutableStateFlow<ChannelConnectionState>(
            if (isBound()) ChannelConnectionState.Off else ChannelConnectionState.NeedsBinding,
        )
    }
    val state: StateFlow<ChannelConnectionState> by lazy { mutableState.asStateFlow() }

    protected fun setState(value: ChannelConnectionState) { mutableState.value = value }

    /** The ask waiting on a thread, for channel inbox rules. */
    fun activeAsk(threadId: String): Delivery.Ask? = taskRoute.activeAsk(threadId)

    @Synchronized
    fun sync(): Boolean {
        if (!isBound() || !isEnabled()) {
            setState(if (isBound()) ChannelConnectionState.Off else ChannelConnectionState.NeedsBinding)
            return false
        }
        if (registration == null) {
            ownerPeer()?.let(owners::bind)
            registration = taskGateway.start(channel)
        }
        if (monitor?.isActive != true) launchMonitor()
        return true
    }

    @Synchronized
    fun stop() {
        monitor?.cancel()
        monitor = null
        registration?.close()
        registration = null
        setState(
            if (!isBound() || state.value == ChannelConnectionState.NeedsBinding)
                ChannelConnectionState.NeedsBinding
            else ChannelConnectionState.Off,
        )
    }

    @Synchronized
    fun ensureRunning() {
        if (!isBound() || !isEnabled()) return
        if (monitor?.isActive == true && registration != null) return
        runCatching { app.startForegroundService(Intent(app, service)) }
            .onFailure { setState(ChannelConnectionState.Failed(it.message ?: it::class.simpleName.orEmpty())) }
    }

    open fun setEnabled(enabled: Boolean) {
        saveEnabled(enabled)
        mirrorSettingsPrefs()
        if (enabled) ensureRunning() else {
            stop()
            runCatching { app.stopService(Intent(app, service)) }
        }
    }

    open fun unbind() {
        stop()
        ownerPeer()?.let(owners::unbind)
        clearBinding()
        groups?.clear()
        runCatching { app.stopService(Intent(app, service)) }
        setState(ChannelConnectionState.NeedsBinding)
        mirrorSettingsPrefs()
    }

    /** Owner-delivery mirror (P199): live state only once a gateway session is/has been up. */
    protected fun mirrorSettingsPrefs() {
        runCatching {
            com.example.shiina.settings.SettingsPrefs.setChannelConnection(
                app,
                channel.id,
                connectedNow(),
                ownerPeer()?.let { ownerDeliveryAccount(it) },
            )
        }
    }

    private fun connectedNow(): Boolean = state.value == ChannelConnectionState.Connected

    private fun ownerDeliveryAccount(peer: ChannelPeer): String =
        peer.peerId.ifBlank { peer.threadId }

    @Synchronized
    fun restartMonitor() {
        if (!isEnabled() || monitor?.isActive != true) return
        monitor?.cancel()
        launchMonitor()
    }

    private fun launchMonitor() {
        setState(ChannelConnectionState.Connecting)
        onMonitorStart()
        monitor = scope.launch { monitorLoop() }
    }

    private suspend fun monitorLoop() {
        // IMP-155: offline pause — while the device has no internet the
        // loop sleeps the backoff's full cap instead of retrying in
        // lockstep; a 429's Retry-After (when the failure carries one)
        // stretches the wait further, capped by ChannelBackoff.
        val backoff = ChannelBackoff(online = ::isOnline)
        while (currentCoroutineContext().isActive && isEnabled()) {
            try {
                runSession {
                    setState(ChannelConnectionState.Connected)
                    mirrorSettingsPrefs()
                    backoff.reset()
                }
                if (sessionRestartMs > 0) {
                    setState(ChannelConnectionState.Connecting)
                    delay(sessionRestartMs)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isRevoked(e)) {
                    DiagLog.warn(tag, "Credentials rejected: ${e.message}")
                    saveEnabled(false)
                    setState(ChannelConnectionState.NeedsBinding)
                    mirrorSettingsPrefs()
                    runCatching { app.stopService(Intent(app, service)) }
                    return
                }
                DiagLog.warn(tag, "Connection failed", e)
                onSessionFailure(e)
                setState(ChannelConnectionState.Failed(failureMessage(e)))
                mirrorSettingsPrefs()
                delay(backoff.nextDelayWhileOffline(retryAfterHeaderOf(e)))
            }
        }
    }

    /** True when some network reports INTERNET. Defensive (true on any read failure, same idiom as BuiltinShellManager.wifiConnected). */
    private fun isOnline(): Boolean = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return false
        @Suppress("DEPRECATION")
        cm.allNetworks.any {
            cm.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }
    }.getOrDefault(true)

    /**
     * IMP-155: best-effort Retry-After extraction from a session failure —
     * a message naming `Retry-After: <value>` (the Discord/Slack adapters'
     * own rate-limit surfaces) or a bare retry-after hint in the message.
     * Null when the failure carries no such hint (plain backoff applies).
     */
    private fun retryAfterHeaderOf(e: Exception): String? {
        // IMP-155: TelegramApiException carries the server's retry-after
        // seconds in a typed field (429); its message names no header, so
        // the regex path below would miss it entirely.
        if (e is com.example.shiina.core.cap.telegram.TelegramApiException) {
            e.retryAfterSec?.let { return it.toString() }
        }
        val msg = e.message ?: return null
        val labelled = Regex("""Retry-After:\s*([^\s,;]+)""", RegexOption.IGNORE_CASE).find(msg)
        if (labelled != null) return labelled.groupValues[1]
        val bare = Regex("""retry[_ ]?after=([^\s,;]+)""", RegexOption.IGNORE_CASE).find(msg)
        return bare?.groupValues?.get(1)
    }

    companion object {
        /** Last-active stamps for default owner-delivery channel choice (Shiina ChannelActivity). */
        fun init() { /* prefs-backed, no init needed */ }

    }
}

/** Owner last-active stamps in SharedPreferences (Shiina ChannelActivity). */
object ChannelActivity {
    private const val PREFS = "channel_activity"

    fun touch(context: Context, channelId: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(channelId, System.currentTimeMillis()).apply()
    }

    fun lastActive(context: Context): Map<String, Long> =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
            .mapNotNull { (k, v) -> (v as? Long)?.let { k to it } }.toMap()
}

/** Starts a channel keep-alive foreground service; failure becomes state, never a crash (Shiina startChannelService). */
fun Context.startChannelService(service: Class<out android.app.Service>, onFailure: (Throwable) -> Unit) {
    runCatching { startForegroundService(Intent(this, service)) }
        .onSuccess { if (it == null) onFailure(IllegalStateException("startForegroundService returned null")) }
        .onFailure(onFailure)
}
