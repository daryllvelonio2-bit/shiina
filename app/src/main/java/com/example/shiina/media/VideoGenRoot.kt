package com.example.shiina.media

import android.content.Intent
import android.net.Uri
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.SelectChip
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * P217: video generation via a host-supplied [VideoGenPort] only.
 *
 * Mount contract (host wiring, NOT done here — see final report):
 * `VideoGenRoot(onBack = ..., provider = <adapter over core VideoGenerationPort>)`
 * - null [provider]: honest "connect a video provider" state; Generate disabled.
 * - Progress is read ONLY from `provider.stage` (a StateFlow the host updates
 *   from core `VideoJobStage` Submitted/Queued/Running). There is no percent,
 *   no timer, and no other progress source anywhere in this file.
 * - Playback: app/build.gradle.kts has NO ExoPlayer/Media3 dep (grep: no
 *   exoplayer/media3/coil), so this screen uses the platform `VideoView`
 *   (android.widget.VideoView, no Gradle dep) when a real file/Uri exists,
 *   and otherwise shows "player not available" + an Open-externally intent.
 *   Host may swap in ExoPlayer later behind the same VideoGenResult.
 * - Save-to-movies is a real MediaStore insert (Movies/Shiina) via the port;
 *   each success is appended to `filesDir/media/videos.json`
 *   ({id,prompt,path,durationSec,aspect,resolution,createdAtMs}).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VideoGenRoot(
    onBack: () -> Unit,
    provider: VideoGenPort? = null,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()

    var prompt by remember { mutableStateOf("") }
    var durationSec by remember { mutableStateOf(5) }
    var aspect by remember { mutableStateOf("16:9") }
    var resolution by remember { mutableStateOf("720p") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var savedMessage by remember { mutableStateOf<String?>(null) }
    var history by remember(context) { mutableStateOf(MediaHistoryStore.loadVideos(context)) }
    var lastResult by remember { mutableStateOf<VideoGenResult?>(null) }

    // Choices come from the port's VideoCapabilities (core); fall back to the
    // VideoCapability defaults only to render the honest empty-state controls.
    val durations: IntRange = provider?.capabilities?.durations ?: 4..15
    val aspects: List<String> = provider?.capabilities?.aspects?.toList()?.ifEmpty { null } ?: listOf("16:9", "9:16", "1:1")
    val resolutions: List<String> = provider?.capabilities?.resolutions?.toList()?.ifEmpty { null } ?: listOf("480p", "720p")
    LaunchedEffect(provider) {
        if (durationSec !in durations) durationSec = durations.first
        if (aspect !in aspects) aspect = aspects.firstOrNull() ?: "16:9"
        if (resolution !in resolutions) resolution = resolutions.firstOrNull() ?: "720p"
    }

    val stage by provider?.stage?.collectAsState(initial = VideoGenStage.Queued)
        ?: remember { mutableStateOf(VideoGenStage.Queued) }

    PlainPage(title = "Generate video", onBack = onBack) {
        if (provider == null) {
            GroupLabel("Video provider")
            GroupCard {
                Column(Modifier.padding(16.dp)) {
                    Text("Connect a video provider", style = ShiinaType.BodyStrong, color = c.ink)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "No video model is configured. Generation is unavailable until the host " +
                            "supplies a video provider (core VideoGenerationPort / VideoModel). " +
                            "Nothing is generated or saved in this state.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
            }
        } else {
            GroupLabel("Prompt")
            GroupCard {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    BasicTextField(
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                        value = prompt,
                        onValueChange = { prompt = it },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                        textStyle = ShiinaType.Body.copy(color = c.ink),
                        decorationBox = { inner ->
                            if (prompt.isEmpty()) {
                                Text("Describe the video…", style = ShiinaType.Body, color = c.ink3)
                            }
                            inner()
                        },
                    )
                    if (provider.modelName.isNotBlank()) {
                        Text(provider.modelName, style = ShiinaType.Hint, color = c.ink3)
                    }
                }
            }

            // One Options card for the three intrinsic video choices (#60):
            // chips wrap (FlowRow) so long duration ranges stay reachable on
            // narrow phones instead of clipping off-screen. IMP-050: this
            // FlowRow wrap already landed for Duration/Aspect/Resolution
            // (12 duration chips at 4..15), so no Row->FlowRow change was
            // needed here; widths only verified via grep/remains unchanged.
            GroupLabel("Options")
            GroupCard {
                Column(
                    Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Duration", style = ShiinaType.BodyStrong, color = c.ink)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        durations.toList().forEach { d ->
                            SelectChip("${d}s", selected = durationSec == d) { durationSec = d }
                        }
                    }
                    Text("Aspect", style = ShiinaType.BodyStrong, color = c.ink)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        aspects.forEach { a -> SelectChip(a, selected = aspect == a) { aspect = a } }
                    }
                    Text("Resolution", style = ShiinaType.BodyStrong, color = c.ink)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        resolutions.forEach { r -> SelectChip(r, selected = resolution == r) { resolution = r } }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            ShiinaButton(
                text = if (busy) "Working…" else "Generate video",
                enabled = !busy && prompt.isNotBlank(),
                onClick = {
                    val p = prompt.trim()
                    if (p.isEmpty()) return@ShiinaButton
                    busy = true
                    error = null
                    savedMessage = null
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) {
                                provider.generate(p, durationSec, aspect, resolution)
                            }
                            lastResult = result
                            val persisted = withContext(Dispatchers.IO) {
                                persistVideoResult(context, result, p, durationSec, aspect, resolution)
                            }
                            if (persisted != null) {
                                lastResult = persisted
                                history = MediaHistoryStore.loadVideos(context)
                            }
                        } catch (t: Throwable) {
                            error = t.message?.take(300) ?: "Video generation failed."
                        } finally {
                            busy = false
                        }
                    }
                },
            )

            // Progress text comes ONLY from provider.stage. No % is ever shown.
            // Queued is also the idle stage (the port starts there), so it is
            // meaningful only while a generation is actually running.
            if (busy || stage == VideoGenStage.Submitted || stage == VideoGenStage.Running) {
                Text(
                    "Status: ${stageLabel(stage)}",
                    style = ShiinaType.Caption, color = c.ink2,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (stage == VideoGenStage.Failed && error == null) {
                Text(
                    "The video service reported failure. See the provider for details.",
                    style = ShiinaType.Caption, color = c.bad, modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (error != null) {
                Text(error!!, style = ShiinaType.Caption, color = c.bad, modifier = Modifier.padding(top = 8.dp))
            }
            if (savedMessage != null) {
                Text(savedMessage!!, style = ShiinaType.Caption, color = c.ok, modifier = Modifier.padding(top = 8.dp))
            }

            val result = lastResult
            if (result != null) {
                GroupLabel("Result")
                GroupCard {
                    Column(Modifier.padding(16.dp)) {
                        VideoPreview(result = result)
                        val meta = buildList {
                            result.durationMs?.let { add("${it / 1000}s") }
                            if (result.width > 0 && result.height > 0) add("${result.width}×${result.height}")
                        }
                        if (meta.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text(meta.joinToString(" · "), style = ShiinaType.Hint, color = c.ink3)
                        }
                        Spacer(Modifier.height(10.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ShiinaButton(
                                text = "Save to movies",
                                large = false,
                                onClick = {
                                    scope.launch {
                                        try {
                                            val uri = withContext(Dispatchers.IO) {
                                                provider.saveToMovies(context, result, null)
                                            }
                                            savedMessage = "Saved to movies: $uri"
                                            error = null
                                        } catch (t: Throwable) {
                                            error = t.message ?: "Save to movies failed."
                                        }
                                    }
                                },
                            )
                            ShiinaButton(
                                text = "Open externally",
                                large = false,
                                enabled = result.file?.isFile == true || result.uri != null,
                                onClick = { openVideoExternally(context, result) },
                            )
                        }
                    }
                }
            }
        }

        GroupLabel("History")
        GroupCard {
            if (history.isEmpty()) {
                Text(
                    "No videos generated yet.",
                    style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(16.dp),
                )
            } else {
                history.reversed().forEach { row ->
                    VideoHistoryRowView(row = row)
                }
            }
        }
        FooterNote("Your generated videos are saved on this device.")
    }
}

private fun stageLabel(stage: VideoGenStage): String = when (stage) {
    VideoGenStage.Submitted -> "submitted to the video service"
    VideoGenStage.Queued -> "queued"
    VideoGenStage.Running -> "running"
    VideoGenStage.Done -> "done"
    VideoGenStage.Failed -> "failed"
}

/**
 * Platform VideoView when a real file/Uri exists (no Gradle dep needed);
 * otherwise an honest "player not available" note. Open-externally is always
 * offered alongside. ExoPlayer/Media3 is NOT a dep today (see report).
 */
@Composable
private fun VideoPreview(result: VideoGenResult) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val playUri: Uri? = remember(result.file?.absolutePath, result.uri) {
        result.uri ?: result.file?.takeIf { it.isFile }?.let { f ->
            runCatching {
                FileProvider.getUriForFile(context.applicationContext, "${context.packageName}.fileprovider", f)
            }.getOrNull() ?: Uri.fromFile(f)
        }
    }

    Column {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp))
                .background(c.fill).border(0.5.dp, c.hair, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (playUri != null) {
                var videoView by remember(playUri) { mutableStateOf<VideoView?>(null) }
                AndroidView(
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            setVideoURI(playUri)
                            setOnPreparedListener { it.isLooping = true; start() }
                            videoView = this
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(220.dp),
                )
                DisposableEffect(playUri) {
                    onDispose { runCatching { videoView?.stopPlayback() } }
                }
            } else {
                Text(
                    "Player not available for this result.",
                    style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(16.dp),
                )
            }
        }
        if (playUri != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                "Use Open externally if playback doesn't start.",
                style = ShiinaType.Hint, color = c.ink3,
            )
        }
    }
}

@Composable
private fun VideoHistoryRowView(row: VideoHistoryRow) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val file = remember(row.path) { File(row.path) }
    val date = remember(row.createdAtMs) {
        if (row.createdAtMs > 0) SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(row.createdAtMs)) else ""
    }
    // One lightweight row per history entry (#59 parity): prompt + date and
    // the intrinsic video choices it was made with. The file itself plays in
    // the Result card above (the newest result already autoplays there), so
    // embedding a VideoView per row only duplicated playback; Open externally
    // stays for older rows. The device path is never shown — "missing" says
    // everything it said.
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(row.prompt.ifBlank { "(video)" }, style = ShiinaType.Body, color = c.ink, maxLines = 2)
        Text(
            listOf(date, "${row.durationSec}s", row.aspect, row.resolution)
                .filter { it.isNotBlank() }.joinToString(" · "),
            style = ShiinaType.Hint, color = c.ink3, maxLines = 1,
        )
        Spacer(Modifier.height(6.dp))
        if (file.isFile) {
            ShiinaButton(
                text = "Open externally",
                large = false,
                onClick = { openVideoExternally(context, VideoGenResult(file = file)) },
            )
        } else {
            Text("File missing on device.", style = ShiinaType.Hint, color = c.warn)
        }
    }
}

private fun openVideoExternally(context: android.content.Context, result: VideoGenResult) {
    val uri: Uri = result.uri ?: result.file?.let { f ->
        runCatching {
            FileProvider.getUriForFile(context.applicationContext, "${context.packageName}.fileprovider", f)
        }.getOrNull() ?: Uri.fromFile(f)
    } ?: return
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, result.mime.ifBlank { "video/*" })
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(intent) }
}

/** Records a real file result in videos.json; Uri-only results are copied to filesDir/media/videos/. */
private fun persistVideoResult(
    context: android.content.Context,
    result: VideoGenResult,
    prompt: String,
    durationSec: Int,
    aspect: String,
    resolution: String,
): VideoGenResult? {
    val existing = result.file
    if (existing != null && existing.isFile && existing.length() > 0) {
        MediaHistoryStore.appendVideo(context, prompt, existing, durationSec, aspect, resolution)
        return result
    }
    val src = result.uri ?: return null
    val dir = MediaHistoryStore.generatedVideosDir(context)
    val file = File(dir, "shiina-${System.currentTimeMillis()}.mp4")
    val resolver = context.applicationContext.contentResolver
    val copied = resolver.openInputStream(src)?.use { input ->
        file.outputStream().use { out -> input.copyTo(out) }
        true
    } ?: false
    if (!copied || file.length() == 0L) {
        runCatching { file.delete() }
        return null
    }
    MediaHistoryStore.appendVideo(context, prompt, file, durationSec, aspect, resolution)
    return result.copy(file = file)
}
