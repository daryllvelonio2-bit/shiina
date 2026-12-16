package com.example.shiina.core.remote

/**
 * What the "at a distance" row on the connection page says, as one word a person reads: off, one step
 * left (signed in but Funnel not on yet), connecting, ready, or needs action (a failure, or a gateway
 * that refuses the pairing). Decided here so the page shows the same thing for both remote paths, the
 * built-in Tailscale node and the self-hosted gateway.
 */
enum class RemoteStage {
    Off,
    OneStepLeft,
    Connecting,
    Ready,
    NeedsAction,
    ;

    companion object {
        /** [tailscale] is the node's state, null when this build has no Tailscale; the gateway is described by [paired] and [relay]. */
        fun of(
            tailscale: TailscaleNode.State?,
            relayPaired: Boolean,
            relay: RelayState,
            tailscaleOn: Boolean,
            relayOn: Boolean,
        ): RemoteStage = when {
            tailscaleOn && tailscale != null -> when (tailscale) {
                is TailscaleNode.State.Ready -> Ready
                is TailscaleNode.State.Funnel, is TailscaleNode.State.Login -> OneStepLeft
                is TailscaleNode.State.Starting -> Connecting
                is TailscaleNode.State.Failed -> NeedsAction
                TailscaleNode.State.Off -> Off
            }
            !relayOn -> Off
            !relayPaired -> OneStepLeft
            else -> when (relay) {
                RelayState.Online -> Ready
                RelayState.Connecting -> Connecting
                RelayState.Off, RelayState.Offline -> Off
                RelayState.Unauthorized, RelayState.Incompatible -> NeedsAction
            }
        }

        /** The row's wording. */
        fun label(stage: RemoteStage): String = when (stage) {
            Off -> "Off"
            OneStepLeft -> "One step left"
            Connecting -> "Connecting"
            Ready -> "Ready"
            NeedsAction -> "Needs action"
        }
    }
}