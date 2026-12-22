package com.example.shiina.remoteapp

import android.content.Context
import android.net.Uri
import android.os.Build
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import android.telephony.TelephonyManager
import com.example.shiina.calls.CallStateHolder
import com.example.shiina.calls.realSimList
import com.example.shiina.core.calls.PhoneCallPort
import com.example.shiina.core.calls.PhoneCallTask
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * P203 — app-side core [PhoneCallPort] over Shiina's live Telecom holder
 * ([CallStateHolder], fed by ShiinaInCallService) for the computer-facing
 * call tools (`shiina_call_state/dial/answer/hangup/takeover` in core
 * [com.example.shiina.core.remote.CallTools]). Every answer/hangup acts on the exact Telecom call behind
 * the reported `call_id` ([CallStateHolder.LiveCall.phoneCallId]); a
 * changed call is refused, never guessed at.
 *
 * Honest bounds (this is a port adapter, not Shiina's CallRuntime):
 * - [state] reports the real readiness checklist, SIMs and live call.
 * - [dial] places a real Telecom call only when the checklist is fully
 *   ready (default phone app + permissions + bound in-call service);
 *   any blocker is returned as the refusal message. A dial carrying an
 *   AI [PhoneCallTask] brief is refused: Shiina has no host call runtime
 *   that runs a briefed AI conversation for remote-originated calls yet
 *   (the in-app call screens wire their own host callbacks), and silently
 *   placing a plain call would pretend the brief was honoured. SIM
 *   selection beyond a single subscription is refused instead of
 *   silently using the default SIM.
 * - [answer] answers with audio only (the AI audio path is not attached
 *   on this route); [takeover] honestly reports there is no AI audio
 *   session to hand back on calls placed/answered through this port.
 */
class TelecomCallPort(context: Context) : PhoneCallPort {

    private val app = context.applicationContext

    override suspend fun state(): JsonObject = snapshot()

    override suspend fun dial(
        number: String,
        simId: String?,
        task: PhoneCallTask?,
        ownerConversationId: String?,
    ): JsonObject {
        // IMP-143: system emergency-number check (region-aware) in front
        // of the pure shape blocker — 911/112/999 literals miss regional
        // codes (e.g. 117/110/000) and formatted variants.
        if (isEmergencyNumber(app, number)) {
            return result(false, "Emergency numbers cannot be dialled from this tool")
        }
        dialBlocker(number)?.let { blocker ->
            return result(false, blocker)
        }
        if (task != null) {
            return result(
                false,
                "AI call briefs from remote calls are not wired yet (no host call runtime for " +
                    "remote-originated calls); dial without a task from the phone's call screen instead.",
            )
        }
        val checklist = CallStateHolder.checklist(app)
        checklist.firstBlocker?.let { blocker ->
            return result(false, "Not ready to dial: $blocker")
        }
        val sims = realSimList(app).first
        if (simId != null && sims.size > 1 && sims.none { it.simId == simId }) {
            return result(false, "Unknown sim_id $simId; pass one from shiina_call_state sims.")
        }
        if (simId != null && sims.size > 1) {
            return result(false, "SIM selection is not supported by this build; omit sim_id when the default SIM is acceptable.")
        }
        val telecom = app.getSystemService(TelecomManager::class.java)
            ?: return result(false, "TelecomManager unavailable on this phone.")
        return try {
            telecom.placeCall(Uri.parse("tel:${Uri.encode(number.trim())}"), null)
            result(true, "Dial submitted. This is not proof of connection; follow shiina_call_state.")
        } catch (e: Exception) {
            result(false, "Dial failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    override suspend fun answer(callId: String): JsonObject {
        val live = currentCall(callId) ?: return result(false, callChangedMessage(callId))
        val call = CallStateHolder.telecomCall()
            ?: return result(false, "No live Telecom call behind call_id $callId.")
        if (!live.isRinging) {
            return result(false, "Call $callId is not ringing (state=${live.state}); not answering a changed call.")
        }
        return try {
            @Suppress("DEPRECATION")
            call.answer(VideoProfile.STATE_AUDIO_ONLY)
            result(true, "Answer sent for call $callId.")
        } catch (e: Exception) {
            result(false, "Answer failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    override suspend fun hangup(callId: String): JsonObject {
        val live = currentCall(callId) ?: return result(false, callChangedMessage(callId))
        val call = CallStateHolder.telecomCall()
            ?: return result(false, "No live Telecom call behind call_id $callId.")
        return try {
            call.disconnect()
            result(true, "Hangup sent for call $callId.")
        } catch (e: Exception) {
            result(false, "Hangup failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    override suspend fun takeover(): JsonObject =
        result(false, "No AI audio session is attached to calls on this route, so there is nothing to hand back.")

    private fun currentCall(callId: String) =
        CallStateHolder.current.value?.takeIf { it.phoneCallId == callId }

    private fun callChangedMessage(callId: String): String {
        val live = CallStateHolder.current.value
        return if (live == null) {
            "No live call for call_id $callId; check shiina_call_state."
        } else {
            "Call changed since shiina_call_state (live call_id is ${live.phoneCallId}); not acting on the replacement automatically."
        }
    }

    private fun result(ok: Boolean, message: String): JsonObject = buildJsonObject {
        put("ok", ok)
        put("message", message)
        put("call", snapshot())
    }

    private fun snapshot(): JsonObject = buildJsonObject {
        val checklist = CallStateHolder.checklist(app)
        val live = CallStateHolder.current.value
        put("ready", checklist.ready)
        checklist.firstBlocker?.let { put("blocker", it) }
        put("is_default_dialer", checklist.isDefaultDialer)
        put("in_call_service_bound", checklist.inCallServiceBound)
        put("service_ready", checklist.inCallServiceBound)
        put("dial_ready", checklist.ready)
        live?.let {
            put("call_id", it.phoneCallId)
            put("direction", it.direction)
            it.number?.let { n -> put("number", n) }
            put("call_state", it.state)
            put("ringing", it.isRinging)
            put("active", it.isActive)
        }
        if (live == null) put("phase", "idle")
        val (sims, simError) = realSimList(app)
        put("sims", buildJsonArray {
            sims.forEach { sim ->
                add(buildJsonObject {
                    put("id", sim.simId)
                    put("label", sim.label)
                    put("default", sims.size == 1)
                })
            }
        })
        simError?.let { put("sim_error", it) }
    }

    companion object {
        /**
         * Pure dial-number gate (unit-tested): rejects blanks, letters,
         * USSD/MMI codes (anything containing `*`, or a `#` that is not a
         * single trailing pause marker), and emergency numbers. Returns
         * the refusal reason, or null when the number may be dialled.
         * The agent-facing tools already bound length; this is the port's
         * own safety line, applied before any Telecom call.
         */
        internal fun dialBlocker(number: String): String? {
            val trimmed = number.trim()
            if (trimmed.isEmpty()) return "number is required"
            if (trimmed.any { it.isLetter() }) return "number must be a phone number, not text"
            if ('*' in trimmed) return "USSD/MMI codes cannot be dialled"
            val withoutTrailingHash = trimmed.removeSuffix("#")
            if ('#' in withoutTrailingHash) return "number contains an unexpected '#'"
            val digits = withoutTrailingHash.filter { it.isDigit() }
            if (digits.length < 3) return "number is too short"
            if (digits == "911" || digits == "112" || digits == "999") {
                return "Emergency numbers cannot be dialled from this tool"
            }
            return null
        }

        /** Region-aware emergency check (IMP-143): TelephonyManager on
         *  API 26+, literal fallbacks below. Service/context problems
         *  fall through to [dialBlocker]'s literal check, never crash. */
        internal fun isEmergencyNumber(context: Context, number: String): Boolean {
            val digits = number.filter { it.isDigit() }
            if (digits.isEmpty()) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                if (tm != null && runCatching { tm.isEmergencyNumber(digits) }.getOrDefault(false)) return true
            }
            return digits == "911" || digits == "112" || digits == "999"
        }
    }
}
