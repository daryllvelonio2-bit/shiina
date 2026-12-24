package com.example.shiina.calls

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalMinimumInteractiveComponentEnforcement
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * IMP-179: full interactive active-call screen for the default-dialer
 * [ShiinaInCallService]. Everything here acts on the one live Telecom
 * call mirrored in [CallStateHolder] — Answer/Decline/Hangup, Mute,
 * speaker toggle, audio-route picker (from Telecom's supported-route
 * mask), Hold/Resume (only when Telecom advertises hold support),
 * Swap/Merge (likewise capability-gated), DTMF keypad, and the AI
 * Assist toggle — and reports refusals plainly. Caller ID is a real
 * Contacts lookup (READ_CONTACTS when granted; otherwise Telecom's own
 * display name, else the raw number, never a guessed name).
 *
 * This screen only renders/actions while a call is live; with no call
 * it says so and offers nothing that could pretend to control one.
 * The in-call service stays the Telecom owner — this page is just its
 * face. [ShiinaInCallService] raises MainActivity on every added call,
 * and the host auto-navigates here while a call is live (see
 * ShiinaApp wiring) until the user leaves manually.
 *
 * IMP-180: live captions below the controls — settled lines from
 * [LiveTranscriptionHost] (the service's mic/VAD transcription), each
 * labelled by source ("Mic" = this device's microphone capture). When
 * no transcription is attached (mic unavailable, call not yet active),
 * the honest note says so; the remote party's cellular audio is never
 * tapped, so captions are mic-side only and the screen never claims
 * otherwise.
 */

/** Real Contacts display name for [number], or null (no permission / no match / no number). */
internal suspend fun contactNameFor(context: Context, number: String?): String? {
    val digits = normalizeNumber(number).removePrefix("+")
    if (digits.length < 7) return null
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
        return null
    }
    return withContext(Dispatchers.IO) {
        runCatching {
            val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
            )
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                var found: String? = null
                while (cursor.moveToNext()) {
                    val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    val stored = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else ""
                    val normalized = normalizeNumber(stored).removePrefix("+")
                    // Suffix identity (>= last 9 digits), same rule as the
                    // answer policy and the shared numbersMatch helper.
                    if (numbersMatch(number, stored)) {
                        found = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                        break
                    }
                }
                found?.takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }
}

/** Live call timer label ("01:23"); ticks once a second from [CallStateHolder.elapsedSeconds]. */
@Composable
private fun liveTimerText(): String {
    var tick by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            tick = System.currentTimeMillis()
        }
    }
    return CallStateHolder.formatElapsed(CallStateHolder.elapsedSeconds(tick))
}

/** IMP-180: live captions for the active call (mic-side only, labelled). */
@Composable
private fun LiveTranscriptCard(callActive: Boolean) {
    val c = LocalShiinaColors.current
    val instance by LiveTranscriptionHost.currentFlow.collectAsState()
    val emptyState = LiveCallTranscription.State()
    val state by (instance?.state ?: kotlinx.coroutines.flow.flowOf(emptyState))
        .collectAsState(initial = emptyState)
    GroupLabel("Live transcript")
    GroupCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            when {
                instance == null -> Text(
                    "Live transcription is not attached for this call yet. It starts when the call connects and the microphone is available — the other party's cellular audio is never tapped, so captions are from this device's microphone only.",
                    style = ShiinaType.Caption, color = c.ink3,
                )
                state.lines.isEmpty() -> Text(
                    state.note ?: if (callActive) {
                        "Listening… words spoken near this phone's microphone will appear here as they are transcribed."
                    } else {
                        "Waiting for the call to connect — transcription starts then."
                    },
                    style = ShiinaType.Caption, color = c.ink3,
                )
                else -> {
                    state.lines.takeLast(12).forEach { line ->
                        val who = when (line.speaker) {
                            "caller" -> "Caller"
                            "you" -> "You"
                            else -> "Mic"
                        }
                        Text(
                            "$who: ${line.text}",
                            style = ShiinaType.Caption, color = c.ink2,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        )
                    }
                    Text(
                        "From this device's microphone capture — sealed onto call history when the call ends (with a summary when produced).",
                        style = ShiinaType.Caption, color = c.ink3,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun ActiveCallScreen(onBack: () -> Unit = {}) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val live by CallStateHolder.current.collectAsState()
    val bound by CallStateHolder.serviceBound.collectAsState()
    var contactName by remember(live?.number) { mutableStateOf<String?>(null) }
    val name by produceState(initialValue = null as String?, live?.number) {
        value = contactNameFor(context, live?.number)
    }
    contactName = name
    val timer = liveTimerText()
    var showKeypad by remember { mutableStateOf(false) }
    var showRoutes by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var aiAssist by remember { mutableStateOf(AnswerPolicyStore.getEnabled(context)) }

    // AI Assist mirrors the saved answer-policy master switch; flipping
    // it here persists through the same store the in-call service reads.
    fun setAiAssist(on: Boolean) {
        aiAssist = on
        AnswerPolicyStore.setEnabled(context, on)
        notice = if (on) "AI auto-answer on — saved answer rules apply on the next ringing call."
        else "AI auto-answer off — every call will ring for you."
    }

    PlainPage(title = "Active call", onBack = onBack) {
        val call = live
        if (call == null) {
            GroupCard {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        if (bound) "No call is live right now."
                        else "Shiina is not the default phone app, so there is no live call to show. Set Shiina as the default phone app in Phone calls settings, then calls appear here.",
                        style = ShiinaType.Body, color = c.ink2,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            notice?.let { Text(it, style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(horizontal = 16.dp)) }
            return@PlainPage
        }

        // Caller header: real contact name when resolved, else the number.
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(96.dp).clip(CircleShape).background(c.fill),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(ShiinaIcons.Handset, contentDescription = null, tint = c.ink2, modifier = Modifier.size(44.dp))
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    contactName ?: call.contactDisplayName ?: call.callerDisplayName
                        ?: call.number?.takeIf { it.isNotBlank() }
                        ?: if (call.direction == "incoming") "Unknown caller" else "Calling…",
                    style = ShiinaType.Title, color = c.ink, textAlign = TextAlign.Center,
                )
                if ((contactName != null || call.contactDisplayName != null || call.callerDisplayName != null) && !call.number.isNullOrBlank()) {
                    Text(call.number!!, style = ShiinaType.Caption, color = c.ink3)
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    when {
                        call.onHold -> "On hold · $timer"
                        call.isRinging -> if (call.direction == "incoming") "Incoming call…" else "Calling…"
                        call.isActive -> timer
                        else -> CallStateHolder.stateLabel(call.state)
                    },
                    style = ShiinaType.Body, color = c.ink2,
                )
                if (call.direction.isNotBlank() && call.direction != "unknown") {
                    Text(
                        if (call.direction == "incoming") "Incoming" else "Outgoing",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
                // IMP-179: video calls say so (audio-only here: answering
                // uses VideoProfile.STATE_AUDIO_ONLY, so the call stays
                // audio on this device; the label is informational).
                if (call.isVideoCall) {
                    Text("Video call", style = ShiinaType.Caption, color = c.ink3)
                }
                // IMP-179 verify: emergency calls are labelled as such
                // (network-identified by Telecom, else literal emergency
                // number — see CallStateHolder.toLive). Informational:
                // Answer/Hangup below stay enabled for emergency calls.
                if (call.isEmergencyCall) {
                    Text("Emergency call", style = ShiinaType.Caption, color = c.bad)
                }
            }
        }
        Spacer(Modifier.height(16.dp))

        // Primary actions.
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (call.isRinging) {
                InCallButton(
                    icon = ShiinaIcons.Handset,
                    label = "Answer",
                    tint = c.accent,
                    onClick = {
                        notice = if (CallStateHolder.answer()) "Answering…" else "Could not answer — the call may have ended or changed."
                    },
                )
                InCallButton(
                    icon = ShiinaIcons.Close,
                    label = "Decline",
                    tint = c.bad,
                    onClick = {
                        notice = if (CallStateHolder.hangup()) "Declined." else "Could not decline — the call may have ended."
                    },
                )
            } else {
                InCallButton(
                    icon = ShiinaIcons.Hand,
                    label = if (call.audioMuted) "Unmute" else "Mute",
                    tint = if (call.audioMuted) c.bad else c.ink,
                    onClick = {
                        notice = if (CallStateHolder.setMuted(!call.audioMuted)) null
                        else "Mute refused — no bound in-call service to apply it."
                    },
                )
                // IMP-179: speaker toggle as a primary control. Shown
                // whenever Telecom offers the speaker route for this
                // call; tapping asks the holder, which re-checks the
                // supported-route mask before applying anything.
                InCallButton(
                    icon = SpeakerGlyph,
                    label = if (call.audioRoute == android.telecom.CallAudioState.ROUTE_SPEAKER) "Speaker on" else "Speaker",
                    tint = if (call.audioRoute == android.telecom.CallAudioState.ROUTE_SPEAKER) c.accent else c.ink,
                    onClick = {
                        notice = if (CallStateHolder.toggleSpeaker()) null
                        else "Speaker refused — Telecom does not offer a speaker route on this call."
                    },
                )
                // IMP-179: hold/resume as a primary control, shown only
                // when Telecom advertises hold support for this call.
                if (call.supportsHold) {
                    InCallButton(
                        icon = ShiinaIcons.Pause,
                        label = if (call.onHold) "Resume" else "Hold",
                        tint = if (call.onHold) c.accent else c.ink,
                        onClick = {
                            val ok = if (call.onHold) CallStateHolder.unhold() else CallStateHolder.hold()
                            notice = if (ok) null else "Hold refused by Telecom for this call."
                        },
                    )
                }
                InCallButton(
                    icon = ShiinaIcons.Close,
                    label = "Hang up",
                    tint = c.bad,
                    onClick = {
                        notice = if (CallStateHolder.hangup()) "Ending call…" else "Hangup refused — the call may have already ended."
                    },
                )
            }
        }

        // Secondary controls: hold/swap, route picker, keypad, AI assist.
        Spacer(Modifier.height(12.dp))
        GroupLabel("Call controls")
        GroupCard {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                // IMP-179: hold row only when Telecom supports hold on
                // this call; the primary Hold button above does the same.
                if (call.supportsHold) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (call.onHold) "Resume call" else "Hold call",
                            style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = {
                                val ok = if (call.onHold) CallStateHolder.unhold() else CallStateHolder.hold()
                                notice = if (ok) null else "Hold refused by Telecom for this call."
                            },
                        ) { Text(if (call.onHold) "Resume" else "Hold", color = c.accent) }
                    }
                }
                if (call.supportsSwapConference && call.hasConferenceChildren) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Swap conference", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            notice = if (CallStateHolder.swap()) "Swapped." else "Swap refused by Telecom for this call."
                        }) { Text("Swap", color = c.accent) }
                    }
                }
                if (call.supportsMergeConference) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Merge conference", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            notice = if (CallStateHolder.merge()) "Merged." else "Merge refused by Telecom for this call."
                        }) { Text("Merge", color = c.accent) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Audio route", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                    TextButton(onClick = { showRoutes = !showRoutes }) {
                        Text(if (showRoutes) "Hide" else "Choose…", color = c.accent)
                    }
                }
                if (showRoutes) {
                    val mask = call.supportedAudioRoutes
                    AudioRouteRow("Earpiece", android.telecom.CallAudioState.ROUTE_EARPIECE, mask, call.audioRoute) { route ->
                        notice = if (CallStateHolder.setAudioRoute(route)) "Route requested." else "Route refused — the in-call service is not bound."
                    }
                    AudioRouteRow("Bluetooth", android.telecom.CallAudioState.ROUTE_BLUETOOTH, mask, call.audioRoute) { route ->
                        notice = if (CallStateHolder.setAudioRoute(route)) "Bluetooth requested." else "Bluetooth refused — no Bluetooth audio route on this call."
                    }
                    AudioRouteRow("Wired headset", android.telecom.CallAudioState.ROUTE_WIRED_HEADSET, mask, call.audioRoute) { route ->
                        notice = if (CallStateHolder.setAudioRoute(route)) "Wired requested." else "Wired route refused."
                    }
                    AudioRouteRow("Speaker", android.telecom.CallAudioState.ROUTE_SPEAKER, mask, call.audioRoute) { route ->
                        notice = if (CallStateHolder.setAudioRoute(route)) "Speaker requested." else "Speaker refused."
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Keypad (DTMF)", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                    TextButton(onClick = { showKeypad = !showKeypad }) {
                        Text(if (showKeypad) "Hide" else "Show", color = c.accent)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("AI Assist (auto-answer rules)", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                    ShiinaSwitch(checked = aiAssist, onCheckedChange = { setAiAssist(it) })
                }
            }
        }

        // IMP-180: live transcript (mic-side captions, labelled).
        Spacer(Modifier.height(12.dp))
        LiveTranscriptCard(callActive = call.isActive)

        if (showKeypad) {
            Spacer(Modifier.height(8.dp))
            DtmfKeypad(onDigit = { digit ->
                notice = if (CallStateHolder.playDtmf(digit)) null else "DTMF refused for this call."
            })
        }

        notice?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(horizontal = 16.dp))
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun AudioRouteRow(
    label: String,
    route: Int,
    supportedMask: Int,
    currentRoute: Int,
    onPick: (Int) -> Unit,
) {
    val c = LocalShiinaColors.current
    val supported = supportedMask == 0 || (supportedMask and route) != 0
    val isCurrent = currentRoute == route
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label + if (isCurrent) " (current)" else "",
            style = ShiinaType.Body,
            color = if (supported) c.ink else c.ink3,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { onPick(route) }, enabled = supported && !isCurrent) {
            Text("Use", color = c.accent)
        }
    }
}

/** 12-key DTMF pad (IMP-179): real Telecom tones via [CallStateHolder.playDtmf]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DtmfKeypad(onDigit: (Char) -> Unit) {
    val c = LocalShiinaColors.current
    val keys = listOf("123", "456", "789", "*0#")
    GroupCard {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            keys.forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    row.forEach { digit ->
                        Box(
                            Modifier.size(64.dp).clip(CircleShape).background(c.fill)
                                .clickable { onDigit(digit) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(digit.toString(), style = ShiinaType.Title, color = c.ink)
                        }
                    }
                }
            }
        }
    }
}

/** One big round in-call action (Answer/Mute/Hang up) with caption. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun InCallButton(icon: ImageVector, label: String, tint: androidx.compose.ui.graphics.Color, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        CompositionLocalProvider(LocalMinimumInteractiveComponentEnforcement provides false) {
            Box(
                Modifier.size(72.dp).clip(CircleShape).background(c.fill).clickable { onClick() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(32.dp))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(label, style = ShiinaType.Caption, color = c.ink2)
    }
}

/** Loudspeaker glyph for the speaker toggle (IMP-179), drawn in Shiina's stroke weight. */
private val SpeakerGlyph: ImageVector by lazy {
    androidx.compose.ui.graphics.vector.ImageVector.Builder(
        name = "in-call-speaker",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        addPath(
            androidx.compose.ui.graphics.vector.addPathNodes("M4 10v4h3l5 4V6l-5 4H4z"),
            stroke = androidx.compose.ui.graphics.SolidColor(androidx.compose.ui.graphics.Color.Black),
            strokeLineWidth = 1.7f,
            strokeLineCap = androidx.compose.ui.graphics.StrokeCap.Round,
            strokeLineJoin = androidx.compose.ui.graphics.StrokeJoin.Round,
        )
        addPath(
            androidx.compose.ui.graphics.vector.addPathNodes("M15.5 9.5a4 4 0 0 1 0 5 M18 7a7.5 7.5 0 0 1 0 10"),
            stroke = androidx.compose.ui.graphics.SolidColor(androidx.compose.ui.graphics.Color.Black),
            strokeLineWidth = 1.7f,
            strokeLineCap = androidx.compose.ui.graphics.StrokeCap.Round,
            strokeLineJoin = androidx.compose.ui.graphics.StrokeJoin.Round,
        )
    }.build()
}
