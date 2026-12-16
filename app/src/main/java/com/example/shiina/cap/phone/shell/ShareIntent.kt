package com.example.shiina.cap.phone.shell

import android.content.ClipData
import android.content.Intent
import android.net.Uri

/** Text sharing: Android's ACTION_SEND, type text/plain, text in EXTRA_TEXT, handed to exactly one package. */
object ShareIntent {
    const val TYPE = "text/plain"

    fun of(packageName: String, text: String): Intent = Intent(Intent.ACTION_SEND).setType(TYPE).putExtra(Intent.EXTRA_TEXT, text)
        .setPackage(packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** File sharing: ACTION_SEND + EXTRA_STREAM, handed to exactly one package; the content URI is readable by the recipient. */
    fun ofFile(packageName: String, uri: Uri, mime: String, text: String?): Intent = Intent(Intent.ACTION_SEND)
        .setType(mime)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .setPackage(packageName)
        .apply {
            if (!text.isNullOrBlank()) putExtra(Intent.EXTRA_TEXT, text)
            setClipData(ClipData.newRawUri(null, uri))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

    /**
     * `am start` arguments for when the system API is unusable (not shell-interpreted; the text passes as one verbatim argument). [component] is the short name of the package's sole share-receiving activity when there is exactly one,
     * named directly; with several, only the package is constrained and the system asks which to use.
     */
    fun amArgs(displayId: Int, packageName: String, text: String, component: String?): List<String> =
        listOf("am", "start", "--display", "$displayId", "-a", Intent.ACTION_SEND, "-t", TYPE, "--es", Intent.EXTRA_TEXT, text) +
            (component?.let { listOf("-n", it) } ?: listOf("-p", packageName))

    /** `am start` arguments for file sharing: EXTRA_STREAM via `--eu`, granting the recipient read access to that content URI. */
    fun amArgsFile(displayId: Int, packageName: String, uri: Uri, mime: String, text: String?, component: String?): List<String> =
        listOf("am", "start", "--display", "$displayId", "-a", Intent.ACTION_SEND, "-t", mime,
            "--eu", Intent.EXTRA_STREAM, uri.toString(), "--grant-read-uri-permission") +
            (text?.takeIf { it.isNotBlank() }?.let { listOf("--es", Intent.EXTRA_TEXT, it) } ?: emptyList()) +
            (component?.let { listOf("-n", it) } ?: listOf("-p", packageName))
}
