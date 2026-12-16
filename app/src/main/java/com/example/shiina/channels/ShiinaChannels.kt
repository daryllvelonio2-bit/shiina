package com.example.shiina.channels

import android.content.Context
import com.example.shiina.core.run.Channel
import com.example.shiina.core.run.Outbox

/**
 * P199 app-side registry of the four channel runtimes (Shiina
 * `RemoteChannels`, trimmed: no remote-unlock — Shiina has no unlock
 * capability wired; named for the host).
 *
 * Lazily built per id so merely asking about one channel never constructs
 * the others. The host (ShiinaApplication) calls [installTaskRoute] +
 * [installOutbox] once; [ensureRunningAll] at process start when bindings
 * are on; [stopAll] on backup-import shutdown.
 */
object ShiinaChannels {

    private val lock = Any()
    private val runtimes = HashMap<String, ChannelLinkRuntime>()
    private var appContext: Context? = null

    private fun app(context: Context): Context {
        val existing = appContext
        if (existing != null) return existing
        return synchronized(lock) {
            appContext ?: context.applicationContext.also { appContext = it }
        }
    }

    fun telegram(context: Context): TelegramRuntime = runtimeFor(context, ChannelCatalog.TELEGRAM) { ctx ->
        TelegramRuntime(ctx)
    } as TelegramRuntime

    fun discord(context: Context): DiscordRuntime = runtimeFor(context, ChannelCatalog.DISCORD) { ctx ->
        DiscordRuntime(ctx)
    } as DiscordRuntime

    fun slack(context: Context): SlackRuntime = runtimeFor(context, ChannelCatalog.SLACK) { ctx ->
        SlackRuntime(ctx)
    } as SlackRuntime

    fun wechat(context: Context): WechatRuntime = runtimeFor(context, ChannelCatalog.WECHAT) { ctx ->
        WechatRuntime(ctx)
    } as WechatRuntime

    fun runtimeFor(context: Context, id: String): ChannelLinkRuntime? = when (id) {
        ChannelCatalog.TELEGRAM -> telegram(context)
        ChannelCatalog.DISCORD -> discord(context)
        ChannelCatalog.SLACK -> slack(context)
        ChannelCatalog.WECHAT -> wechat(context)
        else -> null
    }

    fun channelFor(context: Context, id: String): Channel? = runtimeFor(context, id)?.channel

    private fun runtimeFor(context: Context, id: String, build: (Context) -> ChannelLinkRuntime): ChannelLinkRuntime {
        val ctx = app(context)
        synchronized(lock) {
            runtimes[id]?.let { return it }
            val created = build(ctx)
            runtimes[id] = created
            return created
        }
    }

    /** Bound + enabled runtimes, in catalogue order (owner-delivery default order). */
    fun all(context: Context): List<ChannelLinkRuntime> = listOf(
        telegram(context), discord(context), slack(context), wechat(context),
    )

    /** Host wires the task engine route once (ShiinaApp: ChatState-backed). */
    fun installTaskRoute(context: Context, route: ChannelTaskRoute) {
        all(context).forEach { it.taskRoute = route }
    }

    /** Host installs the durable outbox once (filesDir/channels/outbox.json). */
    fun installOutbox(context: Context, outbox: Outbox) {
        all(context).forEach { it.installOutbox(outbox) }
    }

    /** Start keep-alives for bound+enabled channels; one failure never blocks the rest. */
    fun ensureRunningAll(context: Context) {
        all(context).forEach { runCatching { it.ensureRunning() } }
    }

    /** Stop listeners + keep-alive services (backup import / app shutdown). */
    fun stopAll(context: Context) {
        all(context).forEach { runtime ->
            runCatching { runtime.stop() }
            runCatching { context.applicationContext.stopService(android.content.Intent(context, runtime.service)) }
        }
    }

    /**
     * Owner-delivery targets (bound + enabled), most-recently-active
     * first (Shiina ownerTargets): the default channel for owner pushes
     * when the model names none.
     */
    fun ownerTargets(context: Context): List<com.example.shiina.core.run.ChannelPeer> {
        val lastActive = ChannelActivity.lastActive(app(context))
        return all(context)
            .mapIndexedNotNull { index, runtime ->
                runCatching { runtime.ownerDeliveryPeer() }.getOrNull()?.let { peer ->
                    Triple(peer, lastActive[peer.channelId] ?: Long.MIN_VALUE, index)
                }
            }
            .sortedWith(compareByDescending<Triple<com.example.shiina.core.run.ChannelPeer, Long, Int>> { it.second }.thenBy { it.third })
            .map { it.first }
    }
}
