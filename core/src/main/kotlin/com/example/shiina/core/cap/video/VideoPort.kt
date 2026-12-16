package com.example.shiina.core.cap.video

/** Workspace video metadata. Unreadable means 0/null. */
class VideoInfo(
    val path: String,
    val durationMs: Long?,
    val width: Int,
    val height: Int,
    val mime: String,
    val bytes: Long,
    val hasAudio: Boolean,
)

/** One frame extracted from a video; the JPEG is already sized for the model. */
class VideoFrame(val atMs: Long, val jpeg: ByteArray)

/** A video saved into the movie library. */
class SavedVideo(val savedAs: String, val uri: String, val bytes: Long)

/**
 * App-side video capability: read workspace video metadata, extract frames for the model, and save videos into the movie library.
 * Path normalization, symlink checks, and media decoding are app-side; core recognizes only `/workspace/...`.
 */
interface VideoPort {
    suspend fun info(path: String): VideoInfo

    /** Take [count] evenly spaced frames (1-12); unavailable frames are skipped. */
    suspend fun frames(path: String, count: Int): List<VideoFrame>

    suspend fun saveToMovies(path: String, name: String?): SavedVideo
}

/** Video's own errors: unreadable / undecodable / too large. */
sealed class VideoError(message: String) : Exception(message) {
    class Unsupported(message: String) : VideoError(message)
    class TooLarge(val bytes: Long) : VideoError("video is too large")
    class BadVideo(message: String) : VideoError(message)
}
