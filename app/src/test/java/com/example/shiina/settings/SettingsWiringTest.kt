package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the settings data wiring: the provider capability line derived
 * from the provider kind, the role-picker model choices built from the real
 * providers plus the static catalog, and the rule that [SettingsState] starts
 * with no placeholder provider at all.
 */
class SettingsWiringTest {

    private val catalog = listOf(
        CatalogModel("gpt-5-mini", "OpenAI", "Tools · Reasoning · 400K"),
        CatalogModel("meta/llama-3.3-70b-instruct", "NVIDIA NIM", "Tools · 128K"),
    )

    // --- canDo derived from kind ---

    @Test
    fun canDoFollowsTheProviderKind() {
        assertEquals("Chat · Images", ProviderModelFactory.canDoFor(ProviderModelFactory.KIND_OPENAI_RESPONSES))
        assertEquals("Chat · Images", ProviderModelFactory.canDoFor(ProviderModelFactory.KIND_ANTHROPIC))
        assertEquals("Chat · Images", ProviderModelFactory.canDoFor(ProviderModelFactory.KIND_GEMINI))
        assertEquals("Chat", ProviderModelFactory.canDoFor(ProviderModelFactory.KIND_NVIDIA_NIM))
        assertEquals("Chat", ProviderModelFactory.canDoFor(ProviderModelFactory.KIND_OPENAI_COMPAT))
    }

    @Test
    fun providerInfoCanDoUsesStoredKindThenInfersFromNameOrUrl() {
        val nim = ProviderInfo("NVIDIA NIM", listOf("meta/llama-3.3-70b-instruct"), kind = ProviderModelFactory.KIND_NVIDIA_NIM)
        assertEquals("Chat", nim.canDo)

        // kind blank: inferred from the display name
        assertEquals("Chat · Images", ProviderInfo("Anthropic", listOf("claude-sonnet-4-5")).canDo)
        assertEquals("Chat", ProviderInfo("Work NIM", listOf("m"), kind = "").canDo)
        assertEquals("Chat", ProviderInfo("Custom", listOf("m"), kind = "", baseUrl = "https://integrate.api.nvidia.com/v1").canDo)
        assertEquals("Chat · Images", ProviderInfo("Custom", listOf("m"), kind = "", baseUrl = "https://api.openai.com/v1").canDo)
    }

    @Test
    fun supportsVisionMatchesThePresetDefaults() {
        assertTrue(ProviderModelFactory.supportsVision(ProviderModelFactory.KIND_OPENAI_RESPONSES))
        assertTrue(!ProviderModelFactory.supportsVision(ProviderModelFactory.KIND_NVIDIA_NIM))
        assertTrue(!ProviderModelFactory.supportsVision(ProviderModelFactory.KIND_OPENAI_COMPAT))
    }

    // --- SettingsState default ---

    @Test
    fun settingsStateStartsWithNoMockProviders() {
        assertTrue(SettingsState().providers.isEmpty())
    }

    // --- role picker choices ---

    @Test
    fun rolePickerChoicesPutProviderModelsFirstThenCatalog() {
        val providers = listOf(
            ProviderInfo("NVIDIA NIM", listOf("nvidia/llama-3.1-nemotron-ultra-253b-v1"), kind = ProviderModelFactory.KIND_NVIDIA_NIM),
        )
        val choices = rolePickerChoices(providers, catalog)

        assertEquals(
            listOf("nvidia/llama-3.1-nemotron-ultra-253b-v1", "gpt-5-mini", "meta/llama-3.3-70b-instruct"),
            choices.map { it.id },
        )
        // a provider model missing from the catalog is labelled with its provider
        assertEquals("NVIDIA NIM", choices.first().provider)
        assertEquals("From NVIDIA NIM", choices.first().tags)
    }

    @Test
    fun rolePickerChoicesKeepCatalogTagsForKnownIdsAndDropDuplicatesAndBlanks() {
        val providers = listOf(
            ProviderInfo("OpenAI", listOf("gpt-5-mini", "gpt-5-mini", "nvidia/llama-3.1-nemotron-ultra-253b-v1"), kind = ProviderModelFactory.KIND_OPENAI_RESPONSES),
            ProviderInfo("Broken", listOf("", "  ")),
        )
        val choices = rolePickerChoices(providers, catalog)

        assertEquals(listOf("gpt-5-mini", "nvidia/llama-3.1-nemotron-ultra-253b-v1", "meta/llama-3.3-70b-instruct"), choices.map { it.id })
        // the id already in the catalog keeps the catalog's provider + tags
        assertEquals("OpenAI", choices.first().provider)
        assertEquals("Tools · Reasoning · 400K", choices.first().tags)
    }

    @Test
    fun rolePickerChoicesWithNoProvidersAreJustTheCatalog() {
        assertEquals(catalog, rolePickerChoices(emptyList(), catalog))
    }
}
