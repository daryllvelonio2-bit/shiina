package com.example.shiina.settings

/**
 * The vendor directory's single source of truth (A32/A33).
 *
 * There is no vendor catalogue in `:core` (grep `catalog` over `core/src/main`
 * finds only model catalogues), so this list is built from exactly the data
 * [ProviderModelFactory] and [ProviderStore] actually use: the five factory
 * kinds ([ProviderModelFactory.KIND_ANTHROPIC], [ProviderModelFactory.KIND_GEMINI],
 * [ProviderModelFactory.KIND_OPENAI_RESPONSES], [ProviderModelFactory.KIND_NVIDIA_NIM],
 * [ProviderModelFactory.KIND_OPENAI_COMPAT]), each kind's official base URL
 * ([ProviderModelFactory.defaultBaseUrlForKind]) and its "Can do" line
 * ([ProviderModelFactory.canDoFor]). The screen renders this list; it holds no
 * second literal list.
 *
 * A33: there is no account sign-in flow in `:core` for chat providers (no OAuth
 * client for OpenAI/Anthropic/Google account login — grep finds only MCP OAuth
 * and Discord bot OAuth), so "Sign in with an account" is deliberately NOT in
 * this catalogue and not rendered. Vendors without a dedicated factory kind
 * (xAI, Perplexity, …) are served through the generic OpenAI-compatible kind.
 */
data class VendorCatalogEntry(
    val name: String,
    val kind: String,
    /** Filter chip the entry belongs to ("Chat" for every API-key vendor here). */
    val filter: String,
) {
    /** "Can do: …" from the factory, so directory and providers list agree. */
    val canDoLine: String get() = "Can do: ${ProviderModelFactory.canDoFor(name, baseUrl, kind)}"

    /** Official base URL the vendor form presets for this kind. */
    val baseUrl: String get() = ProviderModelFactory.defaultBaseUrlForKind(kind)
}

/** Every vendor the directory offers, in display order. One source of truth for A32. */
val VENDOR_CATALOG: List<VendorCatalogEntry> = listOf(
    VendorCatalogEntry("OpenAI", ProviderModelFactory.KIND_OPENAI_RESPONSES, "Chat"),
    VendorCatalogEntry("Anthropic", ProviderModelFactory.KIND_ANTHROPIC, "Chat"),
    VendorCatalogEntry("Google", ProviderModelFactory.KIND_GEMINI, "Chat"),
    VendorCatalogEntry("NVIDIA NIM", ProviderModelFactory.KIND_NVIDIA_NIM, "Chat"),
    VendorCatalogEntry(ProviderModelFactory.FREE_PROVIDER_NAME, ProviderModelFactory.KIND_ZEN_FREE, "Chat"),
    // IMP-189: offline local LLM preset (loopback Ollama/llama.cpp seam).
    VendorCatalogEntry(ProviderModelFactory.LOCAL_PROVIDER_NAME, ProviderModelFactory.KIND_LOCAL, "Chat"),
    VendorCatalogEntry("Custom endpoint", ProviderModelFactory.KIND_OPENAI_COMPAT, "Chat"),
)

/** The factory kind a directory/vendor name resolves to; shared by the directory and the form. */
fun vendorKindFor(name: String): String =
    VENDOR_CATALOG.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }?.kind
        ?: ProviderModelFactory.inferKind(name, "")
