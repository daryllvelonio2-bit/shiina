package com.example.shiina.task

import android.content.Context
import com.example.shiina.chat.ChatLoopRunner
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.run.Channel
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.Outbox

/**
 * P24/P31 host seam: the one place [TaskService] gets everything it cannot
 * build itself (the system instantiates a Service with no constructor).
 *
 * The host (ChatModels/ShiinaApp — see the adoption lines in TaskService's
 * KDoc) registers one implementation in [TaskService.hostPort] before it
 * calls [TaskService.start]. Every method returns null/empty honestly when
 * the host has no real thing to give — the service then refuses to start
 * the run instead of faking one. No implementation ships in this package.
 */
interface TaskHostPort {
    /** A fresh [ChatLoopRunner] for [conversationId], or null if the host cannot build one now. */
    fun createRunner(context: Context, conversationId: String): ChatLoopRunner?

    /** The configured chat model for a new run, or null when no provider/model is configured. */
    fun modelFor(context: Context): ChatModel?

    /** Prior turns of [conversationId] for the run's context; empty when the host has none. */
    fun priorTurnsFor(conversationId: String): List<Turn>

    /** The real core [Channel] for [peer], or null when no such channel is installed/alive. */
    fun channelFor(peer: ChannelPeer): Channel?

    /** The host's one durable outbox (ResultDelivery's ledger). */
    val outbox: Outbox
}

/**
 * P31 channel port for [FollowUpHostGlue]'s ResultDelivery calls: resolves a
 * peer to its real core [Channel], or null. Returning null means "not
 * delivered anywhere" — the glue reports that instead of pretending a send.
 */
fun interface TaskResultChannelPort {
    fun channelFor(peer: ChannelPeer): Channel?
}
