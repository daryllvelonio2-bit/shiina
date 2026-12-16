package com.example.shiina.core.export

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Human-facing text in exported documents. Core cannot reach Android resources, so the app constructs these in the current language and passes them in;
 * the JSON backend avoids these labels as much as possible, keeping machine-readable stable English keys.
 */
data class ExportLabels(
    val user: String,
    val shiina: String,
    val steer: String,
    val answer: String,
    val toolSteps: String,
    val attachments: String,
    val screens: String,
    val files: String,
    val quote: String,
    val page: String,
    val exportedAt: String,
    val model: String,
    val unknown: String,
    val warnings: String,
    val truncated: String,
    val missingAsset: String,
    val tooLarge: String,
    val runRecordMissing: String,
    val unverified: String,
    val notDone: String,
    val cancelled: String,
    val toolError: String,
    val step: String,
) {
    /** One line in the document-footer warning list; shared by every human-readable backend. */
    fun line(warning: ExportWarning): String = when (warning.code) {
        ExportWarning.Code.RunRecordMissing -> runRecordMissing
        ExportWarning.Code.AssetMissing, ExportWarning.Code.AssetUnreadable -> missingAsset.format(warning.detail)
        ExportWarning.Code.AssetTooLarge, ExportWarning.Code.AssetTotalTooLarge -> tooLarge.format(warning.detail)
        ExportWarning.Code.TimestampUnknown -> "$unknown: ${warning.detail}"
    }

    /** Human-facing time in a document: this device's zone, to the minute. */
    fun time(ms: Long): String = TIME.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

    companion object {
        private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)

        /** English fallback for tests and when there is no localization. */
        val English = ExportLabels(
            user = "User", shiina = "Shiina", steer = "Message during the task", answer = "Answer",
            toolSteps = "Tool steps", attachments = "Attachments", screens = "Screenshots", files = "Files",
            quote = "Quoted", page = "From page", exportedAt = "Exported", model = "Model", unknown = "Unknown",
            warnings = "Warnings", truncated = "truncated, original length %d", missingAsset = "Missing: %s", tooLarge = "Too large: %s", runRecordMissing = "Run record no longer available",
            unverified = "Not verified: %s", notDone = "Not done: %s", cancelled = "Cancelled", toolError = "Error",
            step = "Step %d",
        )
    }
}
