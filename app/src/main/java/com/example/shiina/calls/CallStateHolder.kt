package com.example.shiina.calls

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telecom.Call
import android.telecom.InCallService
import android.telecom.TelecomManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

/**
 * Live state of the (single) current phone call, fed by [ShiinaInCallService]
 * callbacks (P161). The host UI and the core `PhoneCallPort` adapter both read
 * this holder; nothing writes a call state the Telecom framework did not
 * report — when there is no call, [current] is null and [checklist] says why
 * calls cannot be handled yet.
 */
object CallStateHolder {

    /** One live call as reported by Telecom. */
    data class LiveCall(
        val telecomId: String,
        val phoneCallId: String = UUID.randomUUID().toString().take(12),
        val number: String? = null,
        val direction: String = "unknown", // incoming | outgoing | unknown
        val state: Int = Call.STATE_NEW,
        val startedAtMillis: Long = System.currentTimeMillis(),
        val connectedAtMillis: Long? = null,
        val connectDurationMillis: Long? = null,
        /** IMP-141 audio controls: current route (Call.AudioState.ROUTE_*)
         *  and mute, mirrored from Telecom; -1/0 when unknown. */
        val audioRoute: Int = -1,
        val audioMuted: Boolean = false,
        val supportedAudioRoutes: Int = 0,
    ) {
        val isRinging: Boolean get() = state == Call.STATE_RINGING
        val isActive: Boolean get() = state == Call.STATE_ACTIVE
        val isEnded: Boolean get() = state == Call.STATE_DISCONNECTED || state == Call.STATE_DISCONNECTING
    }

    /**
     * Honest readiness checklist (P162). Every line is computed from a real
     * check at read time — never a stored claim.
     */
    data class Checklist(
        val isDefaultDialer: Boolean,
        val hasAnswerPhoneCalls: Boolean,
        val hasReadPhoneState: Boolean,
        val hasRecordAudio: Boolean,
        val hasCallPhone: Boolean,
        val inCallServiceBound: Boolean,
        val simCount: Int,
        val simError: String? = null,
    ) {
        /** First unmet requirement, in the order the user must fix them; null = ready. */
        val firstBlocker: String? get() = when {
            !isDefaultDialer -> "not default dialer"
            !hasAnswerPhoneCalls -> "permission_missing: ANSWER_PHONE_CALLS"
            !hasReadPhoneState -> "permission_missing: READ_PHONE_STATE"
            !hasCallPhone -> "permission_missing: CALL_PHONE"
            !hasRecordAudio -> "permission_missing: RECORD_AUDIO"
            !inCallServiceBound -> "in-call service not bound (set as default phone app, then reopen)"
            else -> null
        }
        val ready: Boolean get() = firstBlocker == null
    }

    private val _current = MutableStateFlow<LiveCall?>(null)
    /** The current call, or null when Telecom reports none. */
    val current: StateFlow<LiveCall?> = _current.asStateFlow()

    private val _bound = MutableStateFlow(false)
    /** True between onBind/onUnbind of [ShiinaInCallService]. */
    val serviceBound: StateFlow<Boolean> = _bound.asStateFlow()

    // Telecom Call objects are held only here (and only while live) so the
    // port adapter can answer/hangup the exact call. Cleared on removal.
    private var liveTelecomCall: Call? = null

    internal fun onServiceBound() = _bound.update { true }
    internal fun onServiceUnbound() {
        _bound.update { false }
        liveTelecomCall = null
        _current.update { null }
    }

    internal fun onCallAdded(call: Call) {
        liveTelecomCall = call
        _current.update { call.toLive(stateOf(it)) }
    }

    internal fun onCallStateChanged(call: Call) {
        liveTelecomCall = call
        _current.update { call.toLive(stateOf(it)) }
    }

    /** IMP-141: audio route/mute mirrored from Telecom's audio-state callback. */
    internal fun onAudioStateChanged(audioState: android.telecom.CallAudioState) {
        _current.update { cur ->
            cur?.copy(
                audioRoute = audioState.route,
                audioMuted = audioState.isMuted,
                supportedAudioRoutes = audioState.supportedRouteMask,
            ) ?: cur
        }
    }

    /** IMP-141 audio callback registered by [ShiinaInCallService] while
     *  bound: routes the request to the framework's audio switch. */
    @Volatile var audioRouteRequest: ((Int) -> Boolean)? = null

    /** Switch the live call's audio route (speaker/bluetooth/earpiece/wired).
     *  False when no call is live or no service is bound to apply it. */
    fun setAudioRoute(route: Int): Boolean {
        if (liveTelecomCall == null) return false
        return audioRouteRequest?.invoke(route) == true
    }

    /** Mute/unmute the live call's microphone via the bound service
     *  (InCallService.setMuted is the public API; Call has no mute). */
    @Volatile var muteRequest: ((Boolean) -> Boolean)? = null

    fun setMuted(muted: Boolean): Boolean {
        if (liveTelecomCall == null) return false
        return muteRequest?.invoke(muted) == true
    }

    internal fun onCallRemoved(call: Call) {
        if (liveTelecomCall == call) liveTelecomCall = null
        val removedKey = call.details?.creationTimeMillis?.takeIf { it > 0 }?.toString()
        _current.update { cur ->
            if (cur == null || (removedKey != null && cur.telecomId == removedKey)) null else cur
        }
    }

    /** The exact Telecom call behind [current], for answer/hangup by the adapter. */
    fun telecomCall(): Call? = liveTelecomCall

    private fun stateOf(previous: LiveCall?): LiveCall? = previous

    private fun Call.toLive(previous: LiveCall?): LiveCall {
        val now = System.currentTimeMillis()
        val d = details
        val liveState = d?.state ?: previous?.state ?: Call.STATE_NEW
        val connectedAt = if (liveState == Call.STATE_ACTIVE) {
            previous?.connectedAtMillis ?: now
        } else previous?.connectedAtMillis
        val number = d?.handle?.schemeSpecificPart
        val direction = when (d?.callDirection) {
            Call.Details.DIRECTION_INCOMING -> "incoming"
            Call.Details.DIRECTION_OUTGOING -> "outgoing"
            else -> previous?.direction ?: "unknown"
        }
        return LiveCall(
            // Call.getId()/Call.state are deprecated (API 31+/current): use Details.
            // Details.getId() only exists API 35+; creationTimeMillis is available on every API.
            telecomId = d?.creationTimeMillis?.takeIf { it > 0 }?.toString()
                ?: previous?.telecomId ?: "call-$now",
            phoneCallId = previous?.phoneCallId ?: UUID.randomUUID().toString().take(12),
            number = number ?: previous?.number,
            direction = direction,
            state = liveState,
            startedAtMillis = previous?.startedAtMillis ?: d?.creationTimeMillis?.takeIf { it > 0 } ?: now,
            connectedAtMillis = connectedAt,
            connectDurationMillis = d?.connectTimeMillis?.takeIf { it > 0 } ?: connectedAt?.let { now - it },
        )
    }

    // ------------------------------------------------------------ real checks

    fun isDefaultDialer(context: Context): Boolean {
        val tm = context.getSystemService(TelecomManager::class.java) ?: return false
        return tm.defaultDialerPackage == context.packageName
    }

    fun hasPermission(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** Real SIM subscription count; -1 with [Checklist.simError] when the read is not allowed/possible. */
    fun simCount(context: Context): Pair<Int, String?> {
        if (!hasPermission(context, Manifest.permission.READ_PHONE_STATE)) {
            return -1 to "permission_missing: READ_PHONE_STATE"
        }
        val sm = context.getSystemService(SubscriptionManager::class.java)
            ?: return -1 to "SubscriptionManager unavailable"
        return runCatching {
            @Suppress("MissingPermission")
            val count = sm.activeSubscriptionInfoCount
            count to null
        }.getOrElse { e -> -1 to (e.message ?: e.javaClass.simpleName) }
    }

    /** Live checklist, recomputed from real Telecom/permission state on every call. */
    fun checklist(context: Context): Checklist {
        val (sims, simError) = simCount(context)
        return Checklist(
            isDefaultDialer = isDefaultDialer(context),
            hasAnswerPhoneCalls = hasPermission(context, Manifest.permission.ANSWER_PHONE_CALLS),
            hasReadPhoneState = hasPermission(context, Manifest.permission.READ_PHONE_STATE),
            hasRecordAudio = hasPermission(context, Manifest.permission.RECORD_AUDIO),
            hasCallPhone = hasPermission(context, Manifest.permission.CALL_PHONE),
            inCallServiceBound = _bound.value,
            simCount = sims,
            simError = simError,
        )
    }
}
