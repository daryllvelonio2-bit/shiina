package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the settings data wiring: the provider capability line derived
 * from the provider kind, the grouped role-picker model choices built only
 * from real providers, and the rule that [SettingsState] starts with no
 * placeholder provider at all.
 */
class SettingsWiringTest {

    private val catalog = listOf(
        CatalogModel("gpt-5-mini", "OpenAI", "Tools · Reasoning · 400K"),
        CatalogModel("meta/llama-3.3-70b-instruct", "NVIDIA NIM", "Tools · 128K"),
    )

    // --- canDo derived from kind ---

    @Test
    fun canDoIsChatAndImagesForEveryKind() {
        assertEquals("Chat · Images", ProviderModelFactory.canDoFor())
    }

    @Test
    fun providerInfoCanDoIsChatAndImages() {
        val nim = ProviderInfo("NVIDIA NIM", listOf("meta/llama-3.3-70b-instruct"), kind = ProviderModelFactory.KIND_NVIDIA_NIM)
        assertEquals("Chat · Images", nim.canDo)
        assertEquals("Chat · Images", ProviderInfo("Anthropic", listOf("claude-sonnet-4-5")).canDo)
        assertEquals("Chat · Images", ProviderInfo("Work NIM", listOf("m"), kind = "").canDo)
        assertEquals("Chat · Images", ProviderInfo("Custom", listOf("m"), kind = "", baseUrl = "https://integrate.api.nvidia.com/v1").canDo)
        assertEquals("Chat · Images", ProviderInfo("Custom", listOf("m"), kind = "", baseUrl = "https://api.openai.com/v1").canDo)
        // IMP-189: the loopback local row is chat-only (plain-text transport).
        assertEquals(
            "Chat",
            ProviderInfo(
                ProviderModelFactory.LOCAL_PROVIDER_NAME,
                listOf("llama3.1"),
                baseUrl = ProviderModelFactory.LOCAL_BASE_URL,
                kind = ProviderModelFactory.KIND_LOCAL,
            ).canDo,
        )
    }

    // --- SettingsState default ---

    @Test
    fun settingsStateStartsWithNoMockProviders() {
        assertTrue(SettingsState().providers.isEmpty())
    }

    // --- role picker choices (grouped by provider, saved models only) ---

    @Test
    fun rolePickerChoicesGroupByProviderWithSavedModelsOnly() {
        val providers = listOf(
            ProviderInfo("NVIDIA NIM", listOf("nvidia/llama-3.1-nemotron-ultra-253b-v1"), kind = ProviderModelFactory.KIND_NVIDIA_NIM),
        )
        val groups = rolePickerChoices(providers, catalog)

        assertEquals(1, groups.size)
        assertEquals("NVIDIA NIM", groups.single().provider)
        assertEquals(
            listOf("nvidia/llama-3.1-nemotron-ultra-253b-v1"),
            groups.single().models.map { it.id },
        )
        // a provider model missing from the catalog is labelled with its provider
        assertEquals("NVIDIA NIM", groups.single().models.first().provider)
        assertEquals("From NVIDIA NIM", groups.single().models.first().tags)
        // catalog ghosts (unconfigured) never appear
        assertTrue(groups.flatMap { it.models }.none { it.id == "gpt-5-mini" })
    }

    @Test
    fun rolePickerChoicesKeepCatalogTagsForKnownIdsAndDropDuplicatesAndBlanks() {
        val providers = listOf(
            ProviderInfo("OpenAI", listOf("gpt-5-mini", "gpt-5-mini", "nvidia/llama-3.1-nemotron-ultra-253b-v1"), kind = ProviderModelFactory.KIND_OPENAI_RESPONSES),
            ProviderInfo("Broken", listOf("", "  ")),
        )
        val groups = rolePickerChoices(providers, catalog)

        assertEquals(1, groups.size)
        assertEquals(
            listOf("gpt-5-mini", "nvidia/llama-3.1-nemotron-ultra-253b-v1"),
            groups.single().models.map { it.id },
        )
        // the id already in the catalog keeps the catalog's tags
        assertEquals("OpenAI", groups.single().models.first().provider)
        assertEquals("Tools · Reasoning · 400K", groups.single().models.first().tags)
    }

    @Test
    fun rolePickerChoicesWithNoProvidersAreEmpty() {
        assertTrue(rolePickerChoices(emptyList(), catalog).isEmpty())
        assertTrue(rolePickerChoices(listOf(ProviderInfo("Broken", listOf("", "  "))), catalog).isEmpty())
    }
}
