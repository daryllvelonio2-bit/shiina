package com.example.shiina.core.cap.transcribe

/** Transcribe one workspace audio file to text. */
interface TranscribePort {
    /** Paths are `/workspace/...`; file reading, provider selection, and requests are app-side. */
    suspend fun transcribe(path: String, language: String?): Transcript
}

/** Transcription result; [language] is the provider/settings language, null when unknown. */
class Transcript(val text: String, val language: String? = null)

/** Transcription's own errors; provider HTTP errors still use [com.example.shiina.core.model.ModelError]. */
sealed class TranscribeError(message: String) : Exception(message) {
    class Unsupported(message: String) : TranscribeError(message)
    class TooLarge(val bytes: Long) : TranscribeError("audio is too large")
    class BadAudio(message: String) : TranscribeError(message)
}
