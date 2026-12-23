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

/** org.json call-record store: one JSON document per call session turn set. */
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
                            userText = o.optString("userText"),
                            assistantText = o.optString("assistantText").takeIf { it.isNotBlank() },
                            error = o.optString("error").takeIf { it.isNotBlank() },
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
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
                    .put("userText", r.userText)
                    .put("assistantText", r.assistantText ?: JSONObject.NULL)
                    .put("error", r.error ?: JSONObject.NULL)
            )
        }
        runCatching { file(context).writeText(arr.toString()) }
    }
}

/**
 * In-app voice conversation (P159/#37): push-to-talk ball + one status
 * line over the real [VoiceInputController], RECORD_AUDIO permission
 * launcher, live partial/final text, and the assistant turn ONLY via
 * [VoiceCallHost.respondAsync]. With no host connected the status line
 * says so and records the user's words only.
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
 * fall back to the settled reply.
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
    val readAloud = remember { ReadAloudController(appContext) }
    val vadCapture = remember { StreamingVadCapture() }
    val vadState by vadCapture.state.collectAsState()
    val routerState by VoiceCallAudioRouter.state.collectAsState()
    val speaking by readAloud.speaking.collectAsState()
    val scope = rememberCoroutineScope()
    DisposableEffect(controller, readAloud, vadCapture) {
        onDispose {
            controller.destroy()
            readAloud.shutdown()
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
    var lastFinal by remember { mutableStateOf("") }
    var assistantLine by remember { mutableStateOf<String?>(null) }
    var statusLine by remember { mutableStateOf<String?>(null) }
    var handsFree by remember { mutableStateOf(VoicePrefs.getHandsFree(appContext)) }
    var routeLabel by remember { mutableStateOf<String?>(null) }

    fun startHandsFree() {
        VoiceCallAudioRouter.requestFocus(appContext)
        routeLabel = VoiceCallAudioRouter.applyFallback(appContext)?.label
            ?: VoiceCallAudioRouter.state.value.routeNote
        val availability = SileroVadLocator.availability(appContext)
        val model = (availability as? VadAvailability.Silero)?.modelFile
        val started = vadCapture.start(appContext, sileroModel = model)
        statusLine = when {
            !started -> vadState.note ?: "Hands-free could not start the microphone."
            availability is VadAvailability.Silero -> "Hands-free on (Silero) — just talk; pause to end a turn, talk over me to interrupt."
            else -> "Hands-free on (energy detection) — just talk; pause to end a turn, talk over me to interrupt."
        }
    }

    fun stopHandsFree() {
        vadCapture.stop()
        readAloud.cancelStreaming()
        readAloud.stop()
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        statusLine = if (granted) "Microphone on. Hold the ball and talk."
        else "Microphone permission denied — voice calls need it to listen."
        if (granted) {
            pressing = true
            controller.start()
        }
    }

    // Hands-free events: barge-in on SpeechStart while speaking, turn on SpeechEnd.
    val handsFreeActive = handsFree
    LaunchedEffect(handsFreeActive, vadState.inSpeech, vadState.level) {
        if (!handsFreeActive) return@LaunchedEffect
        if (vadState.inSpeech && speaking && VoicePrefs.getBargeIn(appContext)) {
            readAloud.stop()
            readAloud.cancelStreaming()
            statusLine = "Interrupted — listening to you."
        }
    }
    var lastVadUtterance by remember { mutableStateOf<ShortArray?>(null) }
    LaunchedEffect(handsFreeActive, vadState.inSpeech) {
        if (!handsFreeActive || vadState.inSpeech) return@LaunchedEffect
        val pcm = vadCapture.utterancePcm
        if (pcm.isNotEmpty() && pcm.contentHashCode() != lastVadUtterance?.contentHashCode()) {
            lastVadUtterance = pcm
            // Utterance complete: transcribe via the enabled offline pack
            // when one is chosen; otherwise the system recognizer path
            // (VoiceInputController) owns transcription and its settled
            // final below drives the turn.
            val text = withContext(Dispatchers.IO) {
                runCatching { transcribeEnabledPack(appContext, pcm) }.getOrNull()
            }
            if (!text.isNullOrBlank() && text != lastFinal) {
                lastFinal = text
                settleTurn(appContext, host, readAloud, text, { assistantLine = it }, { statusLine = it }, { records = VoiceCallStore.load(appContext) })
            }
        }
    }

    // Settle a final transcript exactly once per recognition result.
    LaunchedEffect(voiceState.finalText, voiceState.listening) {
        val text = voiceState.finalText
        if (!voiceState.listening && text.isNotBlank() && text != lastFinal) {
            lastFinal = text
            settleTurn(appContext, host, readAloud, text, { assistantLine = it }, { statusLine = it }, { records = VoiceCallStore.load(appContext) }, error = voiceState.error)
        }
    }

    // IMP-177: hands-free recognition runs through the system recognizer
    // too — while hands-free is on, keep it listening so VAD segments land
    // as recognizer finals (the offline-pack choice is transcribed from
    // the VAD PCM above instead). Restart after each final settles.
    LaunchedEffect(handsFree, voiceState.listening, voiceState.finalText) {
        if (!handsFree) return@LaunchedEffect
        if (!voiceState.listening && !controller.needsPermission()) {
            controller.start()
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
                listening = voiceState.listening || vadState.inSpeech,
                amplitude = if (handsFree) vadState.level else voiceState.amplitude,
                onPressStart = {
                    if (handsFree) {
                        if (controller.needsPermission()) {
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            controller.start()
                        }
                    } else if (controller.needsPermission()) {
                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else { pressing = true; controller.start() }
                },
                onPressRelease = { if (!handsFree) { pressing = false; controller.stop() } },
            )
            Spacer(Modifier.height(16.dp))
            // One status line (#37): live state first (error/listening/starting),
            // then the last settled outcome (statusLine), then the idle hold
            // hint — so a stale outcome never masks live listening, and the
            // no-host note folds in only before a turn settles.
            Text(
                when {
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
            if (voiceState.partialText.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    voiceState.partialText,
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
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        }
                        startHandsFree()
                    } else {
                        stopHandsFree()
                    }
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
            // Route picker: only routes the device actually offers.
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VoiceCallAudioRouter.availableRoutes(appContext).forEach { route ->
                    TextButton(onClick = {
                        VoiceCallAudioRouter.requestFocus(appContext)
                        val ok = VoiceCallAudioRouter.requestRoute(appContext, route)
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
            streamed = readAloud.speakStreaming(delta)
        }
        if (streaming != null) {
            readAloud.finishStreaming()
            streaming
        } else {
            host.respondAsync(text)
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    // Speak a settled (non-streamed) reply through the normal read path.
    if (reply != null && !streamed) {
        readAloud.speak(reply)
    }
    val record = VoiceCallRecord(userText = text, assistantText = reply, error = error)
    VoiceCallStore.append(context, record)
    onRecords()
    onAssistant(reply)
    onStatus(
        when {
            reply != null -> null
            else -> "No spoken reply settled — the answer may still be working in chat, or the model gave none."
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
