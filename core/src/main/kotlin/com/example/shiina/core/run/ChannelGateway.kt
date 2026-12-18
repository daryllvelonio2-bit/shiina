package com.example.shiina.core.run

import com.example.shiina.core.action.ConfirmChoice

/**
 * Channel inbound traffic is verified here for owner, question id, and confirmation permission; ordinary new messages always start a new task, except stop commands ([ChannelCommands]) and
 * replies while waiting for consent (replying "1" agrees, everything else counts as disagreeing).
 */
class ChannelGateway(
    private val owners: OwnerIdentity,
    private val activeAsk: (String) -> Delivery.Ask?,
    private val route: Route,
) {
    interface Route {
        suspend fun newTask(peer: ChannelPeer, messageId: String, text: String)
        suspend fun answer(threadId: String, askId: String, text: String): Boolean
        suspend fun confirm(threadId: String, askId: String, choice: ConfirmChoice): Boolean
        suspend fun stop(runId: RunId)
        suspend fun cancelAsk(threadId: String)
        /**
         * The owner sent a stop command ([ChannelCommands.isStop]): stop the running and queued tasks in this conversation, and try to reply with a line.
         * Unsupported channels are treated as new tasks as usual.
         */
        suspend fun stopThread(peer: ChannelPeer, messageId: String, text: String) = newTask(peer, messageId, text)
    }

    fun start(channel: Channel): AutoCloseable = channel.start(ChannelInputSink { input ->
        if (input.peer.channelId != channel.id || !owners.isOwner(input.peer)) return@ChannelInputSink
        when (input) {
            is ChannelInput.Stop -> route.stop(input.runId)
            is ChannelInput.Text -> {
                // A stop command does not queue behind a stuck task (#861); an explicit reply to a Shiina question is still handled as an answer
                if (input.replyToAskId == null && ChannelCommands.isStop(input.text)) {
                    route.stopThread(input.peer, input.messageId, input.text)
                    channel.acknowledge(input.messageId)
                    return@ChannelInputSink
                }
                val ask = activeAsk(input.peer.threadId)
                // Waiting for the owner's consent (dialling, reset-and-wipe): replying "1" is agreement, any other reply is disagreement, and no new task is started
                if (ask?.kind == Delivery.Ask.Kind.Confirm && (input.replyToAskId == null || input.replyToAskId == ask.askId)) {
                    val approve = ChannelCommands.isApproval(input.text)
                    // That question just ended: "1" is dropped, and anything else is treated as a new task as usual
                    if (route.confirm(input.peer.threadId, ask.askId, if (approve) ConfirmChoice.Once else ConfirmChoice.Deny) || approve) {
                        channel.acknowledge(input.messageId)
                    } else {
                        route.newTask(input.peer, input.messageId, input.text)
                        channel.acknowledge(input.messageId)
                    }
                    return@ChannelInputSink
                }
                if (input.replyToAskId != null && ask?.askId == input.replyToAskId && ask.kind == Delivery.Ask.Kind.Input) {
                    if (route.answer(input.peer.threadId, ask.askId, input.text)) channel.acknowledge(input.messageId)
                } else if (input.replyToAskId != null && input.requireMatchingAsk) {
                    channel.acknowledge(input.messageId)
                } else {
                    if (ask != null) route.cancelAsk(input.peer.threadId)
                    route.newTask(input.peer, input.messageId, input.text)
                    // Accepted as a task (or deduped downstream by message id): acknowledge so
                    // the channel journal drops it instead of replaying the same message on
                    // every poll (Mika acknowledges in TaskLaunchOps after start/queue/duplicate;
                    // Shiina's chat route bypasses that seam, so the gateway acks here).
                    channel.acknowledge(input.messageId)
                }
            }
            is ChannelInput.Confirm -> {
                val ask = activeAsk(input.peer.threadId)
                if (ask?.askId == input.askId && ask.kind == Delivery.Ask.Kind.Confirm && channel.confirms) {
                    route.confirm(input.peer.threadId, ask.askId, input.choice)
                }
            }
        }
    })
}
