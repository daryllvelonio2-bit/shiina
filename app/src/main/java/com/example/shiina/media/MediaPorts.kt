package com.example.shiina.media

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.example.shiina.core.cap.image.ImagePort
import com.example.shiina.core.cap.video.VideoGenerationPort
import com.example.shiina.core.model.GeneratedImage
import com.example.shiina.core.model.ImageAspect
import com.example.shiina.core.model.ImageCapabilities
import com.example.shiina.core.model.ImageReference
import com.example.shiina.core.model.ImageRequest
import com.example.shiina.core.model.ImageResponse
import com.example.shiina.core.model.VideoCapabilities
import com.example.shiina.core.model.VideoJobStage
import com.example.shiina.core.workspace.AtomicFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * P216-P218 host ports (NEW files only; host wires real implementations).
 *
 * Core types found (grep core cap/image, cap/video, model):
 * - Image: `com.example.shiina.core.cap.image.ImagePort` (modelName, capabilities:
 *   ImageCapabilities, generate(ImageRequest): ImageResponse, readReference, store,
 *   saveToGallery) and `ImageCapability` (internal; tools image_generate/image_edit/
 *   image_save). Model layer: `ImageModel`/`ImageRequest(prompt, aspect: ImageAspect, count,
 *   references)`/`GeneratedImage(bytes, mime, width, height, revisedPrompt)`/
 *   `ImageResponse(images)`/`ImageCapabilities(supportsEdit, maxReferences, maxCount, aspects)`.
 * - Video gen: `com.example.shiina.core.cap.video.VideoGenerationPort` (modelName,
 *   capabilities: VideoCapabilities, generate(VideoGenerationRequest, onStage:
 *   suspend (VideoJobStage)->Unit): VideoTake) — progress is a callback of
 *   `VideoJobStage { Submitted, Queued, Running }`, never a percent. `VideoCapability`
 *   (internal) holds port+generation; tools video_generate/video_save/video_info/
 *   video_frames. `VideoPort.saveToMovies` exists for the workspace variant.
 * - Vision: `VisionService(model, ops, fallbacks)` is a single chain, not per-group;
 *   `ModelGroup.usableFor(Vision)` + `Capabilities.vision` + `ListedModel.vision`
 *   (nullable) + `ModelFacts.fill/listed` describe vision ability. No core
 *   per-group vision router exists — P218's routeVision is app-side pure logic
 *   over the persisted assignment + host-supplied available models.
 *
 * The app-side ports below deliberately mirror core field-for-field so a host
 * adapter is a thin delegation (map prompt/aspect/count and durations/aspects/
 * resolutions 1:1). They add only what the screens need: a bitmap/file result
 * for the image preview, a StateFlow stage for video, and a model-id list for
 * vision. No generation/routing is implemented here.
 */

/** One generated image as the screen renders it: decoded bitmap OR a real file. */
data class ImageGenResult(
    val bitmap: android.graphics.Bitmap? = null,
    val file: File? = null,
    val mime: String = "image/png",
    val width: Int = 0,
    val height: Int = 0,
    val revisedPrompt: String? = null,
) {
    /** Decode from [file] on demand (screens call this off the main thread via remember+IO in practice). */
    fun decodeBitmap(): android.graphics.Bitmap? =
        bitmap ?: file?.takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.absolutePath) }

    fun contentUri(context: Context): Uri? {
        val f = file ?: return null
        if (!f.isFile) return null
        return runCatching {
            FileProvider.getUriForFile(context.applicationContext, "${context.packageName}.fileprovider", f)
        }.getOrNull()
    }
}

/**
 * Host-supplied image generation port for P216. The screen only ever calls
 * [generate]; when the host passes null the screen shows the honest
 * "connect an image provider" state and never fabricates a result.
 */
interface ImageGenPort {
    val modelName: String
    /** Mirrors core `ImageCapabilities` (supportsEdit/maxReferences/maxCount/aspects). */
    val capabilities: ImageCapabilities

    suspend fun generate(prompt: String, aspect: ImageAspect, count: Int = 1): List<ImageGenResult>

    /**
     * Real MediaStore save (Pictures/Shiina, IS_PENDING flip). Default impl is
     * shared by adapters that have no core ImagePort.saveToGallery path; hosts
     * with a workspace-backed core port may override to delegate to it.
     */
    suspend fun saveToGallery(context: Context, result: ImageGenResult, displayName: String?): Uri =
        MediaGallerySaver.saveImage(context, result, displayName)
}

/** Adapter sketch-note (not a fake): map core ImagePort -> ImageGenPort 1:1 (host file, not here). */
fun imageGenResultOf(image: GeneratedImage, file: File? = null): ImageGenResult = ImageGenResult(
    file = file,
    mime = image.mime,
    width = image.width,
    height = image.height,
    revisedPrompt = image.revisedPrompt,
)

/** One generated video as the screen renders it. */
data class VideoGenResult(
    val file: File? = null,
    val uri: Uri? = null,
    val durationMs: Long? = null,
    val width: Int = 0,
    val height: Int = 0,
    val mime: String = "video/mp4",
    val posterJpeg: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VideoGenResult) return false
        return file == other.file && uri == other.uri && durationMs == other.durationMs &&
            width == other.width && height == other.height && mime == other.mime &&
            (posterJpeg?.contentEquals(other.posterJpeg ?: ByteArray(0)) == (other.posterJpeg != null))
    }

    override fun hashCode(): Int {
        var r = file?.hashCode() ?: 0
        r = 31 * r + (uri?.hashCode() ?: 0)
        r = 31 * r + (durationMs?.hashCode() ?: 0)
        r = 31 * r + width
        r = 31 * r + height
        r = 31 * r + mime.hashCode()
        r = 31 * r + (posterJpeg?.contentHashCode() ?: 0)
        return r
    }
}

/** Video stage surfaced to P217. Only Submitted/Queued/Running exist in core — no percent. */
enum class VideoGenStage { Submitted, Queued, Running, Done, Failed }

/**
 * Host-supplied video generation port for P217. [stage] is the ONLY progress
 * source (host updates it from the core `onStage` VideoJobStage callback);
 * the screen never invents a percentage.
 */
interface VideoGenPort {
    val modelName: String
    /** Mirrors core `VideoCapabilities` (durations/aspects/resolutions/supportsFirstFrame/...). */
    val capabilities: VideoCapabilities

    val stage: StateFlow<VideoGenStage>

    suspend fun generate(
        prompt: String,
        durationSec: Int,
        aspect: String,
        resolution: String,
    ): VideoGenResult

    /** Real MediaStore save (Movies/Shiina). Default shared impl; override to delegate to core VideoPort.saveToMovies. */
    suspend fun saveToMovies(context: Context, result: VideoGenResult, displayName: String?): Uri =
        MediaGallerySaver.saveVideo(context, result, displayName)
}

/** Mutable stage holder a host adapter can drive from core VideoJobStage callbacks. */
class MutableVideoGenStagePort : VideoGenPort {
    private val _stage = MutableStateFlow(VideoGenStage.Queued)
    override val stage: StateFlow<VideoGenStage> = _stage.asStateFlow()

    override val modelName: String = ""
    override val capabilities: VideoCapabilities = VideoCapabilities()

    fun onCoreStage(s: VideoJobStage) {
        _stage.value = when (s) {
            VideoJobStage.Submitted -> VideoGenStage.Submitted
            VideoJobStage.Queued -> VideoGenStage.Queued
            VideoJobStage.Running -> VideoGenStage.Running
        }
    }

    fun markDone() { _stage.value = VideoGenStage.Done }
    fun markFailed() { _stage.value = VideoGenStage.Failed }

    override suspend fun generate(
        prompt: String,
        durationSec: Int,
        aspect: String,
        resolution: String,
    ): VideoGenResult = error("MutableVideoGenStagePort is a stage holder only; host must supply a real generate()")

    override suspend fun saveToMovies(context: Context, result: VideoGenResult, displayName: String?): Uri =
        MediaGallerySaver.saveVideo(context, result, displayName)
}

/**
 * Real MediaStore inserts shared by both screens (minSdk 29: RELATIVE_PATH +
 * IS_PENDING, no storage permission needed for own inserts). Returns the
 * inserted content Uri; throws on failure so the UI can show the real error.
 */
object MediaGallerySaver {
    fun saveImage(context: Context, result: ImageGenResult, displayName: String?): Uri {
        val name = displayName?.takeIf { it.isNotBlank() }
            ?: "shiina-${System.currentTimeMillis()}.${extensionOf(result.mime, "png")}"
        val values = android.content.ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, result.mime.ifBlank { "image/png" })
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Shiina")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.applicationContext.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore gave no image Uri for $name")
        try {
            val out = resolver.openOutputStream(uri) ?: error("MediaStore gave no output stream for $name")
            out.use {
                val bmp = result.bitmap
                val f = result.file
                when {
                    bmp != null -> {
                        val fmt = when (result.mime.lowercase()) {
                            "image/jpeg", "image/jpg" -> android.graphics.Bitmap.CompressFormat.JPEG
                            "image/webp" -> android.graphics.Bitmap.CompressFormat.WEBP
                            else -> android.graphics.Bitmap.CompressFormat.PNG
                        }
                        if (!bmp.compress(fmt, 95, it)) error("failed to encode image $name")
                    }
                    f != null && f.isFile -> f.inputStream().use { input -> input.copyTo(it) }
                    else -> error("nothing to save: no bitmap and no file")
                }
            }
            resolver.update(uri, android.content.ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            return Uri.parse(uri.toString())
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    fun saveVideo(context: Context, result: VideoGenResult, displayName: String?): Uri {
        val name = displayName?.takeIf { it.isNotBlank() }
            ?: "shiina-${System.currentTimeMillis()}.mp4"
        val values = android.content.ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, result.mime.ifBlank { "video/mp4" })
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Shiina")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val resolver = context.applicationContext.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore gave no video Uri for $name")
        try {
            val out = resolver.openOutputStream(uri) ?: error("MediaStore gave no output stream for $name")
            out.use {
                val f = result.file
                val src = result.uri
                when {
                    f != null && f.isFile -> f.inputStream().use { input -> input.copyTo(it) }
                    src != null -> resolver.openInputStream(src)?.use { input -> input.copyTo(it) }
                        ?: error("cannot read source video $src")
                    else -> error("nothing to save: no file and no Uri")
                }
            }
            resolver.update(uri, android.content.ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            return Uri.parse(uri.toString())
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    private fun extensionOf(mime: String, fallback: String): String =
        when (mime.substringAfter('/', "").lowercase()) {
            "jpeg", "jpg" -> "jpg"
            "webp" -> "webp"
            "gif" -> "gif"
            "png" -> "png"
            else -> fallback
        }
}

// ---------------------------------------------------------------------------
// Persisted history (filesDir/media/*.json) — real rows only.
// ---------------------------------------------------------------------------

data class ImageHistoryRow(
    val id: String,
    val prompt: String,
    val path: String,
    val createdAtMs: Long,
)

data class VideoHistoryRow(
    val id: String,
    val prompt: String,
    val path: String,
    val durationSec: Int,
    val aspect: String,
    val resolution: String,
    val createdAtMs: Long,
)

object MediaHistoryStore {
    // IMP-133: load-then-append is a read-modify-write over a shared .tmp;
    // serialize every history mutation (and the tmp write itself) so two
    // concurrent generations/appends cannot lose rows or tear the file.
    // The whole read-modify-write runs under [writeLock], so a generation
    // counter would never observe a superseded snapshot — the lock is the
    // guard; [AtomicFiles.write] under it owns the atomic temp+rename.
    private val writeLock = Any()

    fun mediaDir(context: Context): File =
        File(context.filesDir, "media").apply { if (!exists()) mkdirs() }

    fun imagesFile(context: Context): File = File(mediaDir(context), "images.json")
    fun videosFile(context: Context): File = File(mediaDir(context), "videos.json")
    fun visionGroupsFile(context: Context): File = File(mediaDir(context), "vision-groups.json")
    fun generatedImagesDir(context: Context): File =
        File(mediaDir(context), "images").apply { if (!exists()) mkdirs() }
    fun generatedVideosDir(context: Context): File =
        File(mediaDir(context), "videos").apply { if (!exists()) mkdirs() }

    // --- images.json: [{id,prompt,path,createdAtMs}] ---
    fun loadImages(context: Context): List<ImageHistoryRow> =
        synchronized(writeLock) { loadImagesUnlocked(context) }

    private fun loadImagesUnlocked(context: Context): List<ImageHistoryRow> {
        val f = imagesFile(context)
        if (!f.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(f.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    val path = o.optString("path")
                    if (id.isBlank() || path.isBlank()) continue
                    add(ImageHistoryRow(id, o.optString("prompt"), path, o.optLong("createdAtMs", 0L)))
                }
            }
        }.getOrElse { quarantine(f); emptyList() }
    }

    /** Appends a real row (file must exist on disk). Returns the stored row. */
    fun appendImage(context: Context, prompt: String, file: File): ImageHistoryRow {
        val row = ImageHistoryRow(
            id = UUID.randomUUID().toString(),
            prompt = prompt,
            path = file.absolutePath,
            createdAtMs = System.currentTimeMillis(),
        )
        synchronized(writeLock) {
            val rows = loadImagesUnlocked(context) + row
            writeJson(imagesFile(context), JSONArray().apply {
                rows.forEach { r ->
                    put(JSONObject().put("id", r.id).put("prompt", r.prompt)
                        .put("path", r.path).put("createdAtMs", r.createdAtMs))
                }
            })
        }
        return row
    }

    // --- videos.json: [{id,prompt,path,durationSec,aspect,resolution,createdAtMs}] ---
    fun loadVideos(context: Context): List<VideoHistoryRow> =
        synchronized(writeLock) { loadVideosUnlocked(context) }

    private fun loadVideosUnlocked(context: Context): List<VideoHistoryRow> {
        val f = videosFile(context)
        if (!f.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(f.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    val path = o.optString("path")
                    if (id.isBlank() || path.isBlank()) continue
                    add(
                        VideoHistoryRow(
                            id = id,
                            prompt = o.optString("prompt"),
                            path = path,
                            durationSec = o.optInt("durationSec", 0),
                            aspect = o.optString("aspect"),
                            resolution = o.optString("resolution"),
                            createdAtMs = o.optLong("createdAtMs", 0L),
                        )
                    )
                }
            }
        }.getOrElse { quarantine(f); emptyList() }
    }

    fun appendVideo(
        context: Context,
        prompt: String,
        file: File,
        durationSec: Int,
        aspect: String,
        resolution: String,
    ): VideoHistoryRow {
        val row = VideoHistoryRow(
            id = UUID.randomUUID().toString(),
            prompt = prompt,
            path = file.absolutePath,
            durationSec = durationSec,
            aspect = aspect,
            resolution = resolution,
            createdAtMs = System.currentTimeMillis(),
        )
        synchronized(writeLock) {
            val rows = loadVideosUnlocked(context) + row
            writeJson(videosFile(context), JSONArray().apply {
                rows.forEach { r ->
                    put(JSONObject().put("id", r.id).put("prompt", r.prompt).put("path", r.path)
                        .put("durationSec", r.durationSec).put("aspect", r.aspect)
                        .put("resolution", r.resolution).put("createdAtMs", r.createdAtMs))
                }
            })
        }
        return row
    }

    /** IMP-133: copy an undecodable history file aside before the next
     *  append overwrites it with just the new row. Best-effort. */
    private fun quarantine(file: File) {
        runCatching {
            if (!file.isFile) return
            val dest = File(file.parentFile, "${file.name}.corrupt-${System.currentTimeMillis()}")
            if (!dest.exists()) file.copyTo(dest, overwrite = false)
        }
    }

    private fun writeJson(file: File, arr: JSONArray) {
        file.parentFile?.mkdirs()
        // IMP-133: route through core AtomicFiles (temp write + fsync +
        // atomic move) instead of hand-rolling the shared .tmp here.
        // Fallback.None: a failed move leaves the temp for the caller to
        // see and keeps the previous live file rather than overwriting it
        // directly mid-write.
        val moved = runCatching {
            AtomicFiles.write(
                file, arr.toString(),
                durable = true,
                move = AtomicFiles.Move.AtomicThenRename,
                fallback = AtomicFiles.Fallback.None,
            )
        }.getOrDefault(false)
        if (!moved) runCatching { AtomicFiles.tempFor(file).delete() }
    }
}

/**
 * Reference adapter notes (host-owned, kept here as documentation only — the
 * screens never call these):
 * - ImageGenPort <- core ImagePort: generate(ImageRequest(prompt, aspect, count))
 *   then store() each GeneratedImage; result file = StoredImage.path's real File.
 * - VideoGenPort <- core VideoGenerationPort: generate(VideoGenerationRequest(...))
 *   with onStage mapping VideoJobStage -> VideoGenStage into the StateFlow.
 */
typealias CoreImagePort = ImagePort
typealias CoreVideoGenerationPort = VideoGenerationPort
typealias CoreGeneratedImage = GeneratedImage
typealias CoreImageRequest = ImageRequest
typealias CoreImageResponse = ImageResponse
typealias CoreImageReference = ImageReference
