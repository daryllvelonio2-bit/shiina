package com.example.shiina.settings

import com.example.shiina.core.model.ListedModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountModelPickTest {

    @Test
    fun normalizeProviderIdAcceptsKnownAccountsTrimmedAndCaseInsensitively() {
        assertEquals(PROVIDER_CHATGPT, AccountModelPick.normalizeProviderId(" ChatGPT "))
        assertEquals(PROVIDER_XAI, AccountModelPick.normalizeProviderId("XAI"))
        assertEquals(PROVIDER_OPENROUTER, AccountModelPick.normalizeProviderId("openrouter"))
    }

    @Test
    fun normalizeProviderIdRejectsUnknownAndBlank() {
        assertNull(AccountModelPick.normalizeProviderId("bogus"))
        assertNull(AccountModelPick.normalizeProviderId(" "))
        assertNull(AccountModelPick.normalizeProviderId(null))
    }

    @Test
    fun normalizeModelIdTrimsAndRejectsBlank() {
        assertEquals("gpt-5-mini", AccountModelPick.normalizeModelId(" gpt-5-mini "))
        assertNull(AccountModelPick.normalizeModelId("  "))
        assertNull(AccountModelPick.normalizeModelId(null))
    }

    @Test
    fun candidateModelsKeepOnlyChatUsableToolCallingIdsDedupedInOrder() {
        val listed = listOf(
            ListedModel(id = "gpt-5-mini", toolCalls = true),
            ListedModel(id = "gpt-image-2", toolCalls = false),
            ListedModel(id = "some-embedding", chat = false, toolCalls = true),
            ListedModel(id = "vendor/protocol-only", unsupportedApis = listOf("other-api")),
            ListedModel(id = " ", toolCalls = true),
            ListedModel(id = "gpt-5-mini", toolCalls = true),
            // No facts at all: still a listed chat candidate, kept.
            ListedModel(id = "unknown-caps"),
        )
        assertEquals(
            listOf("gpt-5-mini", "unknown-caps"),
            AccountModelPick.candidateModels(listed),
        )
    }

    @Test
    fun candidatesForAccountWithNoBaseUrlAreEmpty() {
        val unknown = StoredAccountSession(provider = "bogus", accessToken = "t")
        assertTrue(AccountModelPick.candidatesFor(unknown).isEmpty())
    }

    @Test
    fun candidatesForXaiComeFromTheBundledCatalogueNotKindDefaults() {
        val xai = StoredAccountSession(provider = PROVIDER_XAI, accessToken = "t")
        val candidates = AccountModelPick.candidatesFor(xai)
        assertTrue("grok-4.3" in candidates)
        // Catalogue rows that cannot chat / call tools are not offered,
        // and the OpenAI-Responses kind defaults are not xAI model ids.
        assertTrue("grok-imagine-image" !in candidates)
        assertTrue("gpt-5-mini" !in candidates)
    }
}
