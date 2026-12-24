package com.example.shiina.browser

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.FileProvider
import java.io.File

/**
 * Download/upload file locations (P135): where browser downloads land and
 * how they are handed to other apps/files.
 *
 * - Downloads write to the app-private `filesDir/downloads` (the existing
 *   [BrowserStore.downloadsDir]); [downloadDirLabel] describes that on the
 *   downloads sheet, and [publicDownloadDir] resolves the shared
 *   `Download/Shiina` folder used when the user asks to save a copy out.
 * - [openIntent] / [shareIntent] build the same FileProvider intents the
 *   downloads sheet already fires, centralised so the sheet, the files
 *   screen and agent results all hand out files the same way.
 * - Uploads stay gated by WebPortImpl's workspace check; this file only
 *   owns locations and intents, never file picking.
 */
object DownloadLocations {

    /** App-private download directory (created on demand). */
    fun downloadsDir(context: Context): File =
        File(context.applicationContext.filesDir, "downloads").apply { mkdirs() }

    /** Human label for the private download directory. */
    fun downloadDirLabel(context: Context): String =
        "App downloads: ${downloadsDir(context).absolutePath}"

    /**
     * The shared `Download/Shiina` folder (public storage, no permission
     * needed on API 29+ via MediaStore-free paths; on older releases the
     * private dir is the fallback label). Created on demand.
     */
    fun publicDownloadDir(context: Context): File {
        val base = runCatching { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) }
            .getOrNull()
        return if (base != null) File(base, "Shiina").apply { mkdirs() }
        else downloadsDir(context)
    }

    /** Human label for the shared folder. */
    fun publicDownloadDirLabel(context: Context): String =
        "Download/Shiina: ${publicDownloadDir(context).absolutePath}"

    /** Copies [src] into `Download/Shiina`. API 29+ goes through MediaStore
     *  (direct File writes to the public dir fail under scoped storage and
     *  the old code swallowed the failure silently); older releases keep
     *  the direct copy. Returns the public file, or null when refused.
     *
     *  IMP-118: the Downloads sheet no longer calls this directly — it
     *  delegates to ShareFileExporter.exportToDownloads (the same
     *  MediaStore path, plus an honest [com.example.shiina.files.SharedExport]
     *  result) and shows a Toast. This helper stays for callers that only
     *  need the public [File]; it still returns null on refusal, never
     *  throws, and never claims success for a file that is not there. */
    fun copyToPublicDownloads(context: Context, src: File): File? {
        if (!src.isFile) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return runCatching {
                val resolver = context.contentResolver
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, uniqueName(publicDownloadDir(context), src.name))
                    put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "Download/Shiina")
                    put(android.provider.MediaStore.Downloads.MIME_TYPE, mimeFor(src.name))
                    put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return null
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        src.inputStream().use { it.copyTo(out) }
                    } ?: return null
                    values.clear()
                    values.put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    publicDownloadFile(context, src.name)
                } catch (e: Exception) {
                    runCatching { resolver.delete(uri, null, null) }
                    null
                }
            }.getOrNull()
        }
        return runCatching {
            val dest = uniqueFile(publicDownloadDir(context), src.name)
            src.inputStream().use { input -> dest.outputStream().use { output -> input.copyTo(output) } }
            dest
        }.getOrNull()
    }

    private fun mimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "mp4" -> "video/mp4"
        "mp3" -> "audio/mpeg"
        "pdf" -> "application/pdf"
        else -> "application/octet-stream"
    }

    private fun uniqueName(dir: File, name: String): String {
        if (!File(dir, name).exists()) return name
        val stem = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        var n = 1
        while (File(dir, if (ext.isEmpty()) "${stem}_$n" else "${stem}_$n.$ext").exists()) n++
        return if (ext.isEmpty()) "${stem}_$n" else "${stem}_$n.$ext"
    }

    private fun publicDownloadFile(context: Context, name: String): File? {
        val direct = File(publicDownloadDir(context), name)
        return direct.takeIf { it.isFile }
    }

    /** VIEW intent for [file] via the app FileProvider, or null when unshareable. */
    fun openIntent(context: Context, file: File, mime: String?): Intent? {
        if (!file.isFile) return null
        val uri = contentUri(context, file) ?: return null
        val type = mime?.takeIf { it.isNotBlank() }
            ?: context.contentResolver.getType(uri)
            ?: "*/*"
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, type)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** SEND intent for [file] via the app FileProvider, or null when unshareable. */
    fun shareIntent(context: Context, file: File, mime: String?): Intent? {
        if (!file.isFile) return null
        val uri = contentUri(context, file) ?: return null
        return Intent(Intent.ACTION_SEND).apply {
            type = mime?.takeIf { it.isNotBlank() } ?: "*/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun contentUri(context: Context, file: File): Uri? = runCatching {
        FileProvider.getUriForFile(
            context.applicationContext,
            context.packageName + ".fileprovider",
            file,
        )
    }.getOrNull()

    /** True on API 29+ where app writes to public Downloads need no permission. */
    val scopedStorage: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
}
