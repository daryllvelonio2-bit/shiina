package com.example.shiina.voice

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RowValue
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

data class PackCatalogEntry(val id: String, val title: String, val detail: String, val url: String, val fileName: String)

/** Downloadable sherpa-onnx packs (P152). URLs are the upstream model hosts. */
object VoicePackCatalog {
    val ENTRIES: List<PackCatalogEntry> = listOf(
        PackCatalogEntry("sherpa-zipformer-en", "English streaming Zipformer", "sherpa-onnx-streaming-zipformer-en-20M.onnx",
            "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-20M/resolve/main/model.onnx", "model.onnx"),
        PackCatalogEntry("sherpa-paraformer-zh", "Chinese Paraformer", "sherpa-onnx-paraformer-zh (model + tokens)",
            "https://huggingface.co/csukuangfj/sherpa-onnx-paraformer-zh/resolve/main/model.onnx", "model.onnx"),
        PackCatalogEntry("sherpa-whisper-tiny-en", "Whisper tiny English", "sherpa-onnx-whisper-tiny.en",
            "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny.en/resolve/main/tiny.en-encoder.onnx", "tiny.en-encoder.onnx"),
    )
}

/**
 * On-device voice packs (P152). Real scan only: a pack is a real directory
 * under `filesDir/voice-packs/`. Enabling is honest — it requires the sherpa
 * native runtime library present in this build AND non-empty model files in
 * the pack directory; otherwise the row says exactly what is missing. Nothing
 * here claims an imported pack works offline (no sherpa dependency is wired).
 */
object VoicePacksStore {
    const val DIR_NAME = "voice-packs"

    /** File that marks the currently enabled pack (its directory name). */
    private const val ENABLED_FILE = ".enabled-pack"

    fun root(context: Context): File = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    /** Real pack directories (immediate sub-directories of the packs root). */
    fun scan(context: Context): List<File> =
        root(context).listFiles()?.filter { it.isDirectory }?.sortedBy { it.name.lowercase() }.orEmpty()

    /** Non-empty regular files directly inside a pack directory. */
    fun modelFiles(pack: File): List<File> =
        pack.listFiles()?.filter { it.isFile && it.length() > 0L }?.sortedBy { it.name.lowercase() }.orEmpty()

    fun enabledPackName(context: Context): String? =
        runCatching { File(root(context), ENABLED_FILE).readText().trim().takeIf { it.isNotBlank() } }.getOrNull()

    fun setEnabledPack(context: Context, name: String?) {
        val f = File(root(context), ENABLED_FILE)
        if (name.isNullOrBlank()) f.delete() else f.writeText(name)
    }

    /** Honest availability probe: sherpa native lib in this build + real model files. */
    fun availability(context: Context, pack: File): PackAvailability {
        val lib = sherpaNativeLibPresent(context)
        val models = modelFiles(pack)
        val missing = buildList {
            if (!lib) add("sherpa runtime library is not in this build")
            if (models.isEmpty()) add("no model files in this pack folder")
        }
        return PackAvailability(available = missing.isEmpty(), missing = missing, modelCount = models.size)
    }

    /** True only when a real sherpa native library is bundled/extracted for this app. */
    fun sherpaNativeLibPresent(context: Context): Boolean {
        val appContext = context.applicationContext
        val abiDirs = listOfNotNull(appContext.applicationInfo.nativeLibraryDir)
        val candidates = listOf(
            "libsherpa-onnx-c-api.so",
            "libsherpa-onnx.so",
            "libonnxruntime.so",
        )
        return abiDirs.any { dir ->
            candidates.any { name -> File(dir, name).isFile }
        }
    }

    /** Copy a SAF-picked file into a new pack directory. [displayName] is the
     * file's own name from the picker; returns the created pack dir. */
    fun importFile(context: Context, uri: Uri, displayName: String): File {
        val base = displayName.substringAfterLast('/').substringBeforeLast('.').ifBlank { "imported-pack" }
        val safeBase = base.replace(Regex("[^A-Za-z0-9._-]"), "-")
        var dir = File(root(context), safeBase)
        var suffix = 2
        while (dir.exists()) {
            dir = File(root(context), "$safeBase-$suffix")
            suffix++
        }
        dir.mkdirs()
        val targetName = displayName.substringAfterLast('/').ifBlank { "model.bin" }
        val target = File(dir, targetName)
        context.applicationContext.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        } ?: error("Could not read the picked file.")
        return dir
    }

    /** Download [url] into a new pack dir, streaming to disk; returns the pack. */
    fun downloadPack(context: Context, entry: PackCatalogEntry): File {
        val dir = File(root(context), entry.id).apply { mkdirs() }
        val target = File(dir, entry.fileName)
        val conn = (URL(entry.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 60000; instanceFollowRedirects = true
        }
        if (conn.responseCode !in 200..299) { conn.disconnect(); error("Download failed (HTTP ${conn.responseCode}).") }
        conn.inputStream.use { input -> target.outputStream().use { out -> input.copyTo(out) } }
        conn.disconnect()
        return dir
    }

    /** Unzip a SAF-picked .zip into a new pack directory. */
    fun importZip(context: Context, uri: Uri, displayName: String): File {
        val base = displayName.substringAfterLast('/').substringBeforeLast('.').ifBlank { "imported-pack" }
            .replace(Regex("[^A-Za-z0-9._-]"), "-")
        var dir = File(root(context), base); var n = 2
        while (dir.exists()) { dir = File(root(context), "$base-$n"); n++ }
        dir.mkdirs()
        context.applicationContext.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zip ->
                var e = zip.nextEntry
                while (e != null) {
                    val out = File(dir, e.name).canonicalFile
                    if (!out.path.startsWith(dir.canonicalPath)) error("Zip entry escapes pack folder: ${e.name}")
                    if (e.isDirectory) out.mkdirs()
                    else { out.parentFile?.mkdirs(); out.outputStream().use { o -> zip.copyTo(o) } }
                    zip.closeEntry(); e = zip.nextEntry
                }
            }
        } ?: error("Could not read the picked file.")
        return dir
    }

    fun delete(context: Context, pack: File): Boolean {
        if (enabledPackName(context) == pack.name) setEnabledPack(context, null)
        return runCatching { pack.deleteRecursively() }.getOrDefault(false)
    }

    data class PackAvailability(
        val available: Boolean,
        val missing: List<String>,
        val modelCount: Int,
    )
}

@Composable
fun VoicePacksRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableStateOf(0) }
    var notice by remember { mutableStateOf<String?>(null) }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                notice = runCatching {
                    val name = withContext(Dispatchers.IO) { queryDisplayName(context, uri) }
                    val pack = withContext(Dispatchers.IO) {
                        if (name.endsWith(".zip", ignoreCase = true)) VoicePacksStore.importZip(context, uri, name)
                        else VoicePacksStore.importFile(context, uri, name)
                    }
                    "Imported “${pack.name}” into voice packs."
                }.exceptionOrNull()?.let { "Import failed: ${it.message ?: it.javaClass.simpleName}" }
                tick++
            }
        }
    }

    PlainPage(title = "Voice packs", onBack = onBack) {
        val packs = remember(tick) { VoicePacksStore.scan(context) }
        val enabledName = remember(tick) { VoicePacksStore.enabledPackName(context) }
        val sherpaPresent = remember { VoicePacksStore.sherpaNativeLibPresent(context) }

        if (notice != null) {
            Text(
                notice!!,
                style = ShiinaType.Caption,
                color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        GroupLabel("On-device packs")
        if (packs.isEmpty()) {
            GroupCard {
                Text(
                    "No voice packs imported yet. Import a model file and it will appear here.\n" +
                        "Packs live in files/voice-packs. A pack can only be turned on " +
                        "when this build carries the sherpa runtime and the pack folder " +
                        "really contains model files.",
                    style = ShiinaType.Caption,
                    color = c.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        } else {
            GroupCard {
                packs.forEachIndexed { index, pack ->
                    val availability = remember(pack.absolutePath, tick) {
                        VoicePacksStore.availability(context, pack)
                    }
                    val isEnabled = enabledName == pack.name
                    val status = when {
                        isEnabled && availability.available -> "On"
                        isEnabled -> "On — unavailable"
                        availability.available -> "Ready"
                        else -> "Not available"
                    }
                    ListRow(
                        title = pack.name,
                        subtitle = buildString {
                            append("${availability.modelCount} file(s)")
                            if (!availability.available) {
                                append(" · missing: ")
                                append(availability.missing.joinToString(", "))
                            }
                        },
                        first = index == 0,
                        showIcon = false,
                        value = status,
                        valueTone = if (status == "On" || status == "Ready") ValueTone.Ok else ValueTone.Warn,
                        chevron = false,
                        onClick = {
                            if (availability.available) {
                                VoicePacksStore.setEnabledPack(context, if (isEnabled) null else pack.name)
                                notice = if (isEnabled) "“${pack.name}” turned off."
                                else "“${pack.name}” is now the on-device voice pack."
                                tick++
                            } else {
                                notice = "“${pack.name}” can't be turned on yet: ${availability.missing.joinToString(", ")}."
                            }
                        },
                    )
                    ListRow(
                        title = "Delete pack",
                        subtitle = pack.name,
                        first = false,
                        showIcon = false,
                        danger = true,
                        chevron = false,
                        onClick = {
                            val removed = VoicePacksStore.delete(context, pack)
                            notice = if (removed) "Deleted “${pack.name}”." else "Could not delete “${pack.name}”."
                            tick++
                        },
                    )
                }
            }
        }

        Text(
            if (sherpaPresent) "Sherpa runtime library found in this build."
            else "No sherpa runtime library in this build — packs can be imported and stored, but not used offline until a sherpa build is installed.",
            style = ShiinaType.Caption,
            color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        GroupLabel("Download packs")
        GroupCard {
            VoicePackCatalog.ENTRIES.forEachIndexed { index, entry ->
                ListRow(title = entry.title, subtitle = entry.detail, first = index == 0, showIcon = false,
                    value = if (notice == "Downloading ${entry.title}\u2026") "Downloading\u2026" else "Download", chevron = false,
                    onClick = {
                        notice = "Downloading ${entry.title}\u2026"
                        scope.launch {
                            notice = runCatching {
                                val pack = withContext(Dispatchers.IO) { VoicePacksStore.downloadPack(context, entry) }
                                "Downloaded \u201c${pack.name}\u201d. It still needs the sherpa runtime in this build to be usable offline."
                            }.exceptionOrNull()?.let { "Download failed: ${it.message ?: it.javaClass.simpleName}" }
                            tick++
                        }
                    })
            }
        }
        ShiinaButton(
            text = "Import pack file or .zip",
            onClick = { importLauncher.launch(arrayOf("*/*")) },
            large = false,
        )
        Text(
            "Import copies the picked file into files/voice-packs. It does not download anything and does not make a pack usable by itself.",
            style = ShiinaType.Caption,
            color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        // Keep RowValue referenced for host reuse parity with plain-list rows.
        RowValue("")
    }
}

private fun queryDisplayName(context: Context, uri: Uri): String {
    val appContext = context.applicationContext
    appContext.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) {
                val name = cursor.getString(idx)
                if (!name.isNullOrBlank()) return name
            }
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/') ?: "imported-pack"
}

/** Named screen for P152 (routes to [VoicePacksRoot]). */
@Composable
fun VoicePacksScreen(onBack: () -> Unit) = VoicePacksRoot(onBack)
