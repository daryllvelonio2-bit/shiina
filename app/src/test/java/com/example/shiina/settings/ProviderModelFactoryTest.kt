package com.example.shiina.settings

import com.example.shiina.core.model.ListedModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderModelFactoryTest {

    @Test
    fun nvidiaNameOrUrlInfersNimKind() {
        assertEquals(
            ProviderModelFactory.KIND_NVIDIA_NIM,
            ProviderModelFactory.inferKind("NVIDIA NIM", "https://api.openai.com/v1"),
        )
        assertEquals(
            ProviderModelFactory.KIND_NVIDIA_NIM,
            ProviderModelFactory.inferKind("Work", "https://integrate.api.nvidia.com/v1"),
        )
    }

    @Test
    fun nvidiaPresetPointsAtIntegrateEndpoint() {
        assertEquals(
            "https://integrate.api.nvidia.com/v1",
            ProviderModelFactory.defaultBaseUrlForKind(ProviderModelFactory.KIND_NVIDIA_NIM),
        )
        assertEquals(
            "meta/llama-3.3-70b-instruct",
            ProviderModelFactory.defaultModelFor(ProviderModelFactory.KIND_NVIDIA_NIM),
        )
        assertTrue(
            "meta/llama-3.3-70b-instruct" in
                ProviderModelFactory.defaultModelsForKind(ProviderModelFactory.KIND_NVIDIA_NIM),
        )
    }

    @Test
    fun keyPoolKeysFoldSavedPoolAndSeparatedPrimaryField() {
        val provider = StoredProvider(
            name = "Pooled",
            baseUrl = "https://api.openai.com/v1",
            apiKey = "sk-one, sk-two",
            models = listOf("gpt-5-mini"),
            apiKeys = listOf("sk-one", "sk-two", "sk-three"),
        )
        assertEquals(listOf("sk-one", "sk-two", "sk-three"), ProviderModelFactory.keyPoolKeys(provider))
    }

    @Test
    fun keyPoolKeysFallBackToTheSinglePrimaryKey() {
        val provider = StoredProvider(
            name = "Single",
            baseUrl = "https://api.openai.com/v1",
            apiKey = "sk-only",
            models = listOf("gpt-5-mini"),
        )
        assertEquals(listOf("sk-only"), ProviderModelFactory.keyPoolKeys(provider))

        val keyless = provider.copy(apiKey = "")
        assertTrue(ProviderModelFactory.keyPoolKeys(keyless).isEmpty())
    }

    @Test
    fun accountProviderMapsChatGptAndXaiToResponsesKind() {
        val chatGpt = StoredAccountSession(
            provider = PROVIDER_CHATGPT, label = "gpt@example.com", accessToken = "at",
        )
        val chatGptProvider = ProviderModelFactory.accountProvider(chatGpt)
        assertEquals(ProviderModelFactory.KIND_OPENAI_RESPONSES, chatGptProvider.kind)
        assertEquals("https://api.openai.com/v1", chatGptProvider.baseUrl)
        assertEquals("gpt@example.com", chatGptProvider.name)

        // A stored apiBase wins over the core default.
        val xai = StoredAccountSession(
            provider = PROVIDER_XAI, label = "", apiBase = "https://api.x.ai/v1",
            accessToken = "xt",
        )
        val xaiProvider = ProviderModelFactory.accountProvider(xai)
        assertEquals(ProviderModelFactory.KIND_OPENAI_RESPONSES, xaiProvider.kind)
        assertEquals("https://api.x.ai/v1", xaiProvider.baseUrl)
        assertEquals(PROVIDER_XAI, xaiProvider.name)
    }

    @Test
    fun accountProviderMapsOpenRouterKeyToCompatKindAndBaseUrlFallbacks() {
        val openRouter = StoredAccountSession.openRouterKey(" sk-or-v1 ")
        val provider = ProviderModelFactory.accountProvider(openRouter)
        assertEquals(ProviderModelFactory.KIND_OPENAI_COMPAT, provider.kind)
        assertEquals("https://openrouter.ai/api/v1", provider.baseUrl)
        assertEquals("sk-or-v1", provider.apiKey)

        // Blank stored apiBase falls back to the core per-provider default.
        val bareXai = StoredAccountSession(provider = PROVIDER_XAI, accessToken = "xt")
        assertEquals(
            "https://api.x.ai/v1",
            ProviderModelFactory.accountBaseUrl(bareXai),
        )
        val unknown = StoredAccountSession(provider = "bogus", accessToken = "t")
        assertEquals("", ProviderModelFactory.accountBaseUrl(unknown))
        assertEquals(ProviderModelFactory.KIND_OPENAI_COMPAT, ProviderModelFactory.accountProvider(unknown).kind)
    }

    @Test
    fun usableChatModelsDropsNonChatAndUnusableAndDedupes() {
        val fetched = listOf(
            ListedModel(id = "meta/llama-3.3-70b-instruct", chat = true),
            ListedModel(id = "nvidia/some-embedding", chat = false),
            ListedModel(id = "nvidia/unknown-protocol-only", unsupportedApis = listOf("some-other-api")),
            ListedModel(id = "meta/llama-3.3-70b-instruct", chat = true),
            ListedModel(id = "deepseek-ai/deepseek-v3.2"),
        )
        assertEquals(
            listOf("meta/llama-3.3-70b-instruct", "deepseek-ai/deepseek-v3.2"),
            ProviderModelFactory.usableChatModels(fetched),
        )
    }
}
