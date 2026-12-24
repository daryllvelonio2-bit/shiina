package com.example.shiina.voice

import android.content.Context
import android.os.StatFs
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.settings.AppFacts
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.LinkOption

/** One downloadable file of a [PackCatalogEntry] (P152 multi-file packs). */
data class PackFile(val url: String, val fileName: String, val sizeBytes: Long)

/**
 * [sizeBytes] is the pack total (sum of [files]) shown in the catalog so the
 * user sees the download cost before tapping Download; 0 = unknown. Values
 * were HEAD-verified against the pinned Hugging Face revisions below.
 */
data class PackCatalogEntry(val id: String, val title: String, val detail: String, val files: List<PackFile>, val sizeBytes: Long = 0L)

/**
 * Downloadable sherpa-onnx packs (P152). Entries mirror Shiina's bundled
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
                    "model.int8.onnx", 239233841L,
                ),
                PackFile(
                    "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/tokens.txt",
                    "tokens.txt", 315894L,
                ),
            ),
            sizeBytes = 239549735L,
        ),
        PackCatalogEntry(
            "whisper-base-int8", "Whisper base (int8)",
            "sherpa-onnx-whisper-base (encoder + decoder + tokens)",
            listOf(
                PackFile(
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-encoder.int8.onnx",
                    "base-encoder.int8.onnx", 29120534L,
                ),
                PackFile(
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-decoder.int8.onnx",
                    "base-decoder.int8.onnx", 130672026L,
                ),
                PackFile(
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-tokens.txt",
                    "base-tokens.txt", 816730L,
                ),
            ),
            sizeBytes = 160609290L,
        ),
    )
}

/**
 * On-device voice packs (P152). Real scan only: a pack is a real directory
 * under `filesDir/voice-packs/`. Enabling is honest — it requires the sherpa
 * native runtime library present in this build AND the
 * `com.k2fsa.sherpa.onnx.*` API classes resolvable at runtime AND non-empty
 * model files in the pack directory; otherwise the row says exactly what is
 * missing. Nothing here claims a downloaded pack works offline.
 *
 * Offline recognition (P152): the sherpa-onnx 2.0.3 static AAR is bundled
 * (`app/libs/sherpa-onnx-2.0.3-static.aar`, arm64-v8a only — other ABIs
 * honestly report "not available"), and [SherpaOfflineStt] loads an enabled
 * pack (SenseVoice or Whisper shape) through `com.k2fsa.sherpa.onnx.*`.
 * Enabling additionally requires the pack to match a loadable shape
 * ([SherpaOfflineStt.detectShape]).
 *
 * Downloading never writes into the live pack directory: files stage under
 * `.staging/` and commit by rename only once the whole pack landed, so a
 * failed or killed transfer cannot leave a half-written pack that [scan] would
 * present as installed (Shiina `VoicePackStore` staging discipline, simplified:
 * no versioned catalog/sizes in Shiina). Deletes are confined to the packs
 * root and never follow symlinks out of it. M21 removed the import-from-file
 * and copy-URL entry points: downloading is the only way a pack arrives.
 */
object VoicePacksStore {
    const val DIR_NAME = "voice-packs"

    /** Staging area for download; never a pack itself, excluded from [scan]. */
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

    /**
     * Staging directory for one download ([tag] sanitised). IMP-091 resume:
     * an existing directory is kept (with its `.part` partials) so a retry
     * after Cancel/failure resumes instead of restarting from zero; a fresh
     * pack name simply has nothing there yet.
     */
    private fun stagingDir(context: Context, tag: String): File {
        val dir = File(File(root(context), STAGING_DIR), safeChildName(tag, "download"))
        dir.mkdirs()
        return dir
    }

    /** Drop a staging tree; called when a pack is replaced/committed or a download is invalid. */
    private fun abandonStaging(context: Context, staging: File) {
        runCatching { deleteTreeInside(root(context), staging) }
        runCatching { staging.parentFile?.delete() } // only succeeds when now empty
    }

    /** Downloaded bytes per catalog file, for live progress + the resume label. */
    internal fun stagedBytes(context: Context, entry: PackCatalogEntry): Long {
        val dir = File(File(root(context), STAGING_DIR), safeChildName("download-${entry.id}", "download"))
        return entry.files.sumOf { file ->
            val done = File(dir, safeChildName(file.fileName, "model.bin"))
            val part = File(dir, safeChildName(file.fileName, "model.bin") + ".part")
            maxOf(if (done.isFile) done.length() else 0L, if (part.isFile) part.length() else 0L)
        }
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

    /**
     * Download [entry] into its pack dir, streaming to staging first; returns
     * the pack. IMP-091: [onProgress] streams (bytesSoFar, totalBytes) for the
     * live MB/% line; each file writes to `<name>.part` and is renamed into
     * place only when complete, so Cancel/failure keeps the `.part` for a
     * Range-resumed retry (HTTP 206 appends; a 200 restarts that file, a 416
     * means the `.part` is already complete). Failures still never touch a
     * previously downloaded pack of the same id and never leave a
     * half-written pack in [scan] — only the resumable staging tree remains.
     * Cancellation is cooperative between chunks (plus [ensureActive] at
     * file boundaries) and rethrows as [CancellationException] so callers
     * can tell Cancel apart from failure.
     */
    suspend fun downloadPack(
        context: Context,
        entry: PackCatalogEntry,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): File {
        val staging = stagingDir(context, "download-${entry.id}")
        val knownTotal = entry.sizeBytes.takeIf { it > 0L }
            ?: entry.files.sumOf { it.sizeBytes }.takeIf { it > 0L }
            ?: 0L
        // Bytes of files fully landed in this run; per-file progress adds the
        // current file's streamed/resumed offset on top. (The UI seeds its
        // bar from stagedBytes() so a resume opens at the kept .part size.)
        var completedBytes = 0L
        for (file in entry.files) {
            currentCoroutineContext().ensureActive()
            val name = safeChildName(file.fileName, "model.bin")
            val target = File(staging, name)
            val part = File(staging, "$name.part")
            // Already landed in an earlier attempt: count it and move on.
            if (target.isFile && target.length() > 0L && (file.sizeBytes <= 0L || target.length() == file.sizeBytes)) {
                completedBytes += target.length()
                continue
            }
            var resumeFrom = if (part.isFile) part.length() else 0L
            // A .part longer than the known file can only be corrupt (wrong
            // revision): discard it rather than Range-requesting past EOF.
            if (file.sizeBytes > 0L && resumeFrom > file.sizeBytes) {
                runCatching { part.delete() }
                resumeFrom = 0L
            }
            val http = (URL(file.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000; readTimeout = 60000; instanceFollowRedirects = true
                if (resumeFrom > 0L) setRequestProperty("Range", "bytes=$resumeFrom-")
            }
            try {
                val code = http.responseCode
                if (code == 416 && resumeFrom > 0L && file.sizeBytes > 0L && resumeFrom == file.sizeBytes) {
                    // Range already satisfied: the .part is the whole file.
                    if (!part.renameTo(target)) error("Could not finish ${file.fileName}.")
                    completedBytes += resumeFrom
                    onProgress(completedBytes, knownTotal)
                    continue
                }
                if (code !in 200..299) error("Download failed (HTTP $code) for ${file.fileName}.")
                val append = resumeFrom > 0L && code == 206
                // Remaining bytes of this file (206: Content-Length/Range
                // remainder; 200 restart: full length) for the free-space check.
                val remaining = http.contentLengthLong.takeIf { it > 0L } ?: 0L
                if (remaining > 0L) {
                    val free = runCatching { StatFs(root(context).path).availableBytes }.getOrDefault(-1L)
                    if (free >= 0L && remaining > free) error("Not enough free space for this pack ($remaining bytes needed for ${file.fileName}).")
                }
                var fileBytes = if (append) resumeFrom else 0L
                // Progress = bytes of files already finished in this run +
                // this file's offset (resumed bytes included on a 206 append;
                // a 200 restart recounts from 0 for this file). Files not yet
                // started contribute nothing until streamed.
                val beforeFile = completedBytes
                var cancelled = false
                http.inputStream.use { input ->
                    FileOutputStream(part, append).use { out ->
                        val buf = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            fileBytes += n
                            onProgress(beforeFile + fileBytes, knownTotal)
                            if (!currentCoroutineContext().isActive) { cancelled = true; break }
                        }
                        out.flush()
                    }
                }
                if (cancelled) throw CancellationException("cancelled")
                if (!part.isFile || part.length() == 0L) error("Downloaded file ${file.fileName} is empty.")
                if (file.sizeBytes > 0L && part.length() != file.sizeBytes) {
                    error("Downloaded file ${file.fileName} is incomplete (${part.length()} of ${file.sizeBytes} bytes).")
                }
                if (!part.renameTo(target)) error("Could not finish ${file.fileName}.")
                completedBytes += fileBytes
            } finally {
                http.disconnect()
            }
        }
        return commitStaging(context, staging, entry.id)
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

/**
 * On-device voice packs (P152; named screen for `Feature.VOICE_PACKS` /
 * Speech input's pack sheet — the former one-line [VoicePacksScreen] wrapper
 * around this body is gone, callers mount this directly).
 */
@Composable
fun VoicePacksRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableStateOf(0) }
    var notice by remember { mutableStateOf<String?>(null) }
    // Whose download is running (catalog id), so the row reads "Downloading…"
    // without overloading [notice] (which also carries enable/delete results).
    var downloadingId by remember { mutableStateOf<String?>(null) }
    // IMP-091: the running download's Job (Cancel cancels it), its live
    // (downloaded, total) progress, and the pack awaiting Delete confirmation.
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var downloadProgress by remember { mutableStateOf<Pair<Long, Long>>(0L to 0L) }
    var pendingDelete by remember { mutableStateOf<File?>(null) }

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
                    // Same empty-state job as the blocked sherpa note below, so it
                    // only says what that note doesn't: no packs, where they'd land.
                    "No voice packs on this phone yet. Download one below and it will appear here.\n" +
                        "Packs live in files/voice-packs.",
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
                        onClick = { pendingDelete = pack },
                    )
                }
            }
        }

        Text(
            // The one place that names what offline use needs; the per-pack rows
            // above already list their own missing pieces (see `availability`).
            if (sherpaPresent) "Sherpa runtime library found in this build (`com.k2fsa.sherpa.onnx.*` AAR present)."
            else "Blocked: the sherpa runtime is not fully in this build \u2014 it needs `app/libs/sherpa-onnx-2.0.3-static.aar` + `com.k2fsa.sherpa.onnx.OfflineRecognizer` + its bundled native library. Packs can be stored, downloaded and deleted, but not used offline until that AAR is added. A pack can only be turned on when this build carries the sherpa runtime and the pack folder really contains model files.",
            style = ShiinaType.Caption,
            color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        GroupLabel("Download packs")
        GroupCard {
            VoicePackCatalog.ENTRIES.forEachIndexed { index, entry ->
                val downloading = downloadingId == entry.id
                val sizeLabel = entry.sizeBytes.takeIf { it > 0L }?.let { AppFacts.formatBytes(it) }
                val subtitle = if (sizeLabel == null) entry.detail else "${entry.detail} · $sizeLabel"
                ListRow(title = entry.title, subtitle = subtitle, first = index == 0, showIcon = false,
                    value = if (downloading) "Downloading\u2026" else "Download", chevron = false,
                    enabled = downloadingId == null || downloading,
                    onClick = {
                        if (downloading) return@ListRow
                        if (downloadingId != null) {
                            notice = "A pack is already downloading. Wait for it to finish."
                            return@ListRow
                        }
                        // Resume label: a kept .part from Cancel/failure makes
                        // this tap a resume, not a restart. Read straight off
                        // disk (no remember — this is an event lambda, not a
                        // composable call site).
                        val resumed = VoicePacksStore.stagedBytes(context, entry)
                        downloadingId = entry.id
                        downloadProgress = resumed to entry.sizeBytes
                        notice = if (resumed > 0L) "Resuming ${entry.title}\u2026" else "Downloading ${entry.title}\u2026"
                        downloadJob = scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    VoicePacksStore.downloadPack(context, entry) { done, total ->
                                        downloadProgress = done to total
                                    }
                                }
                            }.fold(
                                onSuccess = { pack ->
                                    notice = "Downloaded \u201c${pack.name}\u201d. Turn it on in On-device packs above to use it offline."
                                },
                                onFailure = { e ->
                                    notice = if (e is CancellationException) {
                                        "Download cancelled. Tap Download again to resume."
                                    } else {
                                        "Download failed: ${e.message ?: e.javaClass.simpleName}. Tap Download again to resume."
                                    }
                                },
                            )
                            downloadingId = null
                            downloadJob = null
                            tick++
                        }
                    })
                if (downloading) {
                    val (doneBytes, totalBytes) = downloadProgress
                    if (totalBytes > 0L) {
                        val pct = (doneBytes * 100L / totalBytes).coerceIn(0L, 100L)
                        LinearProgressIndicator(
                            progress = { (doneBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        )
                        Text(
                            "Downloading ${AppFacts.formatBytes(doneBytes)} of ${AppFacts.formatBytes(totalBytes)} ($pct%)",
                            style = ShiinaType.Caption, color = c.ink3,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                    } else {
                        Text(
                            if (doneBytes > 0L) "Downloading ${AppFacts.formatBytes(doneBytes)}\u2026" else "Downloading\u2026",
                            style = ShiinaType.Caption, color = c.ink3,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                    }
                    ListRow(
                        title = "Cancel download",
                        subtitle = entry.title,
                        first = false,
                        showIcon = false,
                        danger = true,
                        chevron = false,
                        onClick = { downloadJob?.cancel() },
                    )
                }
            }
        }
        // M21: the import-from-file entry point (SAF picker) and its copy-URL
        // counterpart are gone, exactly like upstream — the download list above
        // is the only way a pack arrives. Nothing else referenced either entry.
    }

    pendingDelete?.let { pack ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete \u201c${pack.name}\u201d?", style = ShiinaType.Title, color = c.ink) },
            text = {
                Text(
                    "Delete files/voice-packs/${pack.name} and everything in it? This cannot be undone. Download it again any time from Download packs above.",
                    style = ShiinaType.Body, color = c.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    scope.launch {
                        val removed = withContext(Dispatchers.IO) { VoicePacksStore.delete(context, pack) }
                        notice = if (removed) "Deleted \u201c${pack.name}\u201d." else "Could not delete \u201c${pack.name}\u201d."
                        tick++
                    }
                }) { Text("Delete", color = c.bad) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel", color = c.ink) }
            },
            containerColor = c.surface,
        )
    }
}
