package com.example.shiina.channels

import android.content.Context
import com.example.shiina.core.cap.channel.ChannelOwnerPort
import com.example.shiina.core.cap.channel.ChannelOwnerResult
import com.example.shiina.diagnostics.DiagLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/**
 * P120: app-side [ChannelOwnerPort] behind core's `channel_send_owner` tool.
 * Wires `toolDispatcher(channelOwner = ...)` to the real persisted bindings
 * in [ChannelStore] (`filesDir/channels/channels.json`, tokens sealed).
 *
 * Semantics follow Mika's AndroidChannelOwnerPort, adapted to what Shiina
 * has (no ChannelRuntime/Outbox/gateway — sends go straight to the vendor
 * HTTP APIs via [ChannelProbe.sendToOwner]):
 * - Construction snapshots the bound targets (token saved + connect on +
 *   owner chat set, in [ChannelCatalog] order = [ChannelOwnerPort.channels]
 *   order; the first is the default when the model names no channel).
 * - At send time the binding is re-read and compared: a channel unbound,
 *   edited or paused mid-run reports Unavailable and sends nothing.
 * - Same-run/same-text idempotence: one (runKey, channel, text) push is
 *   attempted at most once per port instance; a repeat call returns the
 *   first outcome without re-sending (Mika's Outbox dedup, minus the
 *   durable outbox — nothing here survives a process death, and the
 *   outcome line says delivery was handed to the channel, never "read").
 * - WeChat is bound-visible but has no send path (missing `channelVersion`
 *   + live `contextToken`, see [ChannelProbe.wechatSendUnavailableLine]):
 *   sends to it report Unavailable honestly instead of faking delivery.
 * - Outcomes are stamped into the channel's persisted `lastSendAtMs`/
 *   `lastSendResult` (the same row the editor's "Last test message" shows)
 *   and mirrored to DiagLog as `channel_send_owner` with the status only —
 *   the message text itself never enters the log.
 */
class AndroidChannelOwnerPort(
    context: Context,
    private val runKey: String,
) : ChannelOwnerPort {

    private val appContext = context.applicationContext

    /** Snapshot taken at construction (run start), like Mika's `expected`. */
    private val expected: List<ChannelConfig> = boundConfigs()

    private val attempted = mutableSetOf<String>()
    private var firstOutcome: ChannelOwnerResult? = null

    override fun channels(): List<String> = expected.map { it.id }

    override suspend fun send(text: String, channel: String?): ChannelOwnerResult {
        val target = if (channel == null) {
            expected.firstOrNull()
        } else {
            expected.firstOrNull { it.id == channel }
        }
        if (target == null) {
            return ChannelOwnerResult(
                ChannelOwnerResult.Status.Unavailable,
                if (channel == null) {
                    "No messaging chat is bound to the owner; nothing was sent."
                } else {
                    "The owner has no bound $channel chat; nothing was sent. Bound: ${channels().joinToString().ifEmpty { "none" }}."
                },
            )
        }
        // Re-read at send time: binding changed/paused mid-run = unavailable.
        val current = boundConfigs().firstOrNull { it.id == target.id }
        if (current == null ||
            current.token != target.token ||
            current.ownerChatId != target.ownerChatId
        ) {
            return ChannelOwnerResult(
                ChannelOwnerResult.Status.Unavailable,
                "The ${target.id} binding changed or was paused during this run; nothing was sent.",
            )
        }
        val dedupKey = target.id + "\u0000" + sha256(text)
        if (!attempted.add(dedupKey)) {
            return firstOutcome ?: ChannelOwnerResult(
                ChannelOwnerResult.Status.Uncertain,
                "This exact message was already handed to ${target.id} in this run; it was not resent.",
            )
        }
        val outcome = withContext(Dispatchers.IO) { ChannelProbe.sendToOwner(current, text) }
        // Stamp the persisted row the channel editor shows (best-effort).
        runCatching {
            ChannelStore.save(
                appContext,
                current.copy(lastSendAtMs = outcome.atMs, lastSendResult = outcome.line),
            )
        }
        DiagLog.record("channel_send_owner", "${target.id} ${statusName(outcome)}")
        return ChannelOwnerResult(statusOf(outcome), outcome.line).also { firstOutcome = it }
    }

    /** Bound = token saved + connect on + owner chat set (ChannelStore semantics). */
    private fun boundConfigs(): List<ChannelConfig> =
        ChannelStore.loadAll(appContext).filter {
            it.token.isNotBlank() && it.connectEnabled && it.ownerChatId.isNotBlank()
        }

    private fun statusOf(outcome: ChannelProbe.OwnerPushOutcome): ChannelOwnerResult.Status = when {
        outcome.accepted -> ChannelOwnerResult.Status.Delivered
        outcome.uncertain -> ChannelOwnerResult.Status.Uncertain
        // WeChat bound but unsendable: the binding is real, the exit is not.
        else -> ChannelOwnerResult.Status.Unavailable
    }

    private fun statusName(outcome: ChannelProbe.OwnerPushOutcome): String = when {
        outcome.accepted -> "delivered"
        outcome.uncertain -> "uncertain"
        else -> "unavailable_or_failed"
    }

    private fun sha256(text: String): String = MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(32)
}
