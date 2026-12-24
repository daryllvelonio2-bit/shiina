package com.example.shiina.settings

import com.example.shiina.core.model.ImageDialect
import com.example.shiina.core.model.VideoBackends
import com.example.shiina.core.search.WebSearchProvider
import kotlinx.coroutines.flow.getAndUpdate

/**
 * D3/M15: one vendor catalogue for every "add provider" entry.
 *
 * Upstream deleted the scattered add-provider forms and routes every entry
 * through a single searchable, capability-filtered catalogue. This file is
 * that catalogue's data half: what one vendor can do ([Ability]), which
 * official address each of those is reached at, and which of them need a
 * second account. The screens render it; they hold no second list.
 *
 * Vision is a property of one model, not of a vendor, so it is not an
 * [Ability] here.
 */
enum class Ability { Chat, Image, Video, Listen, Speak, Search }

/** The catalogue's filter chips: the abilities, grouped the way the pages are. */
enum class VendorFilter(val abilities: Set<Ability>) {
    All(Ability.entries.toSet()),
    Chat(setOf(Ability.Chat)),
    Image(setOf(Ability.Image)),
    Video(setOf(Ability.Video)),
    Voice(setOf(Ability.Listen, Ability.Speak)),
    Search(setOf(Ability.Search));

    companion object {
        /** The filter a page asks for when it sends the user here for one ability. */
        fun of(a: Ability?): VendorFilter = when (a) {
            null -> All
            Ability.Chat -> Chat
            Ability.Image -> Image
            Ability.Video -> Video
            Ability.Search -> Search
            else -> Voice
        }
    }
}

/**
 * How a vendor's image API is spoken. [dialect] is the core
 * [ImageDialect] for the vendor-specific ones; the two that have a
 * dedicated core model (OpenAI images, Gemini) have none.
 */
enum class ImageApi(val dialect: ImageDialect?) {
    OpenAi(null),
    Gemini(null),
    DashScope(ImageDialect.DashScope),
    Seedream(ImageDialect.Seedream),
    Zhipu(ImageDialect.Zhipu),
    SiliconFlow(ImageDialect.SiliconFlow),
    MiniMax(ImageDialect.MiniMax),
    Xai(ImageDialect.Xai),
}

/**
 * One vendor's image line: the API it speaks and the model ids its
 * documentation lists (a user can still type one that is not listed).
 */
data class ImageLine(val api: ImageApi, val models: List<String>)

/**
 * One vendor in the catalogue.
 *
 * - [chatUrls]: the official chat addresses; empty = the vendor has no chat
 *   endpoint (video-only vendors such as Kling).
 * - [kind]: the [ProviderModelFactory] kind a chat provider of this vendor is
 *   built with.
 * - [image] / [video]: how the same key generates images and videos. [video]
 *   holds [VideoBackends] ids.
 * - [separate]: the abilities that need their own account or key instead of
 *   riding the chat key (for example a vendor whose speech API uses a second
 *   app id and token).
 * - [keyUrl]: where a key is issued.
 */
data class Vendor(
    val id: String,
    val name: String,
    val chatUrls: List<String> = emptyList(),
    val kind: String = ProviderModelFactory.KIND_OPENAI_COMPAT,
    val image: ImageLine? = null,
    val video: List<String> = emptyList(),
    val search: WebSearchProvider? = null,
    val separate: Set<Ability> = emptySet(),
    val keyUrl: String? = null,
) {
    /** The first official address, used to preset the form; null for a vendor without a chat endpoint. */
    val baseUrl: String? get() = chatUrls.firstOrNull()

    /** What this vendor can do, in [Ability] order. */
    val abilities: List<Ability> = buildList {
        if (chatUrls.isNotEmpty()) add(Ability.Chat)
        if (image != null) add(Ability.Image)
        if (video.isNotEmpty()) add(Ability.Video)
        // Shiina has no speech client for every vendor: only the ones whose speech API
        // this build really speaks are declared, and always as a separate account.
        if (Ability.Listen in separate) add(Ability.Listen)
        if (Ability.Speak in separate) add(Ability.Speak)
        if (search != null) add(Ability.Search)
    }.distinct()

    /** Whether this vendor does [a] at all. */
    fun can(a: Ability): Boolean = a in abilities

    /** The image model ids this vendor lists; empty when it cannot draw. */
    val imageModels: List<String> get() = image?.models.orEmpty()

    /** The video model ids this vendor lists (from the core backends); empty when it cannot generate video. */
    val videoModels: List<String> get() = video.mapNotNull { VideoBackends.of(it) }.flatMap { it.models }

    /**
     * True when this ability rides the chat key (connect the vendor once and it
     * works); false when it needs its own account or key. Chat is the chat key by
     * definition, and a vendor with no chat endpoint connects each ability on its
     * own.
     */
    fun sharesKey(a: Ability): Boolean = when {
        a == Ability.Chat -> chatUrls.isNotEmpty()
        a !in abilities -> false
        else -> a !in separate && chatUrls.isNotEmpty()
    }
}

/**
 * Pages that are about one ability (the image and video model pages) ask the
 * catalogue to open filtered for it: they set [pending] right before opening
 * the "add provider" route, and [com.example.shiina.settings.VendorDirectoryPage]
 * takes it as its starting filter and clears it.
 */
object VendorDirectoryRequest {
    /** [ability] is the filter to open with; [vendorId] names one vendor to open directly. */
    data class Ask(val ability: Ability, val vendorId: String? = null)

    val pending = kotlinx.coroutines.flow.MutableStateFlow<Ask?>(null)

    /** Takes the pending ask, if any, and clears it. */
    fun take(): Ask? = pending.getAndUpdate { null }
}

/**
 * Every vendor the "add provider" catalogue offers, in display order. The
 * chat rows come from the kinds [ProviderModelFactory] can build; the media
 * rows from the core [VideoBackends] / [ImageDialect] implementations; the
 * search rows from the core [WebSearchProvider] client.
 */
object Vendors {

    private const val ARK_SEEDANCE = "ark-seedance"
    private const val OPENAI_VIDEOS = "openai-videos"
    private const val DASHSCOPE_WAN = "dashscope-wan"
    private const val MINIMAX_HAILUO = "minimax-hailuo"
    private const val ZHIPU_COGVIDEO = "zhipu-cogvideo"
    private const val SILICONFLOW_VIDEO = "siliconflow-video"
    private const val KLING = "kling"

    val all: List<Vendor> = listOf(
        Vendor(
            "openai", "OpenAI", listOf("https://api.openai.com/v1"), ProviderModelFactory.KIND_OPENAI_RESPONSES,
            image = ImageLine(ImageApi.OpenAi, listOf("gpt-image-1", "gpt-image-1-mini")),
            video = listOf(OPENAI_VIDEOS), separate = setOf(Ability.Speak),
            keyUrl = "https://platform.openai.com/api-keys",
        ),
        Vendor(
            "anthropic", "Anthropic", listOf("https://api.anthropic.com"), ProviderModelFactory.KIND_ANTHROPIC,
            keyUrl = "https://console.anthropic.com/settings/keys",
        ),
        Vendor(
            "gemini", "Google Gemini", listOf("https://generativelanguage.googleapis.com"), ProviderModelFactory.KIND_GEMINI,
            image = ImageLine(ImageApi.Gemini, listOf("gemini-2.5-flash-image")),
            search = WebSearchProvider.Google, separate = setOf(Ability.Speak),
            keyUrl = "https://aistudio.google.com/apikey",
        ),
        Vendor(
            "nvidia-nim", "NVIDIA NIM", listOf(ProviderModelFactory.NVIDIA_NIM_BASE_URL), ProviderModelFactory.KIND_NVIDIA_NIM,
            keyUrl = "https://build.nvidia.com/",
        ),
        // Free tier in the Linux sandbox: calls ride the in-sandbox Bun forwarder with the
        // keyless `public` token, so there is no key to issue and no keyUrl. The chat URL
        // below is the form preset / kind-inference signal only; calls never go there
        // directly (see ZenFreeModel). Named "Free" in visuals (see FreeProvider).
        Vendor(
            "free", "Free",
            listOf(ProviderModelFactory.ZEN_FREE_BASE_URL), ProviderModelFactory.KIND_ZEN_FREE,
        ),
        // IMP-189: offline local LLM — a server on this device (Ollama,
        // llama.cpp, LM Studio). No key, no account; the chat URL is the
        // loopback preset and kind-inference signal (see
        // ProviderModelFactory.localProvider). Chat only: local servers
        // here are not claimed for images/video/voice.
        Vendor(
            "local", ProviderModelFactory.LOCAL_PROVIDER_NAME,
            listOf(ProviderModelFactory.LOCAL_BASE_URL), ProviderModelFactory.KIND_LOCAL,
        ),
        Vendor(
            "deepseek", "DeepSeek", listOf("https://api.deepseek.com/v1"), search = WebSearchProvider.DeepSeek,
            keyUrl = "https://platform.deepseek.com/api_keys",
        ),
        Vendor(
            "moonshot", "Kimi (Moonshot)", listOf("https://api.moonshot.cn/v1"),
            keyUrl = "https://platform.moonshot.cn/console/api-keys",
        ),
        Vendor(
            "bailian", "Alibaba Bailian (Qwen)", listOf("https://dashscope.aliyuncs.com/compatible-mode/v1"),
            image = ImageLine(ImageApi.DashScope, listOf("wan2.7-image", "wan2.7-image-pro", "qwen-image-2.0", "qwen-image-2.0-pro")),
            video = listOf(DASHSCOPE_WAN), separate = setOf(Ability.Listen),
            keyUrl = "https://bailian.console.aliyun.com/",
        ),
        Vendor(
            "ark", "Volcengine Ark", listOf("https://ark.cn-beijing.volces.com/api/v3"),
            image = ImageLine(ImageApi.Seedream, listOf("doubao-seedream-5-5-261028")),
            video = listOf(ARK_SEEDANCE), separate = setOf(Ability.Listen, Ability.Speak),
            keyUrl = "https://console.volcengine.com/ark",
        ),
        Vendor(
            "zhipu", "Zhipu", listOf("https://open.bigmodel.cn/api/paas/v4"),
            image = ImageLine(ImageApi.Zhipu, listOf("glm-image", "cogview-4-250304", "cogview-3-flash")),
            video = listOf(ZHIPU_COGVIDEO), keyUrl = "https://open.bigmodel.cn/usercenter/proj-mgmt/apikeys",
        ),
        Vendor(
            "siliconflow", "SiliconFlow", listOf("https://api.siliconflow.cn/v1"),
            image = ImageLine(ImageApi.SiliconFlow, listOf("Qwen/Qwen-Image", "Kwai-Kolors/Kolors", "Qwen/Qwen-Image-Edit-2509")),
            video = listOf(SILICONFLOW_VIDEO), keyUrl = "https://cloud.siliconflow.cn/account/ak",
        ),
        Vendor(
            "minimax", "MiniMax", listOf("https://api.minimaxi.com/v1"),
            image = ImageLine(ImageApi.MiniMax, listOf("image-01")), video = listOf(MINIMAX_HAILUO),
            separate = setOf(Ability.Listen, Ability.Speak),
            keyUrl = "https://platform.minimaxi.com/user-center/basic-information/interface-key",
        ),
        Vendor(
            "xai", "xAI", listOf("https://api.x.ai/v1"),
            image = ImageLine(ImageApi.Xai, listOf("grok-imagine-image-2.0")),
            keyUrl = "https://console.x.ai",
        ),
        Vendor("mistral", "Mistral", listOf("https://api.mistral.ai/v1"), keyUrl = "https://console.mistral.ai/api-keys"),
        Vendor("groq", "Groq", listOf("https://api.groq.com/openai/v1"), keyUrl = "https://console.groq.com/keys"),
        Vendor("openrouter", "OpenRouter", listOf("https://openrouter.ai/api/v1"), keyUrl = "https://openrouter.ai/settings/keys"),
        Vendor(
            "kling", "Kling", video = listOf(KLING),
            keyUrl = "https://app.klingai.com/global/dev/api-key",
        ),
        Vendor("you", "You.com", search = WebSearchProvider.You, keyUrl = "https://you.com/platform"),
        Vendor("exa", "Exa", search = WebSearchProvider.Exa, keyUrl = "https://dashboard.exa.ai/api-keys"),
        Vendor("jina", "Jina", search = WebSearchProvider.Jina, keyUrl = "https://jina.ai/api-dashboard"),
        Vendor("ollama-search", "Ollama web search", search = WebSearchProvider.Ollama, keyUrl = "https://ollama.com/settings/keys"),
    )

    fun byId(id: String?): Vendor? = all.firstOrNull { it.id == id }

    fun byName(name: String?): Vendor? =
        name?.trim()?.let { n -> all.firstOrNull { it.name.equals(n, ignoreCase = true) } }

    /** Every vendor that does [a]. */
    fun offering(a: Ability): List<Vendor> = all.filter { it.can(a) }

    /**
     * The catalogue entry a saved provider is: matched on its official chat
     * addresses first, then on its kind when the vendor is the only one of
     * that kind. A relay or self-hosted address matches nothing — the caller
     * then keeps the provider's own data instead of guessing.
     */
    fun of(provider: StoredProvider): Vendor? {
        val base = provider.baseUrl.trim().trimEnd('/').lowercase()
        val url = all.firstOrNull { v -> v.chatUrls.any { it.trimEnd('/').lowercase() == base } }
        if (url != null) return url
        val host = runCatching { java.net.URI(provider.baseUrl.trim()).host?.lowercase() }.getOrNull()
            ?: return null
        return all.firstOrNull { v ->
            v.chatUrls.any { u -> runCatching { java.net.URI(u).host?.lowercase() }.getOrNull() == host }
        }
    }

    /**
     * The model ids a vendor's models page offers for [a]: the documented ids
     * when the catalogue names them, else nothing (the page then lists only
     * what the provider itself returned).
     */
    fun modelsFor(v: Vendor, a: Ability): List<String> = when (a) {
        Ability.Image -> v.imageModels
        Ability.Video -> v.videoModels
        else -> emptyList()
    }
}
