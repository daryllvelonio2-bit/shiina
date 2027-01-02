package com.example.shiina.core.tool

import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.calls.PhoneCallPort
import com.example.shiina.core.calls.PhoneCallTask
import com.example.shiina.core.cap.audio.AudioPort
import com.example.shiina.core.cap.image.ImagePort
import com.example.shiina.core.cap.image.SavedImage
import com.example.shiina.core.cap.image.StoredImage
import com.example.shiina.core.cap.sandbox.FakeSandbox
import com.example.shiina.core.cap.transcribe.TranscribePort
import com.example.shiina.core.cap.transcribe.Transcript
import com.example.shiina.core.cap.web.FakeWebPort
import com.example.shiina.core.model.GeneratedImage
import com.example.shiina.core.model.ImageCapabilities
import com.example.shiina.core.model.ImageReference
import com.example.shiina.core.model.ImageRequest
import com.example.shiina.core.model.ImageResponse
import com.example.shiina.core.model.SavedAudio
import com.example.shiina.core.model.StoredAudio
import com.example.shiina.core.model.TtsCapabilities
import com.example.shiina.core.model.TtsRequest
import com.example.shiina.core.model.TtsResponse
import kotlinx.serialization.json.JsonObject

/** Tool dispatcher with a port for every capability (ports do no real work; read calls hitting them error): for tests that need all tools and all groups. */
internal fun allCapabilitiesDispatcher() = toolDispatcher(FakeScreen(), web = FakeWebPort(), sandbox = FakeSandbox(), workspace = { "w" }, audio = NoAudioPort, audioSaveEnabled = true, audioSpeakTool = true, transcribe = NoTranscribePort,
            image = NoImagePort, imageSaveEnabled = true, video = NoVideoPort, videoGeneration = NoVideoGeneration, root = object : com.example.shiina.core.cap.root.RootPort {
            override suspend fun run(command: String, timeoutMs: Long) = com.example.shiina.core.cap.root.RootRun.Unavailable
        }, deviceFiles = object : com.example.shiina.core.cap.devicefiles.DeviceFilesPort {
            override suspend fun search(query: com.example.shiina.core.workspace.DeviceFileSearchQuery): com.example.shiina.core.workspace.DeviceFileSearchResult = error("read call reached device files")
            override suspend fun list(path: String?, cursor: String?, limit: Int): com.example.shiina.core.cap.devicefiles.DeviceFilePage = error("read call reached device files")
            override suspend fun importFile(path: String, workspace: String): com.example.shiina.core.workspace.DeviceFileImport = error("read call reached device files")
        }, phoneCalls = object : PhoneCallPort {
            override suspend fun state() = JsonObject(emptyMap())
            override suspend fun dial(number: String, simId: String?, task: PhoneCallTask?, ownerConversationId: String?) = JsonObject(emptyMap())
            override suspend fun answer(callId: String) = JsonObject(emptyMap())
            override suspend fun hangup(callId: String) = JsonObject(emptyMap())
            override suspend fun takeover() = JsonObject(emptyMap())
        }, phoneData = object : com.example.shiina.core.cap.phonedata.PhoneDataPort {
            override suspend fun read(kind: String, args: JsonObject): JsonObject = error("read call reached phone data")
            override suspend fun write(kind: String, args: JsonObject): JsonObject = error("read call reached phone data")
            override suspend fun sendSms(to: String, text: String, sim: String?): JsonObject = error("read call reached phone data")
        }, mediaImporter = com.example.shiina.core.cap.phonedata.MediaImporter { _, _ -> error("read call reached media import") }, channelOwner = object : com.example.shiina.core.cap.channel.ChannelOwnerPort {
            override fun channels() = emptyList<String>()
            override suspend fun send(text: String, channel: String?) = com.example.shiina.core.cap.channel.ChannelOwnerResult(com.example.shiina.core.cap.channel.ChannelOwnerResult.Status.Unavailable)
        }, miniapps = NoMiniApps, githubLogin = NoGithubLogin)

private object NoGithubLogin : com.example.shiina.core.cap.github.GithubLoginPort {
        override fun currentLogin(): String? = null
        override suspend fun begin(): com.example.shiina.core.cap.github.GithubBegin =
            error("read call reached github login")
        override suspend fun finish(begin: com.example.shiina.core.cap.github.GithubBegin): String =
            error("read call reached github login")
    }

private object NoVideoPort : com.example.shiina.core.cap.video.VideoPort {
        override suspend fun info(path: String) = com.example.shiina.core.cap.video.VideoInfo(path, null, 0, 0, "video/mp4", 0, false)
        override suspend fun frames(path: String, count: Int) = emptyList<com.example.shiina.core.cap.video.VideoFrame>()
        override suspend fun saveToMovies(path: String, name: String?) = com.example.shiina.core.cap.video.SavedVideo("Movies/Shiina/x.mp4", "content://x", 0)
    }

private object NoVideoGeneration : com.example.shiina.core.cap.video.VideoGenerationPort {
        override val modelName = "test-video"
        override val capabilities = com.example.shiina.core.model.VideoCapabilities()
        override suspend fun generate(
            request: com.example.shiina.core.cap.video.VideoGenerationRequest,
            onStage: suspend (com.example.shiina.core.model.VideoJobStage) -> Unit,
        ) =
            com.example.shiina.core.cap.video.VideoTake("/workspace/out/video/x.mp4", null, 0, 0, null)
    }

private object NoTranscribePort : TranscribePort {
        override suspend fun transcribe(path: String, language: String?) = Transcript("")
    }

private object NoAudioPort : AudioPort {
        override val modelName = "test-voice"
        override val capabilities = TtsCapabilities(maxChars = 100, formats = setOf("wav"))
        override suspend fun synthesize(request: TtsRequest) = TtsResponse(ByteArray(0), "audio/wav")
        override suspend fun store(response: TtsResponse, nameHint: String?, text: String) = StoredAudio("/workspace/out/audio/x.wav", 0, "audio/wav")
        override suspend fun saveToMusic(path: String, name: String?) = SavedAudio("Music/Shiina/x.wav", "content://x", 0)
        override suspend fun speak(request: TtsRequest) {}
    }

private object NoMiniApps : com.example.shiina.core.miniapp.MiniAppPort {
        override fun list(): List<com.example.shiina.core.miniapp.IndexApp> = error("read call reached mini apps")
        override fun card(id: String): String? = error("read call reached mini apps")
        override fun file(id: String, path: String): String? = error("read call reached mini apps")
        override fun query(id: String, action: String?, sql: String?, params: JsonObject, forModel: Boolean): com.example.shiina.core.miniapp.ActionResult =
            error("read call reached mini apps")
        override suspend fun run(id: String, action: String, params: JsonObject, source: String, allowAsk: Boolean, page: com.example.shiina.core.miniapp.PageCaller?): com.example.shiina.core.miniapp.ActionResult =
            error("read call reached mini apps")
        override fun undo(id: String, batch: Long, source: String): com.example.shiina.core.miniapp.ActionResult = error("read call reached mini apps")
        override fun batchOf(id: String, table: String, row: Long): Long? = error("read call reached mini apps")
        override suspend fun save(req: com.example.shiina.core.miniapp.SaveRequest): com.example.shiina.core.miniapp.SaveOutcome = error("read call reached mini apps")
        override fun boundTo(conversationId: String): String? = null
        override fun signals(id: String, signals: Set<String>) {}
    }

private object NoImagePort : ImagePort {
        override val modelName = "test-image"
        override val capabilities = ImageCapabilities(supportsEdit = true, maxReferences = 1, maxCount = 1)
        override suspend fun generate(request: ImageRequest) = ImageResponse(emptyList())
        override suspend fun readReference(path: String) = ImageReference(ByteArray(0), "image/png")
        override suspend fun store(image: GeneratedImage, nameHint: String?, prompt: String) = StoredImage("/workspace/out/images/x.png", 0, 0, 0)
        override suspend fun saveToGallery(path: String, name: String?) = SavedImage("Pictures/Shiina/x.png", "content://x", 0)
    }
