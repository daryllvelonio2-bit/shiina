package com.example.shiina.settings2

import com.example.shiina.core.model.ZenFreeCatalog
import com.example.shiina.settings.FreeProvider
import com.example.shiina.settings.ProviderModelFactory
import com.example.shiina.settings.StoredProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the checklist #52 Free download payload: the provider saved
 * by tapping Free in the catalogue. The save must not depend on the sandbox
 * download having finished — the model list is the bundled static
 * [ZenFreeCatalog], so [freeProviderInfo] is constructible with no Android
 * context, no network and no transport.
 */
class FreeDownloadPayloadTest {

    @Test
    fun freeProviderInfoMatchesTheEstablishedPayload() {
        val info = freeProviderInfo()

        assertEquals(ProviderModelFactory.FREE_PROVIDER_NAME, info.name)
        assertEquals(ProviderModelFactory.ZEN_FREE_BASE_URL, info.baseUrl)
        assertEquals(ProviderModelFactory.KIND_ZEN_FREE, info.kind)
        assertEquals("", info.apiKey)
        assertEquals(ZenFreeCatalog.ids, info.models)
        assertTrue(info.models.isNotEmpty())
    }

    @Test
    fun freeProviderInfoIsDetectedAsFreeEverywhere() {
        val info = freeProviderInfo()

        assertTrue(FreeProvider.isFree(info))
        assertTrue(
            FreeProvider.isFree(
                StoredProvider(
                    name = info.name,
                    baseUrl = info.baseUrl,
                    apiKey = info.apiKey,
                    models = info.models,
                    kind = info.kind,
                ),
            ),
        )
        assertEquals(ProviderModelFactory.FREE_PROVIDER_NAME, FreeProvider.displayName(info.name))
        assertEquals(
            ProviderModelFactory.FREE_TAG,
            FreeProvider.tag(
                StoredProvider(
                    name = info.name,
                    baseUrl = info.baseUrl,
                    apiKey = info.apiKey,
                    models = info.models,
                    kind = info.kind,
                ),
            ),
        )
    }
}
