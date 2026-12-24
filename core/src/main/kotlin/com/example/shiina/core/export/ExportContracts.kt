package com.example.shiina.core.export

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive

/**
 * The choices for one export: conversation id, which message blocks are checked, content options.
 * When [allSelected] is true, [blocks] does not participate (all selected by default); an empty set with [allSelected] false means export nothing.
 */
data class ExportSelection(
    val conversationId: String,
    val blocks: Set<ExportBlockId> = emptySet(),
    val allSelected: Boolean = true,
)

@JvmInline
value class ExportBlockId(val value: String)

/** A message block's stable id; conversations are appended to, so turn and interjection positions never change once stored. */
object ExportIds {
    fun user(turn: Int) = ExportBlockId("u$turn")
    fun steer(turn: Int, index: Int) = ExportBlockId("m$turn-$index")
    fun answer(turn: Int) = ExportBlockId("r$turn")
    fun files(turn: Int) = ExportBlockId("f$turn")
}

enum class ExportKind { SingleFile, ZipBundle }

enum class ExportCapability {
    ToolSteps, Attachments, Screens, Timestamps, ModelName,
    Preview, Share, Paging, Streaming, Background, RequiresActivity,
}

/** Formats the user can see; one [id] may register several backend engines. */
data class ExportFormat(
    val id: String,
    val nameKey: String,
    val mime: String,
    val extension: String,
    val defaultKind: ExportKind = ExportKind.SingleFile,
)

data class ExportDescriptor(
    val id: String,
    val formatId: String,
    val extension: String,
    val mime: String,
    val kind: ExportKind,
    val capabilities: Set<ExportCapability> = emptySet(),
    val presentationKeys: Set<String> = emptySet(),
    val maxBlocksPerVolume: Int? = null,
)

data class ExportContent(
    val includeToolSteps: Boolean = false,
    val includeAttachments: Boolean = true,
    val includeScreens: Boolean = true,
    val includeTimestamps: Boolean = false,
    val includeModel: Boolean = false,
    val includeSystemPrompt: Boolean = false,
    val redaction: RedactionLevel = RedactionLevel.Secrets,
)

data class ExportPresentation(
    val theme: ExportTheme = ExportTheme.Auto,
    val pageSize: PageSize = PageSize.A4,
    val imageQuality: Int = 85,
)

enum class ExportTheme { Auto, Light, Dark }
enum class PageSize { A4, Letter }
enum class RedactionLevel { Secrets, SecretsAndPii }

data class ExportWarning(val code: Code, val detail: String) {
    /**
     * Why something could not be carried over as it was. [wire] is the emitted name: it goes into the
     * JSON document and the manifest unchanged, so the emitter ([ExportDocumentBuilder]) and the text
     * mapper ([ExportLabels.line]) share one source and a renamed code cannot drift between them.
     */
    enum class Code(val wire: String) {
        RunRecordMissing("run_record_missing"),
        TimestampUnknown("timestamp_unknown"),
        AssetMissing("asset_missing"),
        AssetUnreadable("asset_unreadable"),
        AssetTooLarge("asset_too_large"),
        AssetTotalTooLarge("asset_total_too_large");

        companion object {
            /** Recognises by [wire]; null for a name written by an older or newer version. */
            fun of(wire: String?): Code? = entries.firstOrNull { it.wire == wire }
        }
    }
}

/** Serializes a warning code to and from its [ExportWarning.Code.wire] name, so manifests keep the old strings. */
@OptIn(ExperimentalSerializationApi::class)
object ExportWarningCodeSerializer : KSerializer<ExportWarning.Code> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("ExportWarningCode", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: ExportWarning.Code) = encoder.encodeString(value.wire)
    override fun deserialize(decoder: Decoder): ExportWarning.Code {
        val wire = (decoder as JsonDecoder).decodeJsonElement().let { (it as? JsonPrimitive)?.content }
        return checkNotNull(ExportWarning.Code.of(wire)) { "unknown export warning code: $wire" }
    }
}

enum class AssetKind { Image, File, UserScreen }

/** Platform-independent asset source; opened by the app-side [ExportAssetReader]. */
sealed interface AssetRequest {
    data class Workspace(val path: String) : AssetRequest
    data class UserScreen(val screenId: String) : AssetRequest
    data class ContentUri(val uri: String) : AssetRequest
}

    /** Metadata only; bytes are never put into the AST. */
data class ExportAsset(
    val id: String,
    val kind: AssetKind,
    val fileName: String,
    val mime: String,
    val sizeBytes: Long,
    val request: AssetRequest,
)

data class QuotedText(val from: QuoteSource, val text: String)

enum class QuoteSource { User, Shiina }

data class PageRef(val url: String, val title: String, val selection: String?)

data class ExportFileRef(
    val name: String,
    val sizeBytes: Long,
    val request: AssetRequest,
)

sealed interface AnswerOutcome {
    data object Succeeded : AnswerOutcome
    data class Unverified(val note: String?, val unconfirmed: List<String>) : AnswerOutcome
    data class Failed(val reason: String) : AnswerOutcome
    data class Cancelled(val summary: String?) : AnswerOutcome
}

data class ToolStep(
    val step: Int,
    val note: String?,
    val tool: String?,
    val argsJson: String?,
    val result: String?,
    val isError: Boolean,
    val durationMs: Long,
    val model: String?,
)

sealed interface ExportBlock {
    val id: ExportBlockId

    data class UserMessage(
        override val id: ExportBlockId,
        val text: String,
        val quote: QuotedText?,
        val page: PageRef?,
        val attachments: List<ExportAsset>,
        val screens: List<ExportAsset>,
        val atMs: Long?,
    ) : ExportBlock

    data class SteerMessage(
        override val id: ExportBlockId,
        val text: String,
        val interruptedText: String?,
        val finishedText: String?,
        val assets: List<ExportAsset> = emptyList(),
    ) : ExportBlock

    data class Answer(
        override val id: ExportBlockId,
        val markdown: String,
        val outcome: AnswerOutcome,
        val atMs: Long?,
        val model: String?,
        val toolSteps: List<ToolStep>,
        val files: List<ExportAsset>,
    ) : ExportBlock
}

data class ExportMeta(
    val conversationId: String,
    val title: String,
    val exportedAtMs: Long,
    val appVersion: String,
    val language: String,
)

data class ExportDocument(
    val meta: ExportMeta,
    val blocks: List<ExportBlock>,
    val assets: List<ExportAsset>,
    val warnings: List<ExportWarning> = emptyList(),
)
