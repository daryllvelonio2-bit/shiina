package com.example.shiina.voice

import android.Manifest
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.settings.DEFAULT_KEY_ALIAS
import com.example.shiina.settings.KeyCipher
import com.example.shiina.settings.KeystoreKeyCipher
import com.example.shiina.setup.VoiceInputController
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.TopBar
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Host bridge for the voice call (P159). The call screen never invents an
 * assistant: it sends the settled user transcript through the host only.
 * A null host (or a host whose reply comes back null) shows the honest
 * "connect a model" state and records the user's words only.
 *
 * [respond] is the original synchronous entry for simple in-process hosts.
 * Hosts backed by an async chat engine override [respondAsync] instead —
 * [VoiceCallRoot] calls [respondAsync], whose default delegates to
 * [respond] so existing synchronous hosts keep working unchanged. The
 * live-chat implementation is [ChatVoiceCallHost] (`voice/VoiceCallChatBridge.kt`).
 */
interface VoiceCallHost {
    /** Assistant reply for [userText], or null when no model is connected. */
    fun respond(userText: String): String?

    /**
     * Assistant reply for [userText], awaiting an async host if needed, or
     * null when no model is connected / no reply settled (see
     * [ChatVoiceCallHost] for the live-chat timeout semantics). Defaults to
     * the synchronous [respond].
     */
    suspend fun respondAsync(userText: String): String? = respond(userText)

    /**
     * IMP-178: streaming reply for [userText] — deltas as tokens arrive,
     * null when this host has no streaming path (callers fall back to
     * [respondAsync] and speak the settled reply). Default: no stream.
     */
    suspend fun respondStreaming(userText: String, onDelta: (String) -> Unit): String? = null
}

/** One persisted call record (org.json under filesDir/voice-calls). */
data class VoiceCallRecord(
    val id: String = UUID.randomUUID().toString(),
    val startedAtMillis: Long = System.currentTimeMillis(),
    val userText: String = "",
    val assistantText: String? = null,
    val error: String? = null,
)

/** org.json call-record store: one JSON document per call session turn set.
 * IMP-060: transcripts ([VoiceCallRecord.userText]/[VoiceCallRecord.assistantText])
 * are sealed on write as `userTextSealed`/`assistantTextSealed` fields via
 * [SecretEnvelope] (same helpers/shape as VoicePrefs/CallStores); legacy
 * plaintext rows still load and are re-sealed on the next write. */
object VoiceCallStore {
    const val DIR_NAME = "voice-calls"
    private const val FILE_NAME = "records.json"

    fun file(context: Context): File {
        val dir = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }
        return File(dir, FILE_NAME)
    }

    fun load(context: Context): List<VoiceCallRecord> {
        val f = file(context)
        if (!f.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(f.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        VoiceCallRecord(
                            id = o.optString("id"),
                            startedAtMillis = o.optLong("startedAtMillis"),
                            // IMP-060: sealed fields win; a legacy plaintext
                            // row (pre-sealing build) reads as-is (read-once
                            // migration — the next write seals it). A sealed
                            // value that does not open reads empty, never as
                            // the plaintext field (same rule as MemoryStore).
                            userText = unsealField(o, "userTextSealed", "userText"),
                            assistantText = unsealField(o, "assistantTextSealed", "assistantText")
                                .takeIf { it.isNotBlank() },
                            error = o.optString("error").takeIf { it.isNotBlank() },
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    // IMP-060: transcript sealing, same helpers/shape as VoicePrefs/CallStores
    // (KeystoreKeyCipher under DEFAULT_KEY_ALIAS via SecretEnvelope).
    private fun cipher(): KeyCipher = KeystoreKeyCipher(DEFAULT_KEY_ALIAS)

    /** Sealed form of [value]; null when blank or the key cannot seal (fail closed — never plaintext). */
    private fun seal(value: String?): String? =
        value?.takeIf { it.isNotBlank() }?.let { runCatching { SecretEnvelope.sealText(cipher(), it) }.getOrNull() }

    /** Opens [sealedKey]; absent sealed field falls back to the legacy plaintext [legacyKey]. */
    private fun unsealField(o: JSONObject, sealedKey: String, legacyKey: String): String = when {
        o.has(sealedKey) -> runCatching { SecretEnvelope.openText(cipher(), o.optString(sealedKey)) }.getOrNull().orEmpty()
        else -> o.optString(legacyKey)
    }

    fun append(context: Context, record: VoiceCallRecord) {
        val next = load(context) + record
        write(context, next)
    }

    fun delete(context: Context, id: String): Boolean {
        val current = load(context)
        val next = current.filter { it.id != id }
        if (next.size == current.size) return false
        write(context, next)
        return true
    }

    fun clear(context: Context) = write(context, emptyList())

    private fun write(context: Context, list: List<VoiceCallRecord>) {
        val arr = JSONArray()
        for (r in list) {
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("startedAtMillis", r.startedAtMillis)
                    // IMP-060: transcripts are sealed on write (fail closed:
                    // a value whose key cannot seal writes ""/NULL, never
                    // plaintext — CallStores rule). Legacy plaintext values
                    // loaded above are re-sealed here on the next write.
                    .put("userTextSealed", seal(r.userText) ?: "")
                    .put("assistantTextSealed", seal(r.assistantText) ?: JSONObject.NULL)
                    .put("error", r.error ?: JSONObject.NULL)
            )
        }
        runCatching { file(context).writeText(arr.toString()) }
    }
}

/**
 * In-app voice conversation (P159/#37): push-to-talk ball + one status
 * line. IMP-090: listening goes through the unified `VoiceSource` router
 * (`getSpeechInputChoice`: Off / System / `pack:<name>` / `stt:<id>`):
 * hold-to-talk and the non-pack hands-free path start a routed
 * [VoiceSource.Session] whose final text settles the turn; the System
 * recognizer underneath still drives live partials. The call keeps its
 * RECORD_AUDIO permission launcher, live partial/final text, and the
 * assistant turn ONLY via [VoiceCallHost.respondAsync]. With no host
 * connected the status line says so and records the user's words only.
 *
 * IMP-177 hands-free + IMP-178 duplex: when "Hands-free" is on, a
 * [StreamingVadCapture] (Silero when a model file exists, RMS energy
 * otherwise — labelled honestly in the status line) drives turns with
 * no touching: SpeechEnd transcribes the utterance through the offline
 * pack when one is enabled, otherwise through the system recognizer
 * path the ball already uses, and SpeechStart during playback is a
 * barge-in that stops TTS at once. The call requests audio focus and
 * applies the Bluetooth/wired/speaker route preference
 * ([VoiceCallAudioRouter]) while it is up, releasing both on exit.
 * Streaming replies prefer [VoiceCallHost.respondStreaming] (spoken
 * sentence-by-sentence via [ReadAloudController.speakStreaming]) and
 * fall back to the settled reply, spoken through the call path
 * ([ReadAloudController.speakCall]) so the call never waits for the
 * whole reply before sound starts and never stays silent just because
 * the chat-wide read-aloud preference is off. IMP-060: a session-only
 * "Mute replies" switch stops playback ([ReadAloudController.stop]) at
 * once and silences further replies in this call until turned off.
 *
 * Host wiring is the caller's job: the app-side bridge exists in this
 * package — [ChatVoiceCallHost] drives the live `ChatState` through its
 * public API (`fillDraft` + `send`, mirroring `channels/ChatChannelTaskRoute.kt`)
 * and awaits the settled assistant bubble via [VoiceCallHost.respondAsync].
 * WIRED in the app host (verified 2026-12-16): `ShiinaApp.kt` mounts
 * `Route.VoiceCall -> VoiceCallRoot(onBack = { pop() }, host = ChatVoiceCallHost(chat))`,
 * so the assistant turn runs through the bridge; with no host supplied the
 * screen still says so while recording the user's words only. Realtime
 * streaming voices are blocked (P160: Shiina's realtime session client is
 * not self-contained in Shiina — exact missing files are named in
 * `RealtimeVoice.kt`) — this page is turn-by-turn speech with VAD
 * segmentation and segmented TTS, never a socket duplex session.
 */
@Composable
fun VoiceCallRoot(onBack: () -> Unit, host: VoiceCallHost? = null) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val appContext = context.applicationContext
    val controller = remember { VoiceInputController(appContext) }
    // M34: the app-wide media holder's controller, shared with chat and
    // the read-aloud page; a call ending stops its playback here but
    // never shuts the shared instance down.
    val readAloud = remember { ReadAloudHolder.controller(appContext) }
    val vadCapture = remember { StreamingVadCapture() }
    val vadState by vadCapture.state.collectAsState()
    val routerState by VoiceCallAudioRouter.state.collectAsState()
    val speaking by readAloud.speaking.collectAsState()
    val scope = rememberCoroutineScope()
    // IMP-090: live routed hold-to-talk session (pack/vendor included);
    // its final/error callbacks settle the turn directly.
    var routedSession by remember { mutableStateOf<VoiceSource.Session?>(null) }
    var routedPartial by remember { mutableStateOf("") }
    // IMP-178: the call speaks its replies even when the chat-wide
    // "Read every answer aloud" preference is off — the user is in a
    // spoken call. Restored on dispose so chat read-aloud keeps its gate.
    DisposableEffect(readAloud) {
        val previous = readAloud.streamForced
        readAloud.streamForced = true
        onDispose { readAloud.streamForced = previous }
    }
    DisposableEffect(controller, readAloud, vadCapture) {
        onDispose {
            runCatching { routedSession?.cancel() }
            controller.destroy()
            readAloud.stop()
            vadCapture.close()
            VoiceCallAudioRouter.release(appContext)
        }
    }
    val voiceState by controller.state.collectAsState()

    var records by remember { mutableStateOf(VoiceCallStore.load(appContext)) }
    var showRecords by remember { mutableStateOf(false) }
    // IMP-073: system Back closes the inline records list instead of popping this page.
    androidx.activity.compose.BackHandler(enabled = showRecords) { showRecords = false }
    var pressing by remember { mutableStateOf(false) }
    var assistantLine by remember { mutableStateOf<String?>(null) }
    var statusLine by remember { mutableStateOf<String?>(null) }
    var handsFree by remember { mutableStateOf(VoicePrefs.getHandsFree(appContext)) }
    // IMP-060: mute replies for this call (session-only). Turning it on stops
    // playback at once via the shared controller; settleTurn's muted check
    // keeps later deltas/settled replies silent until it is turned off.
    var muted by remember { mutableStateOf(false) }
    var routeLabel by remember { mutableStateOf<String?>(null) }
    // IMP-177: with a selected offline voice pack the streaming VAD capture
    // (Silero when a model file exists, energy detection otherwise) endpoints
    // speech and the pack transcribes the utterance. Without a pack the
    // routed recognizer listens continuously (its own endpointing) and VAD
    // capture stays off so only one component owns the microphone.
    // IMP-090: "selected" follows the Speech input choice (`pack:<name>`);
    // the enabled-pack marker is only the fallback when the choice names
    // no pack (same rule as Chat hands-free).
    val packEnabled = remember(appContext, handsFree) {
        VoicePrefs.speechInputPack(appContext) != null ||
            runCatching { VoicePacksStore.enabledPackName(appContext) }.getOrNull() != null
    }
    // IMP-090: Speech input Off — the ball must not start anything.
    val micDisabled = VoiceSource.isMicDisabled(appContext)
    // Turn epoch: a barge-in bumps it so an in-flight streaming reply stops
    // speaking instead of resuming with the next delta.
    var turnEpoch by remember { mutableStateOf(0) }

    // IMP-177 barge-in (Voice Call): speech started while the reply was
    // being read aloud stops TTS (and any queued streaming sentences)
    // at once. Returns true when something was actually speaking or
    // streaming, so the status line never claims an interrupt over
    // silence. Same shape as ChatState.bargeIn, local to this screen.
    fun bargeIn(): Boolean {
        val wasSpeaking = readAloud.speaking.value || readAloud.isStreaming()
        if (wasSpeaking) {
            turnEpoch++
            readAloud.stop()
        }
        return wasSpeaking
    }

    // IMP-090: one routed session start for non-pack hands-free listening.
    // System settles via the voiceState effect below; vendor finals arrive
    // on onFinal and errors publish into the controller error state.
    fun startRoutedHandsFree() {
        routedPartial = ""
        runCatching { routedSession?.cancel() }
        val session = VoiceSource.session(
            appContext, controller,
            onFinal = { heard ->
                val trimmed = heard.trim()
                if (trimmed.isNotBlank()) {
                    val epoch = turnEpoch
                    scope.launch {
                        settleTurn(
                            appContext, host, readAloud, trimmed,
                            { assistantLine = it }, { statusLine = it },
                            { records = VoiceCallStore.load(appContext) },
                            isCurrent = { turnEpoch == epoch },
                            muted = { muted },
                        )
                        // Vendor finals do not move voiceState, so the restart
                        // effect below never re-fires for this backend: relaunch
                        // listening hands-free here (once per settled turn).
                        if (handsFree && !micDisabled) startRoutedHandsFree()
                    }
                }
            },
            onError = { error ->
                controller.publishRouterError(error.message ?: "Listening failed.")
            },
            onPartial = { partial ->
                routedPartial = partial
                // IMP-178 duplex verify: vendor routed session has no SpeechStart
                // hook, so first non-blank partial while TTS plays barges in
                // (same live read/gate as system hook below; no-op once silent,
                // so system onSpeechStart never double-fires).
                if (!packEnabled && partial.isNotBlank() &&
                    shouldBargeIn(handsFree, VoicePrefs.getBargeIn(appContext), readAloud.speaking.value, readAloud.isStreaming()) &&
                    bargeIn()
                ) { statusLine = "Interrupted — listening to you." }
            },
        )
        routedSession = session
        runCatching { session.start() }
    }

    fun startHandsFree() {
        VoiceCallAudioRouter.requestFocus(appContext)
        routeLabel = VoiceCallAudioRouter.applyFallback(
            appContext,
            order = VoiceCallAudioRouter.resolveOrder(VoicePrefs.getCallRoute(appContext)),
        )?.label ?: VoiceCallAudioRouter.state.value.routeNote
        if (micDisabled) {
            vadCapture.stop()
            runCatching { routedSession?.cancel() }
            routedSession = null
            statusLine = "Voice input is off — pick a speech engine in Speech input to talk."
            return
        }
        if (!packEnabled) {
            vadCapture.stop()
            statusLine = "Hands-free on — just talk; pause to end a turn, talk over me to interrupt."
            if (!controller.needsPermission() && !controller.state.value.listening) {
                startRoutedHandsFree()
            }
            return
        }
        val availability = SileroVadLocator.availability(appContext)
        val model = (availability as? VadAvailability.Silero)?.modelFile
        val started = vadCapture.start(appContext, sileroModel = model)
        statusLine = when {
            !started -> vadCapture.state.value.note ?: "Hands-free could not start the microphone."
            availability is VadAvailability.Silero -> "Hands-free on (Silero) — just talk; pause to end a turn, talk over me to interrupt."
            else -> "Hands-free on (energy detection) — just talk; pause to end a turn, talk over me to interrupt."
        }
    }

    fun stopHandsFree() {
        vadCapture.stop()
        controller.cancel()
        runCatching { routedSession?.cancel() }
        routedSession = null
        routedPartial = ""
        readAloud.stop()
    }

    // IMP-090: routed hold-to-talk start (ball press). Off never reaches
    // here (the ball is disabled); System keeps live partials via the
    // controller flow, pack/vendor settle via onFinal/onError above.
    fun startRoutedHold() {
        routedPartial = ""
        runCatching { routedSession?.cancel() }
        val session = VoiceSource.session(
            appContext, controller,
            onFinal = { heard ->
                val trimmed = heard.trim()
                if (trimmed.isNotBlank()) {
                    val epoch = turnEpoch
                    scope.launch {
                        settleTurn(
                            appContext, host, readAloud, trimmed,
                            { assistantLine = it }, { statusLine = it },
                            { records = VoiceCallStore.load(appContext) },
                            isCurrent = { turnEpoch == epoch },
                            muted = { muted },
                        )
                    }
                }
            },
            onError = { error ->
                controller.publishRouterError(error.message ?: "Listening failed.")
            },
            onPartial = { routedPartial = it },
        )
        routedSession = session
        if (runCatching { session.start() }.isFailure) {
            routedSession = null
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            if (handsFree) {
                statusLine = "Microphone on."
                startHandsFree()
            } else {
                statusLine = "Microphone on. Hold the ball and talk."
                pressing = true
                startRoutedHold()
            }
        } else {
            statusLine = "Microphone permission denied — voice calls need it to listen."
        }
    }

    // IMP-178 duplex: entering the call grabs transient audio focus and
    // lands on the persisted route preference (Bluetooth earbuds first
    // when connected) with graceful fallback. The route picker below
    // re-requests a route explicitly and persists the accepted choice.
    DisposableEffect(Unit) {
        VoiceCallAudioRouter.requestFocus(appContext)
        routeLabel = VoiceCallAudioRouter.applyFallback(
            appContext,
            order = VoiceCallAudioRouter.resolveOrder(VoicePrefs.getCallRoute(appContext)),
        )?.label ?: VoiceCallAudioRouter.state.value.routeNote
        onDispose { VoiceCallAudioRouter.release(appContext) }
    }

    // IMP-177: persisted hands-free mode resumes when the call screen opens.
    LaunchedEffect(Unit) {
        if (handsFree) {
            if (controller.needsPermission()) {
                statusLine = "Allow microphone to use hands-free voice."
            } else {
                startHandsFree()
            }
        }
    }

    // System-recognizer hands-free barge-in (no offline pack): the
    // recognizer's own speech-start event interrupts TTS at once and
    // bumps the turn epoch so an in-flight streaming reply stays
    // silent. IMP-177: one `shouldBargeIn` gate for all three surfaces
    // (Chat/Capsule/Voice Call) — pure and JVM-tested. The vendor path
    // has no speech-start hook of its own; its hands-free turns run
    // through [HandsFreeVendorSession]/[HandsFreeGateway], whose
    // SpeechStart barges in the same way, so this hook stays
    // system-only by design (it never double-fires over a vendor turn).
    DisposableEffect(controller, handsFree, packEnabled) {
        controller.onSpeechStart = {
            // Live playback read (not the `speaking` snapshot this effect
            // was keyed with): a reply starting after composition must
            // still barge in (same fix as CapsuleChatCard).
            if (!packEnabled &&
                shouldBargeIn(handsFree, VoicePrefs.getBargeIn(appContext), readAloud.speaking.value, readAloud.isStreaming()) &&
                bargeIn()
            ) {
                statusLine = "Interrupted — listening to you."
            }
        }
        onDispose { controller.onSpeechStart = null }
    }

    // VAD barge-in (pack path): speech start while TTS plays stops
    // playback at once and bumps the epoch so an in-flight streaming
    // reply stays silent. `speaking` alone misses the gap between
    // streaming segments, so the gate also counts `isStreaming()`.
    val handsFreeActive = handsFree
    LaunchedEffect(handsFreeActive, packEnabled, vadState.inSpeech, speaking) {
        if (!handsFreeActive || !packEnabled) return@LaunchedEffect
        if (vadState.inSpeech &&
            shouldBargeIn(true, VoicePrefs.getBargeIn(appContext), speaking, readAloud.isStreaming()) &&
            bargeIn()
        ) {
            statusLine = "Interrupted — listening to you."
        }
    }
    var lastVadSeq by remember { mutableStateOf(-1) }
    LaunchedEffect(handsFreeActive, packEnabled, vadState.utteranceSeq) {
        if (!handsFreeActive || !packEnabled) return@LaunchedEffect
        if (vadState.utteranceSeq < 0 || vadState.utteranceSeq == lastVadSeq) return@LaunchedEffect
        lastVadSeq = vadState.utteranceSeq
        val pcm = vadCapture.utterancePcm
        if (pcm.isEmpty()) return@LaunchedEffect
        // Utterance complete: transcribe through the selected offline pack
        // (this path only runs when a pack is enabled). IMP-090: never
        // transcribe (or spend the model load) while Speech input is Off.
        if (micDisabled) return@LaunchedEffect
        val text = withContext(Dispatchers.IO) {
            runCatching {
                transcribePack(appContext, pcm, VoicePrefs.speechInputPack(appContext))
            }.getOrNull()
        }
        if (!text.isNullOrBlank()) {
            val epoch = turnEpoch
            settleTurn(
                appContext, host, readAloud, text,
                { assistantLine = it }, { statusLine = it },
                { records = VoiceCallStore.load(appContext) },
                isCurrent = { turnEpoch == epoch },
                muted = { muted },
            )
        }
    }

    // Settle a final transcript exactly once per recognition result.
    LaunchedEffect(voiceState.finalText, voiceState.listening) {
        val text = voiceState.finalText
        if (!voiceState.listening && text.isNotBlank()) {
            val epoch = turnEpoch
            settleTurn(
                appContext, host, readAloud, text,
                { assistantLine = it }, { statusLine = it },
                { records = VoiceCallStore.load(appContext) },
                error = voiceState.error,
                isCurrent = { turnEpoch == epoch },
                muted = { muted },
            )
        }
    }

    // IMP-177: without an offline pack hands-free listening runs through the
    // continuous system recognizer (its finals settle above and it restarts
    // after each). With a pack, VAD capture owns the mic instead, so cancel
    // any recognizer session to avoid two mic owners.
    LaunchedEffect(handsFree, packEnabled, voiceState.listening, voiceState.finalText) {
        if (!handsFree) return@LaunchedEffect
        if (packEnabled) {
            if (voiceState.listening) controller.cancel()
            return@LaunchedEffect
        }
        if (!voiceState.listening && !controller.needsPermission() && !micDisabled) {
            startRoutedHandsFree()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(c.bg).statusBarsPadding().navigationBarsPadding(),
    ) {
        TopBar(
            title = "Voice call",
            onBack = onBack,
            right = {
                Text(
                    "Records",
                    style = ShiinaType.Caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium),
                    color = c.ink,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { showRecords = true }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
            },
        )

        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            VoiceCallBall(
                listening = voiceState.listening || vadState.inSpeech || routedPartial.isNotBlank(),
                amplitude = if (handsFree) vadState.level else voiceState.amplitude,
                onPressStart = {
                    if (micDisabled) {
                        statusLine = "Voice input is off — pick a speech engine in Speech input to talk."
                    } else if (handsFree) {
                        if (controller.needsPermission()) {
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            startHandsFree()
                        }
                    } else if (controller.needsPermission()) {
                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else { pressing = true; startRoutedHold() }
                },
                onPressRelease = {
                    if (!handsFree) {
                        pressing = false
                        runCatching { routedSession?.stop() }
                        routedSession = null
                    }
                },
            )
            Spacer(Modifier.height(16.dp))
            // One status line (#37): live state first (error/listening/starting),
            // then the last settled outcome (statusLine), then the idle hold
            // hint — so a stale outcome never masks live listening, and the
            // no-host note folds in only before a turn settles.
            Text(
                when {
                    micDisabled -> "Voice input is off — pick a speech engine in Speech input to talk."
                    voiceState.error != null -> voiceState.error!!
                    vadState.inSpeech -> "Listening… (hands-free)"
                    voiceState.listening -> "Listening…"
                    speaking -> "Speaking…"
                    pressing -> "Starting…"
                    statusLine != null -> statusLine!!
                    host == null -> "Hold the ball and talk — no model connected, so only your words are saved until one is picked in Settings → Providers."
                    controller.needsPermission() -> "Hold the ball and allow the microphone"
                    else -> "Hold the ball and talk"
                },
                style = if (voiceState.error != null) ShiinaType.Caption else ShiinaType.BodyStrong,
                color = if (voiceState.error != null) c.bad else c.ink,
            )
            val shownPartial = voiceState.partialText.ifBlank { routedPartial }
            if (shownPartial.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    shownPartial,
                    style = ShiinaType.Body,
                    color = c.ink2,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.surface)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
            // IMP-177/178 controls: hands-free toggle + live audio route.
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Hands-free", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                ShiinaSwitch(checked = handsFree, onCheckedChange = { on ->
                    handsFree = on
                    VoicePrefs.setHandsFree(appContext, on)
                    if (on) {
                        if (controller.needsPermission()) {
                            statusLine = "Allow microphone to use hands-free voice."
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            startHandsFree()
                        }
                    } else {
                        stopHandsFree()
                    }
                })
            }
            // IMP-060: Mute toggle — stops playback via the shared controller
            // and silences the rest of this call's replies until turned off.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Mute replies", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                ShiinaSwitch(checked = muted, onCheckedChange = { on ->
                    muted = on
                    if (on) readAloud.stop()
                })
            }
            val routeText = routeLabel ?: routerState.routeNote
            if (routeText != null) {
                Spacer(Modifier.height(4.dp))
                Text(routeText, style = ShiinaType.Caption, color = c.ink3)
            }
            vadState.note?.takeIf { handsFree }?.let { note ->
                Spacer(Modifier.height(4.dp))
                Text(note, style = ShiinaType.Caption, color = c.ink3)
            }
            // Route picker (IMP-178): only routes the device actually
            // offers. A tap requests the route and persists it so the
            // next call lands there first; a refused route keeps the
            // current one and says why, never a fake claim.
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VoiceCallAudioRouter.availableRoutes(appContext).forEach { route ->
                    TextButton(onClick = {
                        VoiceCallAudioRouter.requestFocus(appContext)
                        val ok = VoiceCallAudioRouter.requestRoute(appContext, route)
                        if (ok) VoicePrefs.setCallRoute(appContext, VoiceCallAudioRouter.preferenceForRoute(route))
                        routeLabel = if (ok) route.label else VoiceCallAudioRouter.state.value.routeNote
                    }) {
                        Text(route.label, color = if (routerState.route == route) c.accent else c.ink2)
                    }
                }
            }
        }

        if (assistantLine != null) {
            Box(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                GroupCard {
                    Text(
                        assistantLine!!,
                        style = ShiinaType.Body,
                        color = c.ink,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }

    if (showRecords) {
        CallRecordsSheet(
            records = records,
            onDelete = { id ->
                VoiceCallStore.delete(appContext, id)
                records = VoiceCallStore.load(appContext)
            },
            onClearAll = {
                VoiceCallStore.clear(appContext)
                records = VoiceCallStore.load(appContext)
            },
            onDismiss = { showRecords = false },
        )
    }
}

/**
 * One settled turn (IMP-177/178): prefer the host's streaming reply
 * (spoken sentence-by-sentence as tokens arrive), else the settled
 * reply, recorded exactly once. Streaming only speaks when read-aloud
 * (or a forced call read) is on — [ReadAloudController.speakStreaming]
 * is itself the gate.
 */
private suspend fun settleTurn(
    context: Context,
    host: VoiceCallHost?,
    readAloud: ReadAloudController,
    text: String,
    onAssistant: (String?) -> Unit,
    onStatus: (String?) -> Unit,
    onRecords: () -> Unit,
    error: String? = null,
    /** False once a barge-in interrupted this turn (silences remaining TTS). */
    isCurrent: () -> Boolean = { true },
    /** IMP-060: true while the call's Mute toggle is on (silences this turn's TTS). */
    muted: () -> Boolean = { false },
) {
    if (host == null) {
        val record = VoiceCallRecord(userText = text, assistantText = null, error = error)
        VoiceCallStore.append(context, record)
        onRecords()
        onAssistant(null)
        onStatus("No model connected — your words were saved, but Shiina can't reply yet. Connect a model in Settings → Providers.")
        return
    }
    var streamed = false
    val reply = try {
        val streaming = host.respondStreaming(text) { delta ->
            if (isCurrent() && !muted()) streamed = readAloud.speakStreaming(delta)
        }
        if (streaming != null) {
            if (isCurrent() && !muted()) readAloud.finishStreaming()
            streaming
        } else {
            host.respondAsync(text)
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    // Speak a settled (non-streamed) reply through the call path, which
    // speaks even when the chat-wide read-aloud preference is off.
    if (reply != null && !streamed && isCurrent() && !muted()) {
        readAloud.speakCall(reply)
    }
    val record = VoiceCallRecord(userText = text, assistantText = reply, error = error)
    VoiceCallStore.append(context, record)
    onRecords()
    onAssistant(reply)
    onStatus(
        when {
            reply == null -> "No spoken reply settled — the answer may still be working in chat, or the model gave none."
            !isCurrent() -> "Interrupted — reply shown above; listening to you."
            else -> null
        },
    )
}

/** Call history sheet (P159): persisted records with delete. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CallRecordsSheet(
    records: List<VoiceCallRecord>,
    onDelete: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = c.surface) {
        Column(modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text("Call records", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(8.dp))
            if (records.isEmpty()) {
                Text(
                    "No calls yet. Your spoken words (and any model reply) are saved here on this phone.",
                    style = ShiinaType.Caption,
                    color = c.ink3,
                )
            } else {
                GroupCard {
                    records.asReversed().forEachIndexed { index, record ->
                        ListRow(
                            title = record.userText.ifBlank { "(no words caught)" },
                            subtitle = record.assistantText ?: record.error ?: "No model connected",
                            first = index == 0,
                            showIcon = false,
                            value = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                                .format(java.util.Date(record.startedAtMillis)),
                            chevron = false,
                        )
                        ListRow(
                            title = "Delete record",
                            showIcon = false,
                            danger = true,
                            chevron = false,
                            onClick = { onDelete(record.id) },
                        )
                    }
                }
                ShiinaButton(text = "Delete all records", onClick = onClearAll, large = false)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** The hold-to-talk ball (P159): real amplitude scales it; press-and-hold talks. */
@Composable
fun VoiceCallBall(listening: Boolean, amplitude: Float, onPressStart: () -> Unit, onPressRelease: () -> Unit) {
    val c = LocalShiinaColors.current
    Box(
        modifier = Modifier.size((120 + amplitude.coerceIn(0f, 1f) * 36f).dp).clip(CircleShape)
            .background(if (listening) c.accent.copy(alpha = 0.85f) else c.fill)
            .pointerInput(Unit) {
                detectTapGestures(onPress = { onPressStart(); tryAwaitRelease(); onPressRelease() })
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(ShiinaIcons.Waveform, contentDescription = "Hold to talk", tint = c.surface, modifier = Modifier.size(44.dp))
    }
}

/** Named conversation page for P159 (routes to [VoiceCallRoot]). */
@Composable
fun VoiceCallPage(onBack: () -> Unit, host: VoiceCallHost? = null) = VoiceCallRoot(onBack = onBack, host = host)
