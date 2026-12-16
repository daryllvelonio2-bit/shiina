package com.example.shiina.core.cap.transcribe

import com.example.shiina.core.model.ModelError
import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.screen.observation.Observation
import com.example.shiina.core.screen.observation.Place
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ArgError
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.Concurrency
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.fail
import com.example.shiina.core.tool.okObj
import com.example.shiina.core.tool.str
import com.example.shiina.core.workspace.SandboxPaths
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.put

/** Transcribe a workspace audio passage to text; read-only, never touches the screen. */
internal object AudioTranscribe : AgentTool {
    override val capability: String get() = TRANSCRIBE
    override val verb = Verb.AudioTranscribe
    override val label = "Transcribe audio"
    override val risk = Risk.Read
    override val offScreen = true
    override val concurrency = Concurrency.ParallelSafe
    override val entry = com.example.shiina.core.tool.Entry.Opens
    override val def = ToolDef("audio_transcribe",
        Prompts.tool("audio_transcribe"),
        mapOf(
            "path" to str("Workspace audio path, e.g. /workspace/inbox/voice.m4a or /workspace/out/audio/line.wav."),
            "language" to str("Optional language hint, e.g. zh or en."),
        ), listOf("path"))

    override fun available(ctx: ToolContext) = ctx[TranscribeCapability.KEY]?.port != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val port = ctx[TranscribeCapability.KEY]?.port ?: return fail("transcribe_unavailable", "No transcription model is configured.")
        val path = a.str("path", max = 500)!!.trim()
        val prefix = SandboxPaths.WORKSPACE + "/"
        if (!path.startsWith(prefix) || path.removePrefix(prefix).split('/').any { it.isEmpty() || it == "." || it == ".." }) {
            throw ArgError("path", "must be a workspace audio path under $prefix")
        }
        val language = a.str("language", max = 20)
        val transcript = try {
            port.transcribe(path, language)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            return failure(e)
        }
        return ToolExecution(okObj {
            put("path", path)
            put("text", transcript.text)
            transcript.language?.let { put("language", it) }
        })
    }

    override fun observations(o: kotlinx.serialization.json.JsonObject, r: ToolExecution, log: com.example.shiina.core.tool.EvidenceLog): List<Observation> {
        val text = (r.content["text"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return emptyList()
        if (text.isBlank()) return emptyList()
        val path = (o["path"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return emptyList()
        return listOf(Observation(ObsKind.Output, text, place = Place.file("audio_transcribe $path")))
    }
}

private fun failure(e: Throwable): ToolExecution = when (e) {
    is TranscribeError.Unsupported -> fail("transcribe_unsupported", e.message ?: "No file transcription model is configured.")
    is TranscribeError.TooLarge -> fail("transcribe_too_large", "The audio is larger than 25 MB; split it into parts first.")
    is TranscribeError.BadAudio -> fail("transcribe_bad_audio", e.message ?: "The file is not an audio file Shiina can read.")
    is ModelError.Auth -> fail("transcribe_auth_failed", "The transcription service rejected the API key. Check Settings › Speech to text.", recoverable = false)
    is ModelError.QuotaExceeded -> fail("transcribe_quota_exceeded", "The transcription service's quota is used up. Tell the user; do not retry.", recoverable = false)
    is ModelError.RateLimited -> fail("transcribe_rate_limited", "The transcription service is rate limiting. Wait a little, then try once more.")
    is ModelError.ContentRefused -> fail("transcribe_refused", "The transcription service refused this audio.")
    is ModelError.ModelNotFound -> fail("transcribe_model_missing", "The transcription service does not have this model.", recoverable = false)
    is ModelError.ModelNotAvailable -> fail("transcribe_model_unavailable", "This account cannot use this transcription model.", recoverable = false)
    is ModelError.Network, is ModelError.Proxy -> fail("transcribe_network_failed", "Could not reach the transcription service. Check the network or proxy.")
    is ModelError.Server -> fail("transcribe_server_error", "The transcription service had a server error. Try again later.")
    is ModelError.BadResponse -> fail("transcribe_bad_response", "The transcription service returned something unreadable.")
    else -> fail("transcribe_failed", e.message?.take(300) ?: "Transcription failed.")
}
