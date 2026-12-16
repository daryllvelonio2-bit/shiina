package com.example.shiina.core.model

import okhttp3.OkHttpClient

/**
 * Connection information for building a video model: address, key, model name and request headers all come from the provider the user chose.
 * The key is held only here to hand to the adapter; it never enters logs or error text.
 * When [nextKey] is not null the adapter takes a key from the pool on every request; [keyLedger] records when that key is rejected upstream (429/401/403) or used successfully.
 */
class VideoEndpoint(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val http: OkHttpClient,
    val headers: Map<String, String> = emptyMap(),
    val nextKey: (() -> String?)? = null,
    val keyLedger: KeyLedger? = null,
)

/**
 * The declaration of one video generation interface (protocol): which provider addresses speak it, what each model can do, and how to build an adapter.
 *
 * Video generation is one provider capability and not every provider has it: the settings page lists only providers [serves] recognises, and ports are built only for recognised ones.
 * To add a provider: write one [VideoModel] adapter plus one [VideoBackend] and register it in [VideoBackends.all];
 * the tool (`video_generate`), the app-side generation port and tasks need no change. A provider must be mainstream and trustworthy (see the project rules).
 */
interface VideoBackend {
    /** The name stored in settings; only ever appended, never renamed or removed. */
    val id: String

    /** Example for the settings page model field (a model ID from the official docs). */
    val modelHint: String

    /** The models the video model page lists outright (official documentation ids); the user can still type one that is not listed. */
    val models: List<String> get() = listOf(modelHint)

    /** The official address of the video-only vendors (e.g. Kling) that have no chat endpoint: used when connecting them on the video page; null for everyone else. */
    val defaultBaseUrl: String? get() = null

    /** Whether this provider Base URL speaks the protocol. Only addresses stated in the official docs are accepted; custom addresses and proxies never are. */
    fun serves(baseUrl: String): Boolean

    /** What [model] can do, declared per model from the official docs; an unrecognised model (such as an inference endpoint ID) gets the part every model supports. */
    fun capabilities(model: String): VideoCapabilities

    fun create(endpoint: VideoEndpoint): VideoModel
}

/** The video generation protocols that are wired in. */
object VideoBackends {
    val all: List<VideoBackend> = listOf(ArkSeedance, OpenAiVideos, DashScopeWan, MiniMaxHailuo, ZhipuCogVideo, SiliconFlowVideo, KlingVideo)

    fun of(id: String?): VideoBackend? = all.firstOrNull { it.id == id }

    /** Which protocol this provider address can generate video with; null when none is recognised. */
    fun forBaseUrl(baseUrl: String): VideoBackend? = all.firstOrNull { it.serves(baseUrl) }
}
