package com.example.shiina.channels

import android.content.Context
import com.example.shiina.core.cap.wechat.WechatAccount
import com.example.shiina.core.cap.wechat.WechatApi
import com.example.shiina.core.cap.wechat.WechatHttpException
import com.example.shiina.core.cap.wechat.WechatQrStart
import com.example.shiina.core.net.NetProxy
import com.example.shiina.core.run.ChannelPeer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * P199 app-side WeChat runtime (Shiina `WechatRuntime`): ilink long-poll
 * session, QR login binding (confirm = bound owner + context token from
 * the next inbound message), keep-alive via [WechatKeepAliveService].
 * HTTP goes through NetProxy.shared (the settings proxy), as in Shiina.
 */
class WechatRuntime(
    context: Context,
    val runtimeState: WechatRuntimeState = WechatRuntimeState(context),
    client: OkHttpClient? = null,
) : ChannelLinkRuntime(context) {

    private val http = client ?: NetProxy.shared.client(
        NetProxy.shared.base().newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS),
    )
    private val api = WechatApi(http, runtimeState.channelVersion)

    override val channel = WechatChannelAdapter(
        state = runtimeState,
        api = api,
        images = ChannelImages(app.filesDir, ChannelImages.contentResolverOpener(app)),
        reportImageFailure = ::reportNotice,
        activeAsk = ::activeAsk,
    )

    override val service = WechatKeepAliveService::class.java
    override val tag = TAG

    override fun isBound() = runtimeState.account() != null
    override fun isEnabled() = runtimeState.enabled()
    override fun saveEnabled(enabled: Boolean) = runtimeState.setEnabled(enabled)
    override fun ownerPeer(): ChannelPeer? = runtimeState.account()?.let { ChannelPeer(WechatChannelAdapter.ID, it.ownerId, "") }
    override fun clearBinding() { runtimeState.clear() }
    /** WeChat can only actively send once a recent inbound left a contextToken. */
    override fun ownerDeliveryPeer(): ChannelPeer? = runtimeState.boundOwnerPeer()
    override fun isRevoked(e: Exception) = e is WechatHttpException && (e.httpCode == 401 || e.httpCode == 403)

    override suspend fun runSession(connected: () -> Unit) {
        channel.pollOnce()
        connected()
    }

    override fun setEnabled(enabled: Boolean) {
        if (enabled) check(runtimeState.account() != null) { "Bind WeChat before enabling it" }
        super.setEnabled(enabled)
    }

    suspend fun startLogin(): WechatQrStart = withContext(kotlinx.coroutines.Dispatchers.IO) { api.startLogin() }

    /**
     * QR wait loop: cancelled waits stop only this wait, never the bound
     * monitor. On confirm: rebind owners, save, enable, restart monitor.
     */
    suspend fun awaitLogin(qrcode: String): WechatAccount? {
        require(qrcode.isNotBlank()) { "Missing QR code key" }
        while (currentCoroutineContext().isActive) {
            val status = withContext(kotlinx.coroutines.Dispatchers.IO) { api.pollLogin(qrcode) }
            status.account()?.let { account ->
                runtimeState.account()?.let { old -> owners.unbind(ChannelPeer(WechatChannelAdapter.ID, old.ownerId, "")) }
                runtimeState.mirrorBinding(account)
                owners.bind(ChannelPeer(WechatChannelAdapter.ID, account.ownerId, ""))
                restartMonitor()
                ensureRunning()
                return account
            }
            if (status.status == "expired") return null
            if (status.status == "confirmed") throw IllegalStateException("Incomplete confirmed login response")
            if (status.status != "wait") delay(1_000)
        }
        return null
    }

    companion object {
        private const val TAG = "ShiinaWechat"
    }
}
