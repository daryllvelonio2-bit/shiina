package com.example.shiina.exporting

/**
 * P222 core-first export shapes for P221-P224 (conversations export).
 *
 * These types are deliberately local to `com.example.shiina.exporting` and
 * do not reuse `com.example.shiina.core.export.*`: the host adapts its chat
 * state into [ExportMessage] via [ExportSource] later (that adapter is NOT
 * written in this wave).
 */

/** One exportable conversation message. Pure data; [role] is host-supplied ("user", "assistant", ...). */
data class ExportMessage(
    val role: String,
    val text: String,
    val epochMs: Long? = null,
    val toolSteps: List<String> = emptyList(),
    val attachmentNames: List<String> = emptyList(),
    val screenshotNames: List<String> = emptyList(),
    val model: String? = null,
)

/** Export inclusion switches. Secrets are always redacted regardless of these flags (see [ExportRedactor]). */
data class ExportOptions(
    val includeToolSteps: Boolean = false,
    val includeAttachments: Boolean = true,
    val includeScreenshots: Boolean = false,
    val includeTimes: Boolean = false,
    val includeModels: Boolean = false,
    val hidePii: Boolean = false,
)

/**
 * Export file formats. [Pdf] exists as a chip only: no PDF library is on the
 * dependency catalog (`gradle/libs.versions.toml` has no iText/PDFBox/etc.)
 * and hand-rolling a fake PDF is refused, so it stays honestly disabled.
 */
enum class ExportFileFormat(
    val id: String,
    val label: String,
    val extension: String,
    val mimeType: String,
    val available: Boolean,
    val unavailableReason: String? = null,
) {
    Markdown("md", "Markdown", "md", "text/markdown", available = true),
    Json("json", "JSON", "json", "application/json", available = true),
    Html("html", "HTML", "html", "text/html", available = true),
    Docx(
        "docx", "Word (.docx)", "docx",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        available = true,
    ),
    Pdf(
        "pdf", "PDF", "pdf", "application/pdf",
        available = false,
        unavailableReason = null,
    );

    /** Text formats can be previewed and temp-filed from preview text; Docx cannot (binary). */
    val isTextLike: Boolean get() = this == Markdown || this == Json || this == Html

    /** Effective unavailable reason; Pdf's text lives in [PDF_UNAVAILABLE_REASON] (not a ctor arg — enum entries init before companions). */
    fun unavailableReasonText(): String? =
        unavailableReason ?: if (this == Pdf) PDF_UNAVAILABLE_REASON else null

    companion object {
        const val PDF_UNAVAILABLE_REASON =
            "PDF needs a PDF library and none is included in this build — " +
                "choose Markdown, JSON, HTML or DOCX instead."
    }
}

/**
 * Host seam: the chat host implements this later by mapping its ChatState
 * items to [ExportMessage]s. No host adapter is written in this wave.
 */
interface ExportSource {
    fun messages(): List<ExportMessage>
}
