package com.example.shiina.settings

import android.content.Context
import com.example.shiina.chat.AndroidImagePort
import com.example.shiina.chat.AndroidVideoGenerationPort
import com.example.shiina.chat.imageCapabilitiesFor
import com.example.shiina.chat.imageDialectFor
import com.example.shiina.chat.mediaHttp
import com.example.shiina.core.cap.image.ImagePort
import com.example.shiina.core.cap.video.VideoGenerationPort
import com.example.shiina.core.cap.video.VideoGenerationRequest
import com.example.shiina.core.model.GeminiImageModel
import com.example.shiina.core.model.GeminiTtsModel
import com.example.shiina.core.model.ImageAspect
import com.example.shiina.core.model.ImageDialect
import com.example.shiina.core.model.ImageRequest
import com.example.shiina.core.model.KeyPoolManager
import com.example.shiina.core.model.OpenAiImagesModel
import com.example.shiina.core.model.OpenAiSpeechModel
import com.example.shiina.core.model.TtsCapabilities
import com.example.shiina.core.model.TtsModel
import com.example.shiina.core.model.VideoBackends
import com.example.shiina.core.model.VideoEndpoint
import com.example.shiina.core.model.VideoJobStage
import com.example.shiina.core.model.VendorImageModel
import com.example.shiina.core.workspace.SandboxPaths
import com.example.shiina.files.SandboxWorkspaceDirs
import com.example.shiina.media.ImageGenPort
import com.example.shiina.media.ImageGenResult
import com.example.shiina.media.MediaServiceKeys
import com.example.shiina.media.VideoGenPort
import com.example.shiina.media.VideoGenResult
import com.example.shiina.media.VideoGenStage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * A38 adapters: the media screens (ImageGenRoot/VideoGenRoot) over the real
 * app ports ChatLoopRunner builds for tasks (AndroidImagePort /
 * AndroidVideoGenerationPort in chat/PhoneToolsHost.kt).
 *
 * No choice / unrecognized provider → null, exactly like buildMediaPorts:
 * the screens then show their honest "connect a provider" state. Nothing
 * here invents a result; generation failures throw to the screen's error row.
 *
 * Workspace: the core ports write under the conversation workspace
 * (/workspace/out/images, /workspace/out/videos). The screens have no
 * conversation, so they use the fixed "shiina-media" workspace and resolve
 * workspace paths under SandboxWorkspaceDirs.dirFor(context, "shiina-media").
 * Sharing that workspace with no chat task is the honest trade: files land
 * where a later chat task in that same workspace key can find them.
 */
object MediaSettingsPorts {

    private const val WORKSPACE = "shiina-media"

    /** Image provider for the settings screen, or null when no image model is configured. */
    fun imagePort(context: Context): ImageGenPort? {
        val app = context.applicationContext
        val modelId = SettingsPrefs.load(app).imageModel?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val provider = ProviderStore.load(app).firstOrNull { modelId in it.models } ?: return null
        return imagePortFor(app, provider, modelId)
    }

    /**
     * M16: the image port for one explicit provider + model, so the image model
     * page can try a model on a row without first saving it as the pick.
     */
    fun imagePortFor(context: Context, provider: StoredProvider, modelId: String): ImageGenPort? {
        val app = context.applicationContext
        val id = modelId.trim().takeIf { it.isNotEmpty() } ?: return null
        val caps = imageCapabilitiesFor(provider, id) ?: return null
        val kind = ProviderModelFactory.kindOf(provider)
        val model = when (kind) {
            ProviderModelFactory.KIND_GEMINI -> GeminiImageModel(
                baseUrl = provider.baseUrl, apiKey = provider.apiKey, model = id,
                capabilities = caps, http = mediaHttp(180),
            )
            else -> when (val dialect = imageDialectFor(provider.baseUrl)) {
                null -> OpenAiImagesModel(
                    baseUrl = provider.baseUrl, apiKey = provider.apiKey.ifBlank { null },
                    model = id, capabilities = caps, http = mediaHttp(180),
                )
                else -> VendorImageModel(
                    dialect = dialect, baseUrl = provider.baseUrl,
                    apiKey = provider.apiKey.ifBlank { null }, model = id,
                    capabilities = caps, http = mediaHttp(180),
                )
            }
        }
        val core: ImagePort = AndroidImagePort(app, WORKSPACE, model, caps)
        return CoreImageGenAdapter(app, core, id)
    }

    /**
     * M16: the image port for a media-only vendor (one whose key lives in
     * [MediaServiceKeys] instead of the chat provider store), or null when no key
     * is saved for it.
     */
    fun imagePortForService(context: Context, vendorId: String, modelId: String): ImageGenPort? {
        val vendor = Vendors.byId(vendorId) ?: return null
        val key = MediaServiceKeys.keyFor(context, vendorId) ?: return null
        val baseUrl = vendor.baseUrl ?: return null
        val provider = StoredProvider(
            name = vendor.name, baseUrl = baseUrl, apiKey = key, models = listOf(modelId),
            kind = ProviderModelFactory.KIND_OPENAI_COMPAT,
        )
        return imagePortFor(context, provider, modelId)
    }

    /** Video provider for the settings screen, or null when no video model is configured. */
    fun videoPort(context: Context): VideoGenPort? {
        val app = context.applicationContext
        val modelId = SettingsPrefs.load(app).videoModel?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val provider = ProviderStore.load(app).firstOrNull { modelId in it.models } ?: return null
        return videoPortFor(app, provider, modelId)
    }

    /**
     * M16: the video port for one explicit provider + model, so the video model
     * page can try a model on a row without first saving it as the pick.
     */
    fun videoPortFor(context: Context, provider: StoredProvider, modelId: String): VideoGenPort? {
        val app = context.applicationContext
        val id = modelId.trim().takeIf { it.isNotEmpty() } ?: return null
        val backend = VideoBackends.forBaseUrl(provider.baseUrl) ?: return null
        val key = provider.apiKey.trim()
        if (key.isEmpty() || key.any { it.code < 32 || it.code == 127 }) return null
        val model = backend.create(
            VideoEndpoint(provider.baseUrl.trim(), key, id, mediaHttp(60)),
        )
        val core: VideoGenerationPort = AndroidVideoGenerationPort(app, WORKSPACE, model, mediaHttp(180))
        return CoreVideoGenAdapter(app, core, id)
    }

    /** M16: the video port for a video-only vendor whose key is in [MediaServiceKeys]. */
    fun videoPortForService(context: Context, vendorId: String, modelId: String): VideoGenPort? {
        val vendor = Vendors.byId(vendorId) ?: return null
        val backend = vendor.video.firstNotNullOfOrNull { VideoBackends.of(it) } ?: return null
        val baseUrl = backend.defaultBaseUrl ?: vendor.baseUrl ?: return null
        val key = MediaServiceKeys.keyFor(context, vendorId) ?: return null
        val provider = StoredProvider(
            name = vendor.name, baseUrl = baseUrl, apiKey = key, models = listOf(modelId),
            kind = ProviderModelFactory.KIND_OPENAI_COMPAT,
        )
        return videoPortFor(context, provider, modelId)
    }

    /**
     * Speech (TTS) client for the settings surface (P45), or null when no
     * speech model is picked ([SettingsPrefs.ttsModel]) or no saved provider
     * lists it. Gemini-kind providers build the core `GeminiTtsModel`;
     * everything else builds the OpenAI-speech-compatible `OpenAiSpeechModel`
     * (which also covers NIM-style speech endpoints). Anthropic has no speech
     * API, so an Anthropic-kind pick honestly yields null. Saved key pools
     * rotate through the same core `KeyPoolManager` the chat factory uses.
     * Capabilities are the core defaults (voice supplied per request).
     */
    fun ttsPort(context: Context): TtsModel? {
        val app = context.applicationContext
        val modelId = SettingsPrefs.getTtsModel(app)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val provider = ProviderStore.load(app).firstOrNull { modelId in it.models } ?: return null
        val kind = ProviderModelFactory.kindOf(provider)
        if (kind == ProviderModelFactory.KIND_ANTHROPIC) return null
        val caps = TtsCapabilities()
        val poolKeys = ProviderModelFactory.keyPoolKeys(provider)
        val supplier = if (poolKeys.size < 2) null else {
            KeyPoolManager.shared.register(provider.name, poolKeys)
            ({ KeyPoolManager.shared.getActiveKey(provider.name) })
        }
        val ledger = if (poolKeys.size < 2) null else KeyPoolManager.shared.ledger(provider.name)
        return if (kind == ProviderModelFactory.KIND_GEMINI) {
            GeminiTtsModel(
                baseUrl = provider.baseUrl, apiKey = provider.apiKey, model = modelId,
                capabilities = caps, http = mediaHttp(180),
                keySupplier = supplier, keyLedger = ledger,
            )
        } else {
            OpenAiSpeechModel(
                baseUrl = provider.baseUrl, apiKey = provider.apiKey.ifBlank { null }, model = modelId,
                capabilities = caps, http = mediaHttp(180),
                keySupplier = supplier, keyLedger = ledger,
            )
        }
    }

    private class CoreImageGenAdapter(
        private val appContext: Context,
        private val core: ImagePort,
        private val modelId: String,
    ) : ImageGenPort {
        override val modelName: String get() = modelId
        override val capabilities get() = core.capabilities

        override suspend fun generate(prompt: String, aspect: ImageAspect, count: Int): List<ImageGenResult> {
            val response = core.generate(ImageRequest(prompt, aspect, count))
            // store() writes each image into the workspace and returns its real
            // /workspace/... path; the screen renders file results directly.
            return response.images.map { image ->
                val stored = core.store(image, prompt.takeIf { it.isNotBlank() }, prompt)
                ImageGenResult(
                    bitmap = null,
                    file = workspaceFile(stored.path),
                    mime = image.mime,
                    width = image.width,
                    height = image.height,
                    revisedPrompt = image.revisedPrompt,
                )
            }
        }

        private fun workspaceFile(workspacePath: String): File? {
            val prefix = SandboxPaths.WORKSPACE + "/"
            if (!workspacePath.startsWith(prefix)) return null
            val rel = workspacePath.removePrefix(prefix)
            if (rel.isEmpty() || rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
            return File(workspaceRoot, rel)
        }

        private val workspaceRoot: File
            get() = SandboxWorkspaceDirs.dirFor(appContext, WORKSPACE)
    }

    private class CoreVideoGenAdapter(
        private val appContext: Context,
        private val core: VideoGenerationPort,
        private val modelId: String,
    ) : VideoGenPort {
        private val _stage = MutableStateFlow(VideoGenStage.Queued)
        override val stage: StateFlow<VideoGenStage> = _stage.asStateFlow()

        override val modelName: String get() = modelId
        override val capabilities get() = core.capabilities

        override suspend fun generate(
            prompt: String,
            durationSec: Int,
            aspect: String,
            resolution: String,
        ): VideoGenResult {
            _stage.value = VideoGenStage.Queued
            return try {
                val take = core.generate(
                    VideoGenerationRequest(prompt, durationSec, aspect, resolution),
                ) { coreStage ->
                    _stage.value = when (coreStage) {
                        VideoJobStage.Submitted -> VideoGenStage.Submitted
                        VideoJobStage.Queued -> VideoGenStage.Queued
                        VideoJobStage.Running -> VideoGenStage.Running
                    }
                }
                _stage.value = VideoGenStage.Done
                VideoGenResult(
                    file = workspaceFile(take.path),
                    durationMs = take.durationMs,
                    width = take.width,
                    height = take.height,
                    posterJpeg = take.poster,
                )
            } catch (t: Throwable) {
                _stage.value = VideoGenStage.Failed
                throw t
            }
        }

        private fun workspaceFile(workspacePath: String): File? {
            val root = SandboxWorkspaceDirs.dirFor(appContext, WORKSPACE)
            val prefix = SandboxPaths.WORKSPACE + "/"
            if (!workspacePath.startsWith(prefix)) return null
            val rel = workspacePath.removePrefix(prefix)
            if (rel.isEmpty() || rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
            val f = File(root, rel)
            return f.takeIf { it.isFile }
        }
    }
}
