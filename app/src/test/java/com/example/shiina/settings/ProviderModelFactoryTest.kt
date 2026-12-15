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
