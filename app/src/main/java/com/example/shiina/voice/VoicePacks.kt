package com.example.shiina.voice

import android.content.Context
import android.net.Uri
import android.os.StatFs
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
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.zip.ZipInputStream

/** One downloadable file of a [PackCatalogEntry] (P152 multi-file packs). */
data class PackFile(val url: String, val fileName: String)

data class PackCatalogEntry(val id: String, val title: String, val detail: String, val files: List<PackFile>)

/**
 * Downloadable sherpa-onnx packs (P152). Entries mirror Mika's bundled
 * voice-models catalog (`assets/voice-models/catalog.json`): complete
 * SenseVoice / Whisper packs (model + tokens, encoder + decoder + tokens)
 * from the upstream sherpa-onnx model hosts, so a downloaded pack passes
 * [SherpaOfflineStt.detectShape] as-is.
 */
object VoicePackCatalog {
    val ENTRIES: List<PackCatalogEntry> = listOf(
        PackCatalogEntry(
            "sensevoice-small-int8", "SenseVoice small (int8)",
            "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17 (model.int8.onnx + tokens.txt)",
            listOf(
                PackFile(
                    "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/model.int8.onnx",
                    "model.int8.onnx",
                ),
                PackFile(
                    "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/tokens.txt",
                    "tokens.txt",
                ),
            ),
        ),
        PackCatalogEntry(
            "whisper-base-int8", "Whisper base (int8)",
            "sherpa-onnx-whisper-base (encoder + decoder + tokens)",
            listOf(
                PackFile(
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-encoder.int8.onnx",
                    "base-encoder.int8.onnx",
                ),
                PackFile(
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-decoder.int8.onnx",
                    "base-decoder.int8.onnx",
                ),
                PackFile(
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-tokens.txt",
                    "base-tokens.txt",
                ),
            ),
        ),
    )
}

/**
 * On-device voice packs (P152). Real scan only: a pack is a real directory
 * under `filesDir/voice-packs/`. Enabling is honest — it requires the sherpa
 * native runtime library present in this build AND the
 * `com.k2fsa.sherpa.onnx.*` API classes resolvable at runtime AND non-empty
 * model files in the pack directory; otherwise the row says exactly what is
 * missing. Nothing here claims an imported pack works offline.
 *
 * Offline recognition (P152): the sherpa-onnx 2.0.3 static AAR is bundled
 * (`app/libs/sherpa-onnx-2.0.3-static.aar`, arm64-v8a only — other ABIs
 * honestly report "not available"), and [SherpaOfflineStt] loads an enabled
 * pack (SenseVoice or Whisper shape) through `com.k2fsa.sherpa.onnx.*`.
 * Enabling additionally requires the pack to match a loadable shape
 * ([SherpaOfflineStt.detectShape]).
 *
 * Download/import never write into the live pack directory: they stage under
 * `.staging/` and commit by rename only once the whole file/zip landed, so a
 * failed or killed transfer cannot leave a half-written pack that [scan] would
 * present as installed (Mika `VoicePackStore` staging discipline, simplified:
 * no versioned catalog/sizes in Shiina). Deletes are confined to the packs
 * root and never follow symlinks out of it.
 */
object VoicePacksStore {
    const val DIR_NAME = "voice-packs"

    /** Staging area for download/import; never a pack itself, excluded from [scan]. */
    const val STAGING_DIR = ".staging"

    /** File that marks the currently enabled pack (its directory name). */
    private const val ENABLED_FILE = ".enabled-pack"

    fun root(context: Context): File = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    /** Real pack directories (immediate sub-directories of the packs root, staging excluded). */
    fun scan(context: Context): List<File> =
        root(context).listFiles()
            ?.filter { it.isDirectory && it.name != STAGING_DIR }
            ?.sortedBy { it.name.lowercase() }.orEmpty()

    /** Non-empty regular files directly inside a pack directory. */
    fun modelFiles(pack: File): List<File> =
        pack.listFiles()?.filter { it.isFile && it.length() > 0L }?.sortedBy { it.name.lowercase() }.orEmpty()

    fun enabledPackName(context: Context): String? =
        runCatching { File(root(context), ENABLED_FILE).readText().trim().takeIf { it.isNotBlank() } }.getOrNull()

    fun setEnabledPack(context: Context, name: String?) {
        val f = File(root(context), ENABLED_FILE)
        if (name.isNullOrBlank()) f.delete() else f.writeText(name)
    }

    /** True only when the sherpa Kotlin API class is resolvable in this build. */
    fun sherpaApiPresent(): Boolean =
        runCatching { Class.forName("com.k2fsa.sherpa.onnx.OfflineRecognizer"); true }.getOrDefault(false)

    /** Honest availability probe: sherpa native lib + API class in this build + real model files. */
    fun availability(context: Context, pack: File): PackAvailability {
        val base = availabilityFor(
            libPresent = sherpaNativeLibPresent(context),
            apiPresent = sherpaApiPresent(),
            modelCount = modelFiles(pack).size,
        )
        // P152: files present is not enough — the pack must also match a
        // shape SherpaOfflineStt can load (SenseVoice or Whisper pair).
        val shape = SherpaOfflineStt.detectShape(pack)
        return if (shape is SherpaOfflineStt.Shape.Unsupported) {
            PackAvailability(
                available = false,
                missing = base.missing + shape.reason,
                modelCount = base.modelCount,
            )
        } else {
            base
        }
    }

    /**
     * Pure fail-closed gate behind [availability] (separated so the matrix is
     * JVM-testable without Android or a bundled sherpa runtime): enabling a
     * pack needs the Kotlin API class, the native library, AND model files.
     * Each absent piece is named separately; both sherpa pieces trace to the
     * one missing AAR `app/libs/sherpa-onnx-2.0.3-static.aar`.
     */
    internal fun availabilityFor(libPresent: Boolean, apiPresent: Boolean, modelCount: Int): PackAvailability {
        val missing = buildList {
            if (!apiPresent) add("sherpa Kotlin API blocked: com.k2fsa.sherpa.onnx.OfflineRecognizer not in this build — sherpa AAR app/libs/sherpa-onnx-2.0.3-static.aar absent")
            if (!libPresent) add("sherpa native library blocked: no bundled libsherpa-onnx*.so/libonnxruntime.so — same sherpa AAR app/libs/sherpa-onnx-2.0.3-static.aar absent")
            if (modelCount <= 0) add("no model files in this pack folder")
        }
        return PackAvailability(available = missing.isEmpty(), missing = missing, modelCount = modelCount.coerceAtLeast(0))
    }

    /** True only when a real sherpa native library is bundled/extracted for this app. */
    fun sherpaNativeLibPresent(context: Context): Boolean {
        val appContext = context.applicationContext
        val abiDirs = listOfNotNull(appContext.applicationInfo.nativeLibraryDir)
        val candidates = listOf(
            // The bundled sherpa-onnx 2.0.3 static AAR's only arm64 native
            // library is the JNI shim; probing only c-api/onnxruntime names
            // made the enable-gate report "blocked" forever (P152).
            "libsherpa-onnx-jni.so",
            "libsherpa-onnx-c-api.so",
            "libsherpa-onnx.so",
            "libonnxruntime.so",
        )
        return abiDirs.any { dir ->
            candidates.any { name -> File(dir, name).isFile }
        }
    }

    // ------------------------------------------------------------ staging

    /** True when [child] is strictly inside [parent] (canonical, separator-aware: a sibling like `pack-evil` next to `pack` is not inside). */
    internal fun isInsideDir(parent: File, child: File): Boolean {
        val p = parent.canonicalFile.path
        val c = child.canonicalFile.path
        return c != p && c.startsWith(p + File.separator)
    }

    /** One safe path segment from an untrusted name (picker display name, catalog id, zip tag): no separators, no leading dots, never "."/"..". */
    internal fun safeChildName(raw: String, fallback: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        val safe = base.replace(Regex("[^A-Za-z0-9._-]"), "-").trim('.', '-')
        return safe.ifBlank { fallback }
    }

    /**
     * Delete [target]'s tree without leaving [rootDir] and without following
     * symlinks: a link inside the tree is deleted as a link, its target is
     * never touched (unlike `File.deleteRecursively`, which walks into linked
     * directories). Refuses the root itself and anything outside it.
     * Returns true when nothing of [target] remains afterwards.
     */
    internal fun deleteTreeInside(rootDir: File, target: File): Boolean {
        val path = target.toPath()
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return true
        val rootPath = rootDir.canonicalFile
        val isLink = Files.isSymbolicLink(path)
        // A symlink's canonical path resolves to its target (possibly outside
        // the root); what must be inside the root is the link's own location.
        val inside = if (isLink) {
            val parent = target.absoluteFile.parentFile?.canonicalFile
            parent != null && (parent == rootPath || parent.path.startsWith(rootPath.path + File.separator))
        } else {
            isInsideDir(rootPath, target.canonicalFile)
        }
        if (!inside) return false
        if (isLink) return runCatching { Files.delete(path) }.isSuccess &&
            !Files.exists(path, LinkOption.NOFOLLOW_LINKS)
        var ok = true
        if (target.isDirectory) {
            target.listFiles()?.forEach { child -> if (!deleteTreeInside(rootDir, child)) ok = false }
        }
        if (!runCatching { Files.delete(path) }.isSuccess) ok = false
        return ok && !Files.exists(path, LinkOption.NOFOLLOW_LINKS)
    }

    /** Fresh empty staging directory for one download/import ([tag] sanitised). */
    private fun stagingDir(context: Context, tag: String): File {
        val rootDir = root(context)
        val dir = File(File(rootDir, STAGING_DIR), safeChildName(tag, "import"))
        deleteTreeInside(rootDir, dir)
        dir.mkdirs()
        return dir
    }

    /** Drop a failed staging directory; called on every download/import failure path. */
    private fun abandonStaging(context: Context, staging: File) {
        runCatching { deleteTreeInside(root(context), staging) }
        runCatching { staging.parentFile?.delete() } // only succeeds when now empty
    }

    /** Replace [targetName] with the staged tree by rename (same filesystem: the packs root). */
    private fun commitStaging(context: Context, staging: File, targetName: String): File {
        val rootDir = root(context)
        val target = File(rootDir, safeChildName(targetName, "pack"))
        require(isInsideDir(rootDir, target)) { "invalid pack name '$targetName'" }
        if (target.exists() && !deleteTreeInside(rootDir, target)) {
            abandonStaging(context, staging)
            error("Could not replace the existing “${target.name}” pack.")
        }
        if (!staging.renameTo(target)) {
            abandonStaging(context, staging)
            error("Could not install the pack as “${target.name}”.")
        }
        runCatching { staging.parentFile?.delete() } // staging root, when now empty
        return target
    }

    /** First unused pack directory name for [base] under the packs root. */
    private fun uniquePackName(context: Context, base: String): String {
        var name = base
        var suffix = 2
        while (File(root(context), name).exists()) {
            name = "$base-$suffix"
            suffix++
        }
        return name
    }

    /** Copy a SAF-picked file into a new pack directory. [displayName] is the
     * file's own name from the picker; returns the created pack dir. */
    fun importFile(context: Context, uri: Uri, displayName: String): File {
        val rawName = displayName.substringAfterLast('/').substringAfterLast('\\')
        val fileName = safeChildName(rawName, "model.bin")
        val base = safeChildName(fileName.substringBeforeLast('.', fileName), "imported-pack")
        val staging = stagingDir(context, "import-$base")
        try {
            val target = File(staging, fileName)
            context.applicationContext.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: error("Could not read the picked file.")
            if (!target.isFile || target.length() == 0L) error("The picked file is empty.")
            return commitStaging(context, staging, uniquePackName(context, base))
        } catch (e: Exception) {
            abandonStaging(context, staging)
            throw e
        }
    }

    /**
     * Download [entry] into its pack dir, streaming to staging first; returns
     * the pack. Any failure (HTTP error, short/empty body, no free space,
     * killed stream) abandons staging and leaves a previously downloaded pack
     * of the same id untouched — never a half-written pack in [scan].
     */
    fun downloadPack(context: Context, entry: PackCatalogEntry): File {
        val staging = stagingDir(context, "download-${entry.id}")
        try {
            // Whole pack or nothing: every file lands in staging first, and
            // any failure abandons the staging tree untouched (the previous
            // pack of the same id stays exactly as it was).
            for (file in entry.files) {
                val http = (URL(file.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000; readTimeout = 60000; instanceFollowRedirects = true
                }
                try {
                    val code = http.responseCode
                    if (code !in 200..299) error("Download failed (HTTP $code) for ${file.fileName}.")
                    val length = http.contentLengthLong
                    if (length > 0L) {
                        val free = runCatching { StatFs(root(context).path).availableBytes }.getOrDefault(-1L)
                        if (free >= 0L && length > free) error("Not enough free space for this pack ($length bytes needed for ${file.fileName}).")
                    }
                    val target = File(staging, safeChildName(file.fileName, "model.bin"))
                    http.inputStream.use { input -> target.outputStream().use { out -> input.copyTo(out) } }
                    if (!target.isFile || target.length() == 0L) error("Downloaded file ${file.fileName} is empty.")
                } finally {
                    http.disconnect()
                }
            }
            return commitStaging(context, staging, entry.id)
        } catch (e: Exception) {
            abandonStaging(context, staging)
            throw e
        }
    }

    /** Unzip a SAF-picked .zip into a new pack directory (staged; entry paths confined to the pack). */
    fun importZip(context: Context, uri: Uri, displayName: String): File {
        val rawName = displayName.substringAfterLast('/').substringAfterLast('\\')
        val base = safeChildName(rawName.substringBeforeLast('.', rawName), "imported-pack")
        val staging = stagingDir(context, "import-$base")
        try {
            context.applicationContext.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input).use { zip ->
                    var e = zip.nextEntry
                    while (e != null) {
                        val out = File(staging, e.name).canonicalFile
                        // Separator-aware containment: a sibling such as
                        // "<pack>-evil" must not pass a plain prefix check.
                        if (out != staging.canonicalFile && !isInsideDir(staging, out)) {
                            error("Zip entry escapes pack folder: ${e.name}")
                        }
                        if (e.isDirectory) out.mkdirs()
                        else { out.parentFile?.mkdirs(); out.outputStream().use { o -> zip.copyTo(o) } }
                        zip.closeEntry(); e = zip.nextEntry
                    }
                }
            } ?: error("Could not read the picked file.")
            if (!staging.walkTopDown().any { it.isFile }) error("The zip contains no files.")
            return commitStaging(context, staging, uniquePackName(context, base))
        } catch (e: Exception) {
            abandonStaging(context, staging)
            throw e
        }
    }

    /**
     * Delete [pack] inside the packs root (symlink-safe, see [deleteTreeInside]);
     * anything outside the root — or the staging area itself — is refused.
     * The enabled marker is cleared only when the pack really went away.
     */
    fun delete(context: Context, pack: File): Boolean {
        if (pack.name == STAGING_DIR) return false
        val removed = deleteTreeInside(root(context), pack)
        if (removed && enabledPackName(context) == pack.name) setEnabledPack(context, null)
        return removed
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
        val sherpaPresent = remember { VoicePacksStore.sherpaNativeLibPresent(context) && VoicePacksStore.sherpaApiPresent() }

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
            if (sherpaPresent) "Sherpa runtime library found in this build (`com.k2fsa.sherpa.onnx.*` AAR present)."
            else "Blocked: the sherpa runtime is not fully in this build \u2014 it needs `app/libs/sherpa-onnx-2.0.3-static.aar` + `com.k2fsa.sherpa.onnx.OfflineRecognizer` + its bundled native library. Packs can be imported, stored, downloaded and deleted, but not used offline until that AAR is added.",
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
                                "Downloaded \u201c${pack.name}\u201d. Turn it on in On-device packs above to use it offline."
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
