package com.example.shiina.core.run

/** Questions are issued by the AgentLoop and delivered by the current channel; answers still come back only through RunInbox. */
interface Interaction {
    suspend fun publish(ask: Delivery.Ask): DeliveryState
    fun resolved(askId: String)
    /** Questions go to the owner's messaging channel (not an on-phone card): tasks away from the phone (scheduled ones) can still ask the owner through it. */
    val remote: Boolean get() = false
}

/** Today's UI and notifications are shown by subscribing to App state; publishing counts as visible. */
object LocalInteraction : Interaction {
    override suspend fun publish(ask: Delivery.Ask) = DeliveryState.Delivered
    override fun resolved(askId: String) = Unit
}

class ChannelInteraction(
    private val outbox: Outbox,
    private val channel: Channel,
    private val peer: ChannelPeer,
    /** The asking task ([RunDeliveryIds]); with it attached, the channel can match the question to this task's other messages. */
    private val runKey: String? = null,
    override val remote: Boolean = false,
    /** How a confirmation question is phrased in the channel (telling the owner to reply "1" to approve); null sends it as-is. */
    private val confirmText: ((String) -> String)? = null,
) : Interaction {
    override suspend fun publish(ask: Delivery.Ask): DeliveryState {
        val worded = if (ask.kind == Delivery.Ask.Kind.Confirm && confirmText != null) ask.copy(text = confirmText.invoke(ask.text)) else ask
        return outbox.deliver(channel, peer, if (runKey == null) worded else worded.copy(id = RunDeliveryIds.ask(runKey, worded.id))).state
    }
    override fun resolved(askId: String) = Unit
}
