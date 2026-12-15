package com.example.shiina.exporting

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** One produced export file, as recorded in `manifest.json`. */
data class ExportFileEntry(
    val name: String,
    val formatId: String,
    val sizeBytes: Long,
    val sha256: String,
)

/** Package manifest: counts, formats, per-file hashes and hashed message ids. */
data class ExportManifest(
    val generatedAtEpochMs: Long,
    val messageCount: Int,
    val messageIds: List<String>,
    val formats: List<String>,
    val files: List<ExportFileEntry>,
    val options: ExportOptions,
) {
    fun toJson(): String {
        val filesArr = JSONArray()
        files.forEach { f ->
            filesArr.put(
                JSONObject()
                    .put("name", f.name)
                    .put("format", f.formatId)
                    .put("sizeBytes", f.sizeBytes)
                    .put("sha256", f.sha256)
            )
        }
        val opts = JSONObject()
            .put("includeToolSteps", options.includeToolSteps)
            .put("includeAttachments", options.includeAttachments)
            .put("includeScreenshots", options.includeScreenshots)
            .put("includeTimes", options.includeTimes)
            .put("includeModels", options.includeModels)
            .put("hidePii", options.hidePii)
        return JSONObject()
            .put("app", "Shiina")
            .put("generatedAtEpochMs", generatedAtEpochMs)
            .put("messageCount", messageCount)
            .put("messageIds", JSONArray(messageIds))
            .put("formats", JSONArray(formats))
            .put("files", filesArr)
            .put("options", opts)
            .toString(2)
    }
}

fun buildExportManifest(
    messages: List<ExportMessage>,
    options: ExportOptions,
    files: List<ExportFileEntry>,
    generatedAtEpochMs: Long = System.currentTimeMillis(),
): ExportManifest = ExportManifest(
    generatedAtEpochMs = generatedAtEpochMs,
    messageCount = messages.size,
    messageIds = messages.mapIndexed { index, msg -> exportMessageId(index, msg) },
    formats = files.map { it.formatId }.distinct(),
    files = files,
    options = options,
)

/** Stable content-derived id: sha256(index | role | epochMs | text). Never contains raw message text. */
fun exportMessageId(index: Int, message: ExportMessage): String =
    sha256Hex("${index}|${message.role}|${message.epochMs}|${message.text}".toByteArray(Charsets.UTF_8))

internal fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
