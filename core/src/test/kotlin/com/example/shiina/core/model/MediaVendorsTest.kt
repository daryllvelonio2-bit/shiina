package com.example.shiina.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The built-in media vendors the settings pages list (upstream D3/M16): every
 * video backend names the models worth offering, and only the video-only
 * vendors that have no chat endpoint carry their own official address.
 */
class MediaVendorsTest {

    @Test
    fun everyVideoBackendOffersAtLeastItsHintedModel() {
        assertTrue("backends are registered", VideoBackends.all.isNotEmpty())
        VideoBackends.all.forEach { backend ->
            assertTrue("${backend.id} lists models", backend.models.isNotEmpty())
            assertTrue("${backend.id} lists its hint", backend.modelHint in backend.models)
        }
    }

    @Test
    fun listedVideoModelsResolveToCapabilities() {
        VideoBackends.all.forEach { backend ->
            backend.models.forEach { model ->
                val caps = backend.capabilities(model)
                assertTrue("${backend.id}/$model has durations", caps.durations.first <= caps.durations.last)
                assertTrue("${backend.id}/$model has aspects", caps.aspects.isNotEmpty())
                assertTrue("${backend.id}/$model has resolutions", caps.resolutions.isNotEmpty())
            }
        }
    }

    @Test
    fun onlyVideoOnlyVendorsCarryTheirOwnAddress() {
        // Kling has no chat endpoint, so the video page connects it with the official address it ships.
        assertEquals("https://api-singapore.klingai.com", KlingVideo.defaultBaseUrl)
        assertTrue("the address is recognised by the backend that ships it", KlingVideo.serves(KlingVideo.defaultBaseUrl!!))
        VideoBackends.all.filter { it.id != KlingVideo.id }.forEach { backend ->
            assertNull("${backend.id} is reached through a chat provider", backend.defaultBaseUrl)
        }
    }

    @Test
    fun baseUrlLookupFindsTheOwningBackend() {
        assertEquals(DashScopeWan, VideoBackends.forBaseUrl("https://dashscope.aliyuncs.com"))
        assertEquals(MiniMaxHailuo, VideoBackends.forBaseUrl("https://api.minimax.io"))
        assertEquals(KlingVideo, VideoBackends.forBaseUrl("https://api-singapore.klingai.com"))
        assertNull("a relay is never guessed", VideoBackends.forBaseUrl("https://example.invalid/v1"))
    }

    @Test
    fun imageDialectsCoverTheVendorsThePagesList() {
        // Every dialect the image page can pick resolves capabilities for the ids it offers.
        ImageDialect.entries.forEach { dialect ->
            val caps = dialect.capabilities("some-model-1")
            assertTrue("$dialect has an aspect set", caps.aspects.isNotEmpty())
            assertTrue("$dialect never claims zero images", caps.maxCount >= 1)
        }
        assertNotNull(ImageDialect.DashScope.capabilities("wan2.7-image"))
    }
}