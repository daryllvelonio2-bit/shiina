package com.example.shiina.exporting

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

/**
 * P223/P224 — in-package share/copy helpers.
 *
 * File sharing goes through the manifest FileProvider that already exists
 * (authority `"${applicationId}.fileprovider"`, roots incl. files/cache
 * paths in `res/xml/file_paths.xml`); temp export files are written under
 * `cacheDir/exports` so they stay inside those roots. When the provider
 * does not resolve on a build, [shareFileIntent] returns null and callers
 * omit the Share action instead of sending a `file://` URI.
 */
object ExportShare {

    fun fileProviderAuthority(context: Context): String = "${context.packageName}.fileprovider"

    fun mimeOf(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "md" -> "text/markdown"
        "txt" -> "text/plain"
        "json" -> "application/json"
        "html", "htm" -> "text/html"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "pdf" -> "application/pdf"
        "zip" -> "application/zip"
        else -> "*/*"
    }

    /** Real ACTION_SEND intent for [file] via FileProvider, or null when the provider does not resolve. */
    fun shareFileIntent(context: Context, file: File): Intent? {
        val authority = fileProviderAuthority(context)
        val resolvable = runCatching {
            context.packageManager.resolveContentProvider(authority, 0) != null
        }.getOrDefault(false)
        if (!resolvable) return null
        val uri = runCatching { FileProvider.getUriForFile(context, authority, file) }.getOrNull()
            ?: return null
        return Intent(Intent.ACTION_SEND).apply {
            type = mimeOf(file.name)
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** ACTION_SEND `text/plain` intent carrying [text] itself (no file needed). */
    fun shareTextIntent(text: String, subject: String? = null): Intent =
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            if (subject != null) putExtra(Intent.EXTRA_SUBJECT, subject)
        }

    /** Real clipboard copy via [ClipboardManager]; false when the service is unavailable. */
    fun copyToClipboard(context: Context, label: String, text: String): Boolean {
        val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false
        manager.setPrimaryClip(ClipData.newPlainText(label, text))
        return true
    }

    /** Writes [bytes] to `cacheDir/exports/<fileName>` (a FileProvider root) and returns the real file. */
    fun writeTempExport(context: Context, fileName: String, bytes: ByteArray): File {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        return File(dir, fileName).apply { writeBytes(bytes) }
    }

    /** IMP-128: deletes export temp files under `cacheDir/exports` older than
     *  [maxAgeMs] (default 1 day) — shared files from earlier sheets must not
     *  accumulate forever. Pure file sweep; returns how many files were removed. */
    fun pruneStaleExports(cacheDir: File, maxAgeMs: Long = 24L * 60L * 60L * 1000L, nowMs: Long = System.currentTimeMillis()): Int {
        val dir = File(cacheDir, "exports")
        val files = dir.listFiles()?.filter { it.isFile } ?: return 0
        var removed = 0
        for (f in files) {
            if (nowMs - f.lastModified() > maxAgeMs && runCatching { f.delete() }.getOrDefault(false)) removed++
        }
        return removed
    }
}
