package com.example.shiina.core.cap.video

import com.example.shiina.core.model.VideoCapabilities
import com.example.shiina.core.model.VideoJobStage

/** One generated video: workspace path, dimensions/duration, cover (JPEG, may be empty). */
class VideoTake(
    val path: String,
    val durationMs: Long?,
    val width: Int,
    val height: Int,
    val poster: ByteArray? = null,
)

/** One generation request; firstFramePath is a workspace path the app side reads as bytes for the model. */
class VideoGenerationRequest(
    val prompt: String,
    val durationSec: Int,
    val aspect: String,
    val resolution: String,
    val firstFramePath: String? = null,
)

/**
 * App-side generation: call VideoModel, download into the workspace, extract one frame as cover; the port reports progress to the task card itself.
 * The port knows no provider: which one and which protocol are decided by [com.example.shiina.core.model.VideoBackend].
 */
interface VideoGenerationPort {
    val modelName: String
    val capabilities: VideoCapabilities

    /**
     * Submit, wait until downloadable, store into the workspace. Failures throw ModelError/VideoModelError/VideoError.
     * Every step also reports to [onStage]: from [VideoJobStage.Submitted] the tool knows the provider accepted the job (billing started), and later failures keep the quota spent.
     */
    suspend fun generate(request: VideoGenerationRequest, onStage: suspend (VideoJobStage) -> Unit = {}): VideoTake
}
