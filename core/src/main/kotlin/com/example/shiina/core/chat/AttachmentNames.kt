package com.example.shiina.core.chat

import com.example.shiina.core.agent.AttachmentLines

/**
 * Pure rules for the attachments the composer really picked: the picker hands
 * over what the content resolver reported (display name, byte size, mime type)
 * and everything here either reformats that value or states the app's own
 * limit. No name, size or type is ever invented — a missing value stays
 * missing, and the UI hides it instead of making one up.
 *
 * Shiina caps one message at nine files (P68 "ChatAttachments / AttachTray — up
 * to 9 files"), so [MAX_ATTACHMENTS] is that same number, and the picker asks
 * the system for at most that many.
 */
object AttachmentNames {
    /** One message carries at most this many picked files. */
    const val MAX_ATTACHMENTS = 9

    const val KIND_IMAGE = "image"
    const val KIND_VIDEO = "video"
    const val KIND_AUDIO = "audio"
    const val KIND_TEXT = "text"
    const val KIND_FILE = "file"

    /** What the picker stores when the provider reports no type and the name has no known extension. */
    const val UNKNOWN_MIME = "application/octet-stream"

    /** Application-level types that really are text, next to the whole `text` family. */
    private val TEXT_APPLICATION_TYPES = setOf(
        "application/json", "application/xml", "application/xhtml+xml",
        "application/javascript", "application/sql",
    )

    /** Extension -> type, only for names whose extension the picker cannot look up any other way. */
    private val BY_EXTENSION = mapOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png",
        "gif" to "image/gif", "webp" to "image/webp", "heic" to "image/heic", "bmp" to "image/bmp",
        "mp4" to "video/mp4", "mov" to "video/quicktime", "mkv" to "video/x-matroska",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "wav" to "audio/wav", "ogg" to "audio/ogg",
        "txt" to "text/plain", "md" to "text/markdown", "csv" to "text/csv", "log" to "text/plain",
        "pdf" to "application/pdf", "json" to "application/json", "zip" to "application/zip",
    )

    /**
     * The family a real mime type names: image / video / audio / text / file.
     * A missing or unknown type is [KIND_FILE], which is what it honestly is
     * ("a file we cannot place"), never a guess at "image".
     */
    fun kindOf(mime: String?): String {
        val type = mime?.trim()?.lowercase().orEmpty()
        if (type.isEmpty()) return KIND_FILE
        return when (type.substringBefore('/')) {
            KIND_IMAGE -> KIND_IMAGE
            KIND_VIDEO -> KIND_VIDEO
            KIND_AUDIO -> KIND_AUDIO
            KIND_TEXT -> KIND_TEXT
            else -> if (type in TEXT_APPLICATION_TYPES) KIND_TEXT else KIND_FILE
        }
    }

    fun isImage(mime: String?): Boolean = kindOf(mime) == KIND_IMAGE

    fun isText(mime: String?): Boolean = kindOf(mime) == KIND_TEXT

    /**
     * The last segment of a URI, when it can be a file name at all. MediaStore
     * style ids (".../media/1234") and empty tails return null so the caller
     * can say "no name was reported" instead of showing a number as a name.
     */
    fun nameFromUri(value: String?): String? {
        val raw = value?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val path = raw.substringBefore('?').substringBefore('#').trimEnd('/')
        val last = path.substringAfterLast('/')
        if (last.isBlank()) return null
        val looksLikeName = last.contains('.') || last.any { !it.isDigit() }
        return last.takeIf { looksLikeName }
    }

    /** Type from a real file name's extension; null when the name has none we know. */
    fun mimeFromName(name: String?): String? {
        val trimmed = name?.trim().orEmpty()
        val ext = trimmed.substringAfterLast('.', missingDelimiterValue = "").lowercase()
        if (ext.isEmpty() || ext == trimmed.lowercase()) return null
        return BY_EXTENSION[ext]
    }

    /**
     * The chip's second line, e.g. "2 KB · image/jpeg". Only what is really
     * known is written: no size reported -> no size; no useful type -> no type.
     * Empty when the provider reported nothing at all.
     */
    fun detailLabel(sizeBytes: Long?, mime: String?): String {
        val size = sizeBytes?.takeIf { it >= 0 }?.let { AttachmentLines.sizeLabel(it) }
        val type = mime?.trim()?.takeIf { it.isNotEmpty() && it != UNKNOWN_MIME }
        return listOfNotNull(size, type).joinToString(" · ")
    }

    /** How many more files the composer can take beside [attached] already picked ones. */
    fun remaining(attached: Int): Int = (MAX_ATTACHMENTS - attached).coerceAtLeast(0)

    /** The honest line when a pick returned more than still fit; null when nothing was dropped. */
    fun overflowNote(added: Int, skipped: Int): String? {
        if (skipped <= 0) return null
        return "Only $MAX_ATTACHMENTS files fit in one message — added $added, skipped $skipped."
    }
}
