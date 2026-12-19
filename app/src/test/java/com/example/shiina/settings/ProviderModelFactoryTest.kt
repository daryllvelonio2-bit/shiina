package com.example.shiina.settings

import com.example.shiina.core.model.ListedModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderModelFactoryTest {

    @Test
    fun opencodeFreeNameOrUrlInfersZenFreeKind() {
        assertEquals(
            ProviderModelFactory.KIND_ZEN_FREE,
            ProviderModelFactory.inferKind(
                "OpenCode Free (in sandbox)",
                "https://api.openai.com/v1",
            ),
        )
        assertEquals(
            ProviderModelFactory.KIND_ZEN_FREE,
            ProviderModelFactory.inferKind(
                "Work",
                "https://opencode.ai/inference/openai/v1",
            ),
        )
        assertEquals(
            "https://opencode.ai/inference/openai/v1",
            ProviderModelFactory.defaultBaseUrlForKind(ProviderModelFactory.KIND_ZEN_FREE),
        )
        assertEquals(
            "deepseek-v4.1-flash-free",
            ProviderModelFactory.defaultModelFor(ProviderModelFactory.KIND_ZEN_FREE),
        )
        assertEquals(10, ProviderModelFactory.defaultModelsForKind(ProviderModelFactory.KIND_ZEN_FREE).size)
    }

    @Test
    fun zenFreeBuildsZenFreeModelWithCatalogContext() {
        val provider = StoredProvider(
            name = "OpenCode Free (in sandbox)",
            baseUrl = ProviderModelFactory.ZEN_FREE_BASE_URL,
            apiKey = "",
            models = listOf("muse-ember-1.1-free"),
            kind = ProviderModelFactory.KIND_ZEN_FREE,
        )
        val built = ProviderModelFactory.build(provider, "muse-ember-1.1-free")
        assertTrue(built is ZenFreeModel)
        assertEquals("muse-ember-1.1-free", built.name)
        assertEquals(1_048_576, built.capabilities.contextTokens)
    }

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
    fun nimGlmMatchesOnlyGlmOnNvidiaEndpoints() {
        // NVIDIA NIM serves GLM through SGLang, whose streamed tool-call arguments lose whole
        // fields; those builds must go non-streamed. The same GLM id on other routes streams fine.
        assertTrue(
            ProviderModelFactory.nimGlm(
                ProviderModelFactory.KIND_NVIDIA_NIM,
                "https://integrate.api.nvidia.com/v1",
                "z-ai/glm-5.3-flash",
            ),
        )
        assertTrue(
            ProviderModelFactory.nimGlm(
                ProviderModelFactory.KIND_OPENAI_COMPAT,
                "https://integrate.api.nvidia.com/v1",
                "z-ai/glm-5.3-flash",
            ),
        )
        assertEquals(
            false,
            ProviderModelFactory.nimGlm(
                ProviderModelFactory.KIND_OPENAI_COMPAT,
                "https://openrouter.ai/api/v1",
                "z-ai/glm-5.3-flash",
            ),
        )
        assertEquals(
            false,
            ProviderModelFactory.nimGlm(
                ProviderModelFactory.KIND_NVIDIA_NIM,
                "https://integrate.api.nvidia.com/v1",
                "nvidia/nemotron-3.5-super-vl-120b-a12b",
            ),
        )
    }

    @Test
    fun fallbackProofRequiresCatalogEvidence() {
        val nim = StoredProvider(
            name = "luna",
            baseUrl = "https://integrate.api.nvidia.com/v1",
            apiKey = "sk-x",
            models = listOf("z-ai/glm-5.3-flash", "google/gemma-3-12b-it", "bigcode/starcoder2-15b", "fastino/gliner2-pii"),
        )
        // NIM itself is not in catalog.json: cross-provider consensus must NOT prove vision
        // there (avoids admitting account-404 models like google/gemma-3-12b-it into vision
        // fallbacks). Code/NER ids have no facts at all.
        assertTrue(ProviderModelFactory.toolsProven(nim, "z-ai/glm-5.3-flash"))
        assertEquals(false, ProviderModelFactory.visionProven(nim, "z-ai/glm-5.3-flash"))
        assertEquals(false, ProviderModelFactory.visionProven(nim, "google/gemma-3-12b-it"))
        assertEquals(false, ProviderModelFactory.toolsProven(nim, "bigcode/starcoder2-15b"))
        assertEquals(false, ProviderModelFactory.visionProven(nim, "bigcode/starcoder2-15b"))
        assertEquals(false, ProviderModelFactory.toolsProven(nim, "fastino/gliner2-pii"))
        assertEquals(false, ProviderModelFactory.visionProven(nim, "fastino/gliner2-pii"))

        // Catalogued providers still prove vision via catalog.json.
        val openRouter = StoredProvider(
            name = "openrouter",
            baseUrl = "https://openrouter.ai/api/v1",
            apiKey = "sk-x",
            models = listOf("google/gemma-3-12b-it"),
        )
        assertTrue(ProviderModelFactory.visionProven(openRouter, "google/gemma-3-12b-it"))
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
