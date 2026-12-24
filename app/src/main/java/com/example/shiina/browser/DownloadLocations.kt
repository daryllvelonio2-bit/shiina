package com.example.shiina.browser

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.FileProvider
import com.example.shiina.files.ShareFileExporter
import kotlinx.coroutines.runBlocking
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

    /** Copies [src] into `Download/Shiina` by delegating to
     *  [ShareFileExporter.exportToDownloads] (`MediaStore.Downloads`,
     *  same `Download/Shiina/` collection the Downloads sheet uses).
     *  The old hand-rolled MediaStore copy returned the raw public [File]
     *  for `src.name`, which is wrong or null under scoped storage when
     *  MediaStore de-duplicates the name (and invisible to other apps);
     *  the delegation returns [File] only when the export really landed
     *  in `Download/Shiina`, otherwise null. Returns null on refusal,
     *  never throws, and never claims success for a file that is not
     *  there. minSdk is 29, so the exporter path always applies.
     *
     *  IMP-118: the Downloads sheet (`BrowserStart.kt` DownloadsContent)
     *  already delegates to the exporter directly and shows a Toast
     *  (`Saved to ${export.savedAs}` / `Could not save ...`); this helper
     *  stays for callers that only need the public [File]. */
    fun copyToPublicDownloads(context: Context, src: File): File? {
        if (!src.isFile) return null
        val export = runCatching {
            runBlocking {
                ShareFileExporter.exportToDownloads(context.applicationContext, src, src.name)
            }
        }.getOrNull() ?: return null
        // Honest result only: the public File exists iff MediaStore really
        // placed it in Download/Shiina (exporter falls back to the
        // app-private downloads dir on MediaStore insert failure, whose
        // savedAs is "files/downloads/<name>" -- not the public file).
        if (!export.savedAs.startsWith("Download/Shiina/")) return null
        return File(publicDownloadDir(context), export.name).takeIf { it.isFile }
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
