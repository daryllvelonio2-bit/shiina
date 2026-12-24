package com.example.shiina.calls

import android.Manifest
import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.example.shiina.settings.TtsEngine
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Call audio check (P169): real microphone RMS meter (from
 * [StandardAudioPipeline] while it records), a TTS preview that only speaks
 * when the platform engine reports ready, and [MediaPlayer] playback of a
 * captured WAV when the file actually exists. Every row states the real
 * stage — conflicts (recording while playing, missing permission/file) are
 * named, never papered over with a fake "OK".
 *
 * [onRecordAudioPermission] is the host's permission-request hook; when null
 * the screen requests RECORD_AUDIO itself via the activity-result launcher.
 */
@Composable
fun CallAudioCheckRoot(
    onBack: () -> Unit,
    onRecordAudioPermission: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val appContext = context.applicationContext
    val pipeline = remember { StandardAudioPipeline(appContext) }
    DisposableEffect(pipeline) { onDispose { pipeline.release() } }
    val audioState by pipeline.state.collectAsState()

    val tts = remember { TtsEngine(appContext) }
    DisposableEffect(tts) { onDispose { tts.shutdown() } }
    val ttsState by tts.state.collectAsState()
    var previewText by remember { mutableStateOf("Hello, this is Shiina calling.") }

    var granted by remember { mutableStateOf(pipeline.hasRecordPermission()) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playingFile by remember { mutableStateOf<String?>(null) }
    var statusLine by remember { mutableStateOf<String?>(null) }
    // IMP-096: bumped after a delete so captureFiles re-reads filesDir/call-audio/.
    var filesTick by remember { mutableIntStateOf(0) }
    var confirmingClear by remember { mutableStateOf(false) }
    // True only after OnPrepared actually starts playback; until then the row
    // honestly reads "Preparing", never "Playing".
    var playerPrepared by remember { mutableStateOf(false) }

    fun releasePlayer() {
        player?.let { runCatching { it.release() } }
        player = null
        playingFile = null
        playerPrepared = false
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { g ->
        granted = g
        statusLine = if (g) "Microphone granted. Start the meter to check the mic."
        else "permission_missing: RECORD_AUDIO — the mic meter and recording cannot run."
        if (g) pipeline.startCapture()
    }

    DisposableEffect(Unit) {
        onDispose { releasePlayer() }
    }

    val lastFile = audioState.lastCapturedFile
    val captureFiles = remember(lastFile, filesTick) {
        pipeline.captureDir().listFiles { f -> f.extension == "wav" }
            ?.sortedByDescending { it.lastModified() }.orEmpty()
    }

    PlainPage(title = "Call audio check", onBack = onBack) {
        GroupCard(note = "Everything on this screen is measured on this phone: the meter is the live mic level, the preview speaks only when a TTS engine is ready, and playback only runs when a recording file exists.") {
            Text(
                "Check the microphone, speaker tones and playback before a call. Nothing here is simulated.",
                style = ShiinaType.Caption,
                color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            )
        }

        GroupLabel("Microphone")
        GroupCard {
            ListRow(
                title = "Microphone permission",
                subtitle = if (granted) "Granted — capture is allowed." else "Not granted. Recording answers permission_missing until you allow it.",
                first = true,
                showIcon = false,
                value = if (granted) "Granted" else "Missing",
                chevron = false,
            )
            // Real RMS meter: a bar whose width is the measured level.
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Live level", style = ShiinaType.Caption, color = c.ink3)
                    Spacer(Modifier.width(10.dp))
                    Box(
                        modifier = Modifier.weight(1f).height(10.dp)
                            .background(c.fill)
                            .padding(0.dp),
                    ) {
                        Box(
                            modifier = Modifier.fillMaxWidth(audioState.rms.coerceIn(0f, 1f))
                                .height(10.dp)
                                .background(if (audioState.recording) c.accent else c.ink3),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        if (audioState.recording) "%.0f%%".format(audioState.rms * 100)
                        else "idle",
                        style = ShiinaType.Caption,
                        color = c.ink3,
                    )
                }
                // IMP-096: this screen's player never sets pipeline State.playing;
                // the echo conflict is local recording vs local playback.
                if (audioState.recording && playingFile != null) {
                    Text(
                        "Audio conflict: recording and playing at the same time can echo. Stop playback before judging the mic.",
                        style = ShiinaType.Caption,
                        color = c.bad,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
            ListRow(
                title = if (audioState.recording) "Stop mic meter / recording" else "Start mic meter / recording",
                subtitle = audioState.lastCapturedFile?.let { "Saving to ${it.name}" }
                    ?: "Captures a WAV under call-audio/ on this phone.",
                showIcon = false,
                chevron = false,
                onClick = {
                    if (audioState.recording) {
                        pipeline.stopCapture()
                        statusLine = "Stopped. The WAV is ready below."
                    } else {
                        if (!granted) {
                            if (onRecordAudioPermission != null) onRecordAudioPermission()
                            else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else if (!pipeline.startCapture()) {
                            statusLine = audioState.error ?: "Capture could not start."
                        }
                    }
                },
            )
        }

        GroupLabel("Voice setup")
        GroupCard {
            ListRow(
                title = "Text-to-speech engine",
                subtitle = ttsState.error ?: ttsState.engine ?: "Not initialised yet — it starts on first preview.",
                first = true,
                showIcon = false,
                value = when {
                    ttsState.ready && ttsState.speaking -> "Speaking"
                    ttsState.ready -> "Ready"
                    else -> "Not ready"
                },
                chevron = false,
            )
            ListRow(
                title = "Preview voice",
                subtitle = if (ttsState.ready) "Speaks the line below through the chosen engine."
                else "Disabled until the engine reports ready. No fake speech is claimed.",
                showIcon = false,
                enabled = ttsState.ready,
                chevron = false,
                onClick = { tts.speak(previewText) },
            )
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Preview line", style = ShiinaType.Caption, color = c.ink3)
                BasicTextField(
                    value = previewText,
                    onValueChange = { previewText = it },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    singleLine = false,
                    textStyle = ShiinaType.Body.copy(color = c.ink),
                    cursorBrush = SolidColor(c.accent),
                )
            }
            ErrorCaption(ttsState.error)
        }

        GroupLabel("Recording player")
        GroupCard {
            if (captureFiles.isEmpty()) {
                Text(
                    "No recordings yet. Record with the meter above and the WAV will appear here for playback.",
                    style = ShiinaType.Caption,
                    color = c.ink3,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                )
            } else {
                captureFiles.forEachIndexed { index, file ->
                    val isPlaying = playingFile == file.absolutePath
                    ListRow(
                        title = file.name,
                        subtitle = "${"%.1f".format(file.length() / 1024.0)} KB · " +
                            SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                                .format(Date(file.lastModified())),
                        first = index == 0,
                        showIcon = false,
                        value = when {
                            isPlaying && playerPrepared -> "Playing"
                            isPlaying -> "Preparing"
                            else -> "Tap to play"
                        },
                        chevron = false,
                        trailing = {
                            // IMP-096: per-clip Delete. Stop/release this clip's
                            // player before unlinking so the open file is not held.
                            Text(
                                "Delete",
                                style = ShiinaType.Caption,
                                color = c.bad,
                                modifier = Modifier
                                    .clickable(role = Role.Button) {
                                        if (audioState.recording &&
                                            audioState.lastCapturedFile?.absolutePath == file.absolutePath) {
                                            statusLine = "Stop the live recording before deleting it."
                                        } else {
                                            if (playingFile == file.absolutePath) releasePlayer()
                                            val ok = runCatching { file.delete() }.getOrDefault(false)
                                            if (ok || !file.exists()) {
                                                filesTick++
                                                statusLine = "Deleted ${file.name}."
                                            } else {
                                                statusLine = "Could not delete ${file.name}."
                                            }
                                        }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                            )
                        },
                        onClick = {
                            if (isPlaying) {
                                if (playerPrepared) runCatching { player?.stop() }
                                // Preparing (not yet started): stop() would throw,
                                // so only release; OnPrepared then finds player !== mp
                                // and releases that player without starting it.
                                releasePlayer()
                            } else {
                                releasePlayer()
                                if (!file.isFile) {
                                    statusLine = "Recording file is gone: ${file.name}"
                                } else {
                                    // IMP-096: prepareAsync so the Main thread never
                                    // blocks on prepare(); start only once prepared.
                                    // OnCompletion (below) is the only end-of-clip
                                    // release — no fixed kill timer cuts long clips.
                                    runCatching {
                                        MediaPlayer().apply {
                                            setAudioAttributes(
                                                AudioAttributes.Builder()
                                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                                    .build()
                                            )
                                            setDataSource(file.absolutePath)
                                            setOnPreparedListener { mp ->
                                                // player is installed by onSuccess
                                                // right after prepareAsync(), before
                                                // any callback can fire on this thread.
                                                if (player === mp) {
                                                    runCatching { mp.start() }
                                                    playerPrepared = true
                                                    statusLine = null
                                                } else {
                                                    runCatching { mp.release() }
                                                }
                                            }
                                            setOnCompletionListener { mp ->
                                                runCatching { mp.release() }
                                                if (player === mp) {
                                                    player = null; playingFile = null
                                                    playerPrepared = false; statusLine = null
                                                }
                                            }
                                            setOnErrorListener { mp, what, extra ->
                                                runCatching { mp.release() }
                                                if (player === mp) {
                                                    player = null; playingFile = null
                                                    playerPrepared = false
                                                }
                                                statusLine = "Playback failed (what=$what, extra=$extra): ${file.name}"
                                                true
                                            }
                                            prepareAsync()
                                        }
                                    }.onSuccess { mp ->
                                        player = mp
                                        playingFile = file.absolutePath
                                        statusLine = "Preparing ${file.name}..."
                                    }.onFailure { e ->
                                        statusLine = "Playback failed: ${e.message ?: e.javaClass.simpleName}"
                                    }
                                }
                            }
                        },
                    )
                }
                // IMP-096: Clear all. Confirmed inline (same pattern as CallHistoryRoot);
                // releases the player first if the playing clip is among those deleted.
                if (captureFiles.isNotEmpty()) {
                    if (confirmingClear) {
                        Text(
                            "Delete all ${captureFiles.size} recordings? This cannot be undone.",
                            style = ShiinaType.Caption,
                            color = c.bad,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            ShiinaButton(
                                text = "Delete all recordings",
                                onClick = {
                                    if (playingFile != null) releasePlayer()
                                    val livePath = if (audioState.recording)
                                        audioState.lastCapturedFile?.absolutePath else null
                                    val targets = captureFiles.filter { it.absolutePath != livePath }
                                    var n = 0
                                    targets.forEach { f -> if (runCatching { f.delete() }.getOrDefault(false)) n++ }
                                    filesTick++
                                    confirmingClear = false
                                    statusLine = when {
                                        targets.isEmpty() ->
                                            "No stopped recordings to delete — the live recording is kept."
                                        n == targets.size && livePath == null -> "Deleted all recordings."
                                        n == targets.size ->
                                            "Deleted $n recordings; the live recording was kept."
                                        else ->
                                            "Deleted $n of ${targets.size} recordings; some files could not be removed."
                                    }
                                },
                                large = false,
                            )
                            Spacer(Modifier.height(8.dp))
                            ShiinaButton(
                                text = "Keep recordings",
                                onClick = { confirmingClear = false },
                                large = false,
                            )
                        }
                    } else {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            ShiinaButton(
                                text = "Clear all recordings",
                                onClick = { confirmingClear = true },
                                large = false,
                            )
                        }
                    }
                }
            }
            ErrorCaption(audioState.error)
        }

        if (statusLine != null) {
            Text(
                statusLine!!,
                style = ShiinaType.Caption,
                color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        FooterNote("Mic capture is this app's microphone only — it is not a tap on cellular call audio. See the call settings checklist for what a real call still needs.")
        Spacer(Modifier.height(8.dp))
    }

    // IMP-096: no 60s kill timer. Completion (above) releases finished clips,
    // tap-to-stop and dispose release early; long recordings play to the end.
}

@Composable
private fun ErrorCaption(error: String?) {
    if (error == null) return
    Text(
        error,
        style = ShiinaType.Caption,
        color = LocalShiinaColors.current.bad,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
    )
}
