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
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.example.shiina.ui.components.TopBar
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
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
 * In-app voice conversation (P159): push-to-talk over the real
 * [VoiceInputController], RECORD_AUDIO permission launcher, live
 * partial/final text, and the assistant turn ONLY via [VoiceCallHost.respondAsync].
 * With no host connected the screen says so and records the user's text only.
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
 * `RealtimeVoice.kt`) — this page is turn-by-turn push-to-talk, never a
 * live duplex session.
 */
@Composable
fun VoiceCallRoot(onBack: () -> Unit, host: VoiceCallHost? = null) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val appContext = context.applicationContext
    val controller = remember { VoiceInputController(appContext) }
    DisposableEffect(controller) { onDispose { controller.destroy() } }
    val voiceState by controller.state.collectAsState()

    var records by remember { mutableStateOf(VoiceCallStore.load(appContext)) }
    var showRecords by remember { mutableStateOf(false) }
    var pressing by remember { mutableStateOf(false) }
    var lastFinal by remember { mutableStateOf("") }
    var assistantLine by remember { mutableStateOf<String?>(null) }
    var statusLine by remember { mutableStateOf<String?>(null) }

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

    // Settle a final transcript exactly once per recognition result.
    LaunchedEffect(voiceState.finalText, voiceState.listening) {
        val text = voiceState.finalText
        if (!voiceState.listening && text.isNotBlank() && text != lastFinal) {
            lastFinal = text
            val reply = if (host == null) null else try {
                host.respondAsync(text)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            val record = VoiceCallRecord(
                userText = text,
                assistantText = reply,
                error = voiceState.error,
            )
            VoiceCallStore.append(appContext, record)
            records = VoiceCallStore.load(appContext)
            assistantLine = reply
            statusLine = when {
                reply != null -> null
                host == null -> "No model connected — your words were saved, but Shiina can't reply yet. Connect a model in Settings → Providers."
                else -> "No spoken reply settled — the answer may still be working in chat, or the model gave none."
            }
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
                listening = voiceState.listening,
                amplitude = voiceState.amplitude,
                onPressStart = {
                    if (controller.needsPermission()) {
                        permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else { pressing = true; controller.start() }
                },
                onPressRelease = { pressing = false; controller.stop() },
            )
            Spacer(Modifier.height(16.dp))
            Text(
                when {
                    voiceState.listening -> "Listening…"
                    pressing -> "Starting…"
                    controller.needsPermission() -> "Hold the ball and allow the microphone"
                    else -> "Hold the ball and talk"
                },
                style = ShiinaType.BodyStrong,
                color = c.ink,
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
            if (voiceState.error != null) {
                Spacer(Modifier.height(8.dp))
                Text(voiceState.error!!, style = ShiinaType.Caption, color = c.bad)
            }
            if (statusLine != null) {
                Spacer(Modifier.height(8.dp))
                Text(statusLine!!, style = ShiinaType.Caption, color = c.ink3)
            }
            if (host == null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Connect a model to talk back-and-forth. Until then only your words are heard and saved.",
                    style = ShiinaType.Caption,
                    color = c.ink3,
                )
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

        VoiceCallBar(listening = voiceState.listening)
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

/** Bottom call bar (P159): status line + push-to-talk hint over the ball.
 *  The button is a disabled status readout by design — talking starts by
 *  holding [VoiceCallBall], not by tapping this bar. */
@Composable
fun VoiceCallBar(listening: Boolean, showRecordsHint: Boolean = true) {
    val c = LocalShiinaColors.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        ShiinaButton(text = if (listening) "Listening\u2026" else "Hold ball to talk", onClick = {}, enabled = false, large = true)
        Spacer(Modifier.height(8.dp))
        Text(
            if (showRecordsHint) "Push-to-talk: press and hold the ball, speak, then release. Records are in the top-right."
            else "Push-to-talk: press and hold the ball, speak, then release.",
            style = ShiinaType.Caption, color = c.ink3,
        )
    }
}

/** Named conversation page for P159 (routes to [VoiceCallRoot]). */
@Composable
fun VoiceCallPage(onBack: () -> Unit, host: VoiceCallHost? = null) = VoiceCallRoot(onBack = onBack, host = host)
