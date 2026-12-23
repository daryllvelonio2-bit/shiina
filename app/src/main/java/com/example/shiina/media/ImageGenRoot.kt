package com.example.shiina.media

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.shiina.core.model.ImageAspect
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
 * P216: image generation via a host-supplied [ImageGenPort] only.
 *
 * Mount contract (host wiring, NOT done here — see final report):
 * `ImageGenRoot(onBack = ..., provider = <adapter over core ImagePort>, onAddToChat = { uri -> ... })`
 * - null [provider]: honest "connect an image provider" state; Generate is
 *   disabled and no bitmap/file/history row is ever fabricated.
 * - non-null: Generate calls `provider.generate(prompt, aspect, count=1)`;
 *   each returned [ImageGenResult] is persisted under
 *   `filesDir/media/images/...` (when it only carries a bitmap) and appended
 *   to `filesDir/media/images.json` ({id,prompt,path,createdAtMs}). Results
 *   that already carry a real file are recorded against that path.
 * - Save-to-gallery is a real MediaStore insert (Pictures/Shiina) via the port.
 * - [onAddToChat]: when non-null, result/history rows offer "Add to chat",
 *   which hands the file's content Uri to the host (ChatLoopRunner attachment).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ImageGenRoot(
    onBack: () -> Unit,
    provider: ImageGenPort? = null,
    onAddToChat: ((Uri) -> Unit)? = null,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()

    var prompt by remember { mutableStateOf("") }
    var aspect by remember { mutableStateOf(ImageAspect.Square) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var history by remember(context) { mutableStateOf(MediaHistoryStore.loadImages(context)) }
    var lastResult by remember { mutableStateOf<ImageGenResult?>(null) }
    var savedMessage by remember { mutableStateOf<String?>(null) }

    // Available aspects come from the port's capabilities (core ImageCapabilities.aspects);
    // with no port we still list the core enum but Generate stays disabled.
    val aspects: List<ImageAspect> = provider?.capabilities?.aspects?.toList()?.ifEmpty { null }
        ?: ImageAspect.entries
    LaunchedEffect(provider) {
        if (aspect !in aspects) aspect = aspects.firstOrNull() ?: ImageAspect.Square
    }

    fun refreshHistory() { history = MediaHistoryStore.loadImages(context) }

    PlainPage(title = "Generate image", onBack = onBack) {
        if (provider == null) {
            GroupLabel("Image provider")
            GroupCard {
                Column(Modifier.padding(16.dp)) {
                    Text(
                        "Connect an image provider",
                        style = ShiinaType.BodyStrong,
                        color = c.ink,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "No image model is configured. Generation is unavailable until the host " +
                            "supplies an image provider (core ImagePort / ImageModel). Nothing is " +
                            "generated or saved in this state.",
                        style = ShiinaType.Caption,
                        color = c.ink3,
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
                                Text("Describe the image…", style = ShiinaType.Body, color = c.ink3)
                            }
                            inner()
                        },
                    )
                    if (provider.modelName.isNotBlank()) {
                        Text(provider.modelName, style = ShiinaType.Hint, color = c.ink3)
                    }
                }
            }

            // One Options section (#59/#60 shape): chips wrap (FlowRow) so a
            // wide aspect set stays reachable on narrow phones instead of
            // clipping off-screen in a Row (the #60 fix).
            GroupLabel("Aspect")
            GroupCard {
                Column(
                    Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        aspects.forEach { a ->
                            SelectChip(a.wire, selected = aspect == a) { aspect = a }
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            ShiinaButton(
                text = if (busy) "Generating…" else "Generate",
                enabled = !busy && prompt.isNotBlank(),
                onClick = {
                    val p = prompt.trim()
                    if (p.isEmpty() || provider == null) return@ShiinaButton
                    busy = true
                    error = null
                    savedMessage = null
                    scope.launch {
                        try {
                            val results = withContext(Dispatchers.IO) {
                                provider.generate(p, aspect, 1)
                            }
                            val first = results.firstOrNull()
                            if (first == null) {
                                error = "The image service returned no image."
                            } else {
                                lastResult = first
                                // Persist a real file + history row. Bitmap-only results are
                                // written under filesDir/media/images/; file results keep their path.
                                val persisted = withContext(Dispatchers.IO) {
                                    persistImageResult(context, first, p)
                                }
                                if (persisted != null) {
                                    lastResult = persisted
                                    refreshHistory()
                                }
                            }
                        } catch (t: Throwable) {
                            error = t.message?.take(300) ?: "Image generation failed."
                        } finally {
                            busy = false
                        }
                    }
                },
            )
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
                        ImagePreview(result = result)
                        if (!result.revisedPrompt.isNullOrBlank()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Revised prompt: ${result.revisedPrompt}",
                                style = ShiinaType.Caption, color = c.ink3,
                            )
                        }
                        val dims = listOf(result.width, result.height).filter { it > 0 }
                        if (dims.size == 2) {
                            Text("${dims[0]} × ${dims[1]}", style = ShiinaType.Hint, color = c.ink3)
                        }
                        Spacer(Modifier.height(10.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ShiinaButton(
                                text = "Save to gallery",
                                large = false,
                                onClick = {
                                    scope.launch {
                                        try {
                                            val uri = withContext(Dispatchers.IO) {
                                                provider.saveToGallery(context, result, null)
                                            }
                                            savedMessage = "Saved to gallery: $uri"
                                            error = null
                                        } catch (t: Throwable) {
                                            error = t.message ?: "Save to gallery failed."
                                        }
                                    }
                                },
                            )
                            if (onAddToChat != null) {
                                val uri = result.contentUri(context)
                                ShiinaButton(
                                    text = "Add to chat",
                                    large = false,
                                    enabled = uri != null,
                                    onClick = { uri?.let(onAddToChat) },
                                )
                            }
                        }
                    }
                }
            }
        }

        GroupLabel("History")
        GroupCard {
            if (history.isEmpty()) {
                Text(
                    "No images generated yet.",
                    style = ShiinaType.Caption, color = c.ink3,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                history.reversed().forEach { row ->
                    ImageHistoryRowView(
                        row = row,
                        onAddToChat = onAddToChat,
                    )
                }
            }
        }
        FooterNote("Your generated images are saved on this device.")
    }
}

@Composable
private fun ImagePreview(result: ImageGenResult) {
    val c = LocalShiinaColors.current
    // Single decode source (#59): the result's own bitmap, or its file decoded
    // once off the main thread. The Generate handler no longer keeps a second
    // lastBitmap copy of the same decode.
    var decoded by remember(result.file?.absolutePath, result.bitmap) { mutableStateOf(result.bitmap) }
    LaunchedEffect(result.file?.absolutePath, result.bitmap) {
        if (decoded == null && result.file != null) {
            decoded = withContext(Dispatchers.IO) { result.decodeBitmap() }
        }
    }
    val bmp = decoded ?: result.bitmap
    Box(
        Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp))
            .background(c.fill).border(0.5.dp, c.hair, RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) {
            Image(
                painter = BitmapPainter(bmp.asImageBitmap()),
                contentDescription = "Generated image",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(
                "Image preview unavailable",
                style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(16.dp),
            )
        }
    }
}

@Composable
private fun ImageHistoryRowView(row: ImageHistoryRow, onAddToChat: ((Uri) -> Unit)?) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val file = remember(row.path) { File(row.path) }
    var bmp by remember(row.path) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(row.path) {
        if (file.isFile) bmp = withContext(Dispatchers.IO) { ImageGenResult(file = file).decodeBitmap() }
    }
    val date = remember(row.createdAtMs) {
        if (row.createdAtMs > 0) SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(row.createdAtMs)) else ""
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.height(56.dp).aspectRatio(1f).clip(RoundedCornerShape(10.dp))
                    .background(c.fill).border(0.5.dp, c.hair, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                val b = bmp
                if (b != null) {
                    Image(
                        painter = BitmapPainter(b.asImageBitmap()),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                    )
                } else {
                    Text(if (file.isFile) "…" else "missing", style = ShiinaType.Hint, color = c.ink3)
                }
            }
            Spacer(Modifier.padding(horizontal = 6.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    row.prompt.ifBlank { "(image)" },
                    style = ShiinaType.Body, color = c.ink, maxLines = 2,
                )
                Text(
                    // #59: show the date only — the full device path was a
                    // thumbnail-row leak and adds nothing over "missing".
                    date,
                    style = ShiinaType.Hint, color = c.ink3, maxLines = 1,
                )
            }
        }
        if (onAddToChat != null && file.isFile) {
            val uri = remember(row.path) { ImageGenResult(file = file).contentUri(context) }
            if (uri != null) {
                Spacer(Modifier.height(6.dp))
                ShiinaButton(text = "Add to chat", large = false, onClick = { onAddToChat(uri) })
            }
        }
    }
}

/** Writes a bitmap-only result to filesDir/media/images/<id>.png and records it; file results just get a history row. */
private fun persistImageResult(context: android.content.Context, result: ImageGenResult, prompt: String): ImageGenResult? {
    val existing = result.file
    if (existing != null && existing.isFile && existing.length() > 0) {
        MediaHistoryStore.appendImage(context, prompt, existing)
        return result
    }
    val bmp = result.bitmap ?: return null
    val dir = MediaHistoryStore.generatedImagesDir(context)
    val ext = when (result.mime.substringAfter('/', "").lowercase()) {
        "jpeg", "jpg" -> "jpg"
        "webp" -> "webp"
        "gif" -> "gif"
        else -> "png"
    }
    val file = File(dir, "shiina-${System.currentTimeMillis()}.$ext")
    val fmt = when (result.mime.lowercase()) {
        "image/jpeg", "image/jpg" -> Bitmap.CompressFormat.JPEG
        "image/webp" -> Bitmap.CompressFormat.WEBP
        else -> Bitmap.CompressFormat.PNG
    }
    file.outputStream().use { out ->
        if (!bmp.compress(fmt, 95, out)) return null
    }
    MediaHistoryStore.appendImage(context, prompt, file)
    return result.copy(file = file)
}
