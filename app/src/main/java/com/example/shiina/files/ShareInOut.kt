package com.example.shiina.files

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.example.shiina.core.cap.sandbox.ShareRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

// ---------------------------------------------------------------------------
// P142 — media export / share.
//
// One honest result type for every export path: where the bytes really
// landed (savedAs + a real content/file URI + byte count + sha256). The
// FileProvider already exists in the manifest
// (authority "${applicationId}.fileprovider", roots incl. files-path "."),
// so ACTION_SEND can be offered with a grantable content URI.
// ---------------------------------------------------------------------------

/** Where an exported file really is. [savedAs] is the human path core expects ("Download/Shiina/<name>"). */
data class SharedExport(
    val name: String,
    val savedAs: String,
    val uri: Uri,
    val size: Long,
    val sha256: String,
)

object ShareFileExporter {

    /** Shiina's ShareRules cap for a single exported file (100 MiB). */
    const val MAX_FILE_BYTES = ShareRules.MAX_BYTES

    private const val DOWNLOADS_SUBDIR = "Shiina"

    fun fileProviderAuthority(context: Context): String = "${context.packageName}.fileprovider"

    /** True only when the manifest's FileProvider really resolves on this build. */
    fun fileProviderAvailable(context: Context): Boolean =
        runCatching { context.packageManager.resolveContentProvider(fileProviderAuthority(context), 0) }
            .getOrNull() != null

    fun mimeOf(name: String): String? =
        name.substringAfterLast('.', "").lowercase().takeIf { it.isNotEmpty() }
            ?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }

    fun isImage(name: String): Boolean = mimeOf(name)?.startsWith("image/") == true

    /**
     * Copies [file] into the device's Downloads/Shiina collection
     * (MediaStore.Downloads with RELATIVE_PATH, no storage permission on
     * API 29+; minSdk is 29). On any MediaStore failure the file falls back
     * to the app-private downloads dir and said so in [SharedExport.savedAs].
     */
    suspend fun exportToDownloads(context: Context, file: File, requestedName: String): SharedExport =
        withContext(Dispatchers.IO) {
            val name = ShareRules.fitName(requestedName)
            if (!ShareRules.plainName(name)) {
                throw IOException("name: must be a plain file name")
            }
            val size = file.length()
            if (size > MAX_FILE_BYTES) {
                throw IOException("$name is ${size shr 20} MB; at most ${MAX_FILE_BYTES shr 20} MB can be exported.")
            }
            file.inputStream().use { input -> copyToDownloads(context.applicationContext, input, name, size) }
        }

    /** Image variant: lands in the gallery collection (MediaStore.Images), same honest fallback. */
    suspend fun exportToGallery(context: Context, file: File, requestedName: String): SharedExport =
        withContext(Dispatchers.IO) {
            val name = ShareRules.fitName(requestedName)
            if (!ShareRules.plainName(name)) throw IOException("name: must be a plain file name")
            if (!isImage(name)) throw IOException("$name is not an image; use exportToDownloads.")
            val size = file.length()
            if (size > MAX_FILE_BYTES) throw IOException("$name is ${size shr 20} MB; at most ${MAX_FILE_BYTES shr 20} MB can be exported.")
            file.inputStream().use { input -> copyToGallery(context.applicationContext, input, name, size) }
        }

    /**
     * Core-facing export entry: image files land in the gallery collection,
     * everything else in Downloads/Shiina. Thin dispatcher over the two
     * honest paths above so core callers get one entry point.
     */
    suspend fun export(file: File, context: Context, requestedName: String): SharedExport {
        val name = ShareRules.fitName(requestedName)
        return if (isImage(name)) exportToGallery(context, file, name) else exportToDownloads(context, file, name)
    }

    private suspend fun copyToDownloads(context: Context, input: InputStream, name: String, expectedSize: Long): SharedExport {
        val resolver = context.contentResolver
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOADS_SUBDIR/"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
            mimeOf(name)?.let { put(MediaStore.Downloads.MIME_TYPE, it) }
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } catch (e: Exception) {
            null
        }
        if (uri == null) return copyToAppDownloads(context, input, name, expectedSize)
        return try {
            val (size, digest) = pump(input, resolver.openOutputStream(uri)
                ?: throw IOException("MediaStore gave no output stream for $name"))
            currentCoroutineContext().ensureActive()
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            val actual = displayName(context, uri) ?: name
            SharedExport(actual, "Download/$DOWNLOADS_SUBDIR/$actual", uri, size, digest)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    private suspend fun copyToGallery(context: Context, input: InputStream, name: String, expectedSize: Long): SharedExport {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$DOWNLOADS_SUBDIR")
            mimeOf(name)?.let { put(MediaStore.Images.Media.MIME_TYPE, it) }
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        } catch (e: Exception) {
            null
        }
        if (uri == null) return copyToAppDownloads(context, input, name, expectedSize)
        return try {
            val (size, digest) = pump(input, resolver.openOutputStream(uri)
                ?: throw IOException("MediaStore gave no output stream for $name"))
            currentCoroutineContext().ensureActive()
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            val actual = displayName(context, uri) ?: name
            SharedExport(actual, "Pictures/$DOWNLOADS_SUBDIR/$actual", uri, size, digest)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    /** Honest fallback: app-private filesDir/downloads (real file; caller shares via FileProvider). */
    private fun copyToAppDownloads(context: Context, input: InputStream, name: String, expectedSize: Long): SharedExport {
        val dir = SandboxWorkspaceDirs.downloadsDir(context).apply { mkdirs() }
        val dest = uniqueFile(dir, name)
        val (size, digest) = dest.outputStream().use { out -> pump(input, out) }
        val uri = FileProvider.getUriForFile(context, fileProviderAuthority(context), dest)
        return SharedExport(dest.name, "files/downloads/${dest.name}", uri, size, digest)
    }

    private fun pump(input: InputStream, out: java.io.OutputStream): Pair<Long, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        val buf = ByteArray(64 * 1024)
        out.use {
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                size += n
                if (size > MAX_FILE_BYTES) throw IOException("file grew past ${MAX_FILE_BYTES shr 20} MB while exporting")
                it.write(buf, 0, n)
                digest.update(buf, 0, n)
            }
        }
        return size to digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** "name.ext" -> "name (2).ext" ... first free name in [dir]. */
    fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        var n = 1
        while (candidate.exists()) {
            candidate = File(dir, numbered(name, ++n))
        }
        return candidate
    }

    private fun numbered(name: String, n: Int): String {
        val dot = name.lastIndexOf('.')
        return if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)"
    }

    private fun displayName(context: Context, uri: Uri): String? =
        runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()

    /**
     * A real ACTION_SEND chooser intent for [file] via the manifest
     * FileProvider, or null when the provider does not resolve on this
     * build (then the UI omits share instead of sending a file:// URI,
     * which modern Android rejects).
     */
    fun shareIntent(context: Context, file: File): Intent? {
        if (!fileProviderAvailable(context)) return null
        val uri = runCatching { FileProvider.getUriForFile(context, fileProviderAuthority(context), file) }
            .getOrNull() ?: return null
        val mime = mimeOf(file.name) ?: "*/*"
        return Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /**
     * Multi-file variant for the Files selection Share (#18/IMP-088): one
     * ACTION_SEND_MULTIPLE chooser carrying every file's content URI.
     * Type is the shared MIME when all files agree, else any-type; files the
     * provider cannot grant are dropped, and null is returned when none
     * remain (caller states sharing is unavailable instead).
     */
    fun shareMultipleIntent(context: Context, files: List<File>): Intent? {
        if (!fileProviderAvailable(context) || files.isEmpty()) return null
        val uris = files.mapNotNull { f ->
            runCatching { FileProvider.getUriForFile(context, fileProviderAuthority(context), f) }.getOrNull()
        }
        if (uris.isEmpty()) return null
        val mimes = files.map { mimeOf(it.name) }.distinct()
        val sharedMime: String = mimes.singleOrNull() ?: "*/*"
        return Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = sharedMime
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun openIntent(context: Context, file: File): Intent? {
        if (!fileProviderAvailable(context)) return null
        val uri = runCatching { FileProvider.getUriForFile(context, fileProviderAuthority(context), file) }
            .getOrNull() ?: return null
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeOf(file.name) ?: "*/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}

// ---------------------------------------------------------------------------
// P141 — incoming shares (WIRED: manifest SEND/SEND_MULTIPLE filters on
// MainActivity + ShiinaApp consumes PendingIntents via ShareInHandler).
//
// Caps: at most 9 files kept (the rest are reported as skipped, IMP-085)
// and 200 MiB total for the kept subset, enforced while copying; an
// oversize kept subset is refused honestly (the partial copy is
// deleted). Files land in filesDir/shared/<timestamp>/ with their real
// display names, ready to be attached to a draft by the host.
// ---------------------------------------------------------------------------

sealed interface ShareInResult {
    /**
     * Copied share. [skipped] is how many files past [ShareInHandler.MAX_FILES]
     * were left behind (IMP-085); the caller must tell the user, never drop
     * them silently. [totalBytes] is the kept subset's total, capped at
     * [ShareInHandler.MAX_TOTAL_BYTES] while copying.
     */
    data class Ok(val files: List<File>, val totalBytes: Long, val skipped: Int = 0) : ShareInResult
    data class Refused(val reason: String) : ShareInResult
    data object NotAShare : ShareInResult
}

object ShareInHandler {
    const val MAX_FILES = 9
    /** 200 MiB total per batch. */
    const val MAX_TOTAL_BYTES = 200L shl 20

    /**
     * Parses ACTION_SEND / ACTION_SEND_MULTIPLE. Call from the host's
     * onCreate/onNewIntent with the arriving intent; returns [NotAShare]
     * for anything else. Pure parse (no IO) — see [copyShared] for the copy.
     */
    fun urisOf(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        return when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(streamUri(intent))
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtraCompat<Uri>(Intent.EXTRA_STREAM)
                .orEmpty()
            else -> emptyList()
        }
    }

    private fun streamUri(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        }

    /** The EXTRA_TEXT fallback the sender may have used for a link/text instead of a stream. */
    fun sharedText(intent: Intent?): String? =
        intent?.getStringExtra(Intent.EXTRA_TEXT)?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Copies shared URIs into filesDir/shared/<ts>/ with real names.
     * Refuses (deleting the partial copy) past [MAX_FILES] / [MAX_TOTAL_BYTES],
     * and refuses unreadable sources by name.
     */
    suspend fun copyShared(context: Context, intent: Intent?, nowMs: Long = System.currentTimeMillis()): ShareInResult =
        withContext(Dispatchers.IO) {
            val allUris = urisOf(intent)
            if (allUris.isEmpty()) return@withContext ShareInResult.NotAShare
            // IMP-085: keep the first MAX_FILES and report the rest as skipped
            // instead of refusing the whole share (or, as before, dropping
            // them silently downstream). The byte cap below then applies to
            // this kept subset only.
            val skipped = (allUris.size - MAX_FILES).coerceAtLeast(0)
            val uris = allUris.take(MAX_FILES)
            val app = context.applicationContext
            val dir = File(SandboxWorkspaceDirs.sharedDir(app), nowMs.toString()).apply { mkdirs() }
            val copied = mutableListOf<File>()
            var total = 0L
            try {
                for (uri in uris) {
                    val resolver = app.contentResolver
                    val display = displayNameOf(resolver, uri) ?: uri.lastPathSegment?.substringAfterLast('/')
                    if (display.isNullOrBlank() || !ShareRules.plainName(display)) {
                        dir.deleteRecursively()
                        return@withContext ShareInResult.Refused("One shared file has no usable name, so nothing was added.")
                    }
                    val dest = ShareFileExporter.uniqueFile(dir, ShareRules.fitName(display))
                    val size = resolver.openInputStream(uri)?.use { input ->
                        var written = 0L
                        dest.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                written += n
                                if (total + written > MAX_TOTAL_BYTES) {
                                    throw IOException("too_large")
                                }
                                out.write(buf, 0, n)
                            }
                        }
                        written
                    } ?: run {
                        dir.deleteRecursively()
                        return@withContext ShareInResult.Refused("“$display” could not be opened, so nothing was added.")
                    }
                    total += size
                    if (total > MAX_TOTAL_BYTES) {
                        dir.deleteRecursively()
                        return@withContext ShareInResult.Refused(
                            "That share is over ${MAX_TOTAL_BYTES shr 20} MiB in total; nothing was added.")
                    }
                    copied += dest
                }
            } catch (e: IOException) {
                if (e.message == "too_large") {
                    dir.deleteRecursively()
                    return@withContext ShareInResult.Refused(
                        "That share is over ${MAX_TOTAL_BYTES shr 20} MiB in total; nothing was added.")
                }
                dir.deleteRecursively()
                return@withContext ShareInResult.Refused("A shared file could not be read (${e::class.simpleName ?: "error"}); nothing was added.")
            }
            ShareInResult.Ok(copied, total, skipped)
        }

    private fun displayNameOf(resolver: android.content.ContentResolver, uri: Uri): String? {
        var name: String? = null
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val at = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (at >= 0 && !c.isNull(at)) name = c.getString(at)
                }
            }
        }
        return name?.trim()?.takeIf { it.isNotEmpty() }
    }
}

@Suppress("UNCHECKED_CAST")
private fun <T : android.os.Parcelable> Intent.getParcelableArrayListExtraCompat(name: String): ArrayList<T>? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        @Suppress("UNCHECKED_CAST") return getParcelableArrayListExtra(name, Uri::class.java as Class<T>)
    }
    @Suppress("DEPRECATION") return getParcelableArrayListExtra<T>(name)
}
