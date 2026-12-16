package com.example.shiina.core.model

/** Video generation model: submit an async task, poll to completion, return a downloadable video. */
interface VideoModel {
    val name: String
    val capabilities: VideoCapabilities

    /**
     * Submit and wait until downloadable; [onProgress] is called once per task step (the App side turns it into a short user-language phrase on the task card).
     * Failures throw [ModelError] (provider HTTP) or [VideoModelError]. When cancelled while waiting, best-effort cancel the provider task too if it has not started yet.
     */
    suspend fun generate(request: VideoRequest, onProgress: suspend (VideoJobStage) -> Unit = {}): VideoOutput
}

/** Which step an async video task has reached. */
enum class VideoJobStage { Submitted, Queued, Running }

/**
 * What a video model can do. Declared per model by each provider's [VideoBackend.capabilities] from its docs; tools and the settings page look only here, never at the provider.
 * [firstFrameKeepsAspect]: with a first frame the output keeps the first frame's aspect ratio and the request's ratio is ignored (the adapter does not send it).
 * [supportsAudio]: can generate sound synced with the picture (the adapter asks for sound from it); uncertain models are false and leave it to the provider default.
 */
data class VideoCapabilities(
    val durations: IntRange = 4..15,
    val aspects: Set<String> = setOf("16:9", "9:16", "1:1"),
    val resolutions: Set<String> = setOf("480p", "720p"),
    val supportsFirstFrame: Boolean = true,
    val firstFrameKeepsAspect: Boolean = false,
    val supportsAudio: Boolean = false,
)

/** One generation request; the App side reads reference images from the workspace as bytes, core only sends them. */
data class VideoRequest(
    val prompt: String,
    val durationSec: Int,
    val aspect: String,
    val resolution: String,
    val firstFrame: ByteArray? = null,
    val firstFrameMime: String? = null,
)

/** Generation result: either inline bytes, or an expiring download URL (the caller must download immediately). */
class VideoOutput(
    val bytes: ByteArray? = null,
    val url: String? = null,
    val mime: String = "video/mp4",
    val jobId: String? = null,
    val durationMs: Long? = null,
)

/**
 * The video model's own errors; HTTP/provider errors still use [ModelError].
 * [Failed] is the provider explicitly reporting task failure or cancellation (no output); [Timeout] is waiting locally too long, or the provider reporting the task expired;
 * [Unconfirmed] is the connection dropping after the submission request was sent, unknown whether the provider created the task (it may still be billing): the caller must not treat it as unsubmitted and retry.
 */
sealed class VideoModelError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class Unsupported(message: String) : VideoModelError(message)
    class BadResponse(message: String) : VideoModelError(message)
    class Timeout(message: String) : VideoModelError(message)
    class Failed(message: String) : VideoModelError(message)
    class Unconfirmed(cause: Throwable) : VideoModelError("could not confirm whether the video job was created", cause)
}
