package com.example.shiina.core.cap.audio

import com.example.shiina.core.model.SavedAudio
import com.example.shiina.core.model.StoredAudio
import com.example.shiina.core.model.TtsCapabilities
import com.example.shiina.core.model.TtsRequest
import com.example.shiina.core.model.TtsResponse

/**
 * App-side implementation of the audio capability: call TTS, write synthesized results into the workspace, and save workspace audio to the music library.
 * Path normalization, symlink checks, and file-handle validation are all done app-side; core recognizes only `/workspace/...`.
 */
interface AudioPort {
    val modelName: String
    val capabilities: TtsCapabilities

    /** Synthesize a passage; on failure throws [com.example.shiina.core.model.ModelError] or [com.example.shiina.core.model.TtsError]. */
    suspend fun synthesize(request: TtsRequest): TtsResponse

    /** Write the synthesized result into `/workspace/out/audio/` and return the final path; writing goes through the workspace gate. */
    suspend fun store(response: TtsResponse, nameHint: String?, text: String): StoredAudio

    /** Save workspace audio into `Music/Shiina` (MediaStore.Audio). */
    suspend fun saveToMusic(path: String, name: String?): SavedAudio

    /** Synthesize and play a passage locally (no workspace write, no sending); throws the same errors on failure. */
    suspend fun speak(request: TtsRequest)
}
