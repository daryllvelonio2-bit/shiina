package com.example.shiina.settings

import com.example.shiina.core.model.GroupMember
import com.example.shiina.core.model.ModelGroup
import com.example.shiina.core.model.usage.AllowanceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure P43 allowance/choice halves: the current-model
 * allowance resolution, conversation-settings JSON, and allowance routes.
 */
class AllowanceTest {

    private fun provider(name: String, baseUrl: String, vararg models: String) = StoredProvider(
        name = name, baseUrl = baseUrl, apiKey = "k-$name", models = models.toList(),
    )

    private val providers = listOf(
        provider("MainCow", "https://example.invalid/v1", "alpha-1", "alpha-2"),
        provider("Second", "https://api.deepseek.com/v1", "beta-1"),
    )

    @Test
    fun concreteMainAllowanceUsesItsProvider() {
        val allowance = currentModelAllowance(providers, "beta-1")
        assertEquals("beta-1", allowance?.modelLabel)
        assertEquals(listOf("Second"), allowance?.providers?.map { it.name })
    }

    @Test
    fun groupAllowanceFallsBackWhenNoConcreteMainResolves() {
        // No saved models at all: the group cannot resolve either -> null.
        val empty = listOf(provider("Empty", "https://example.invalid"))
        assertNull(currentModelAllowance(empty, null, listOf(ModelGroup(id = "g", name = "Team", members = listOf(GroupMember("Empty/x"))))))
        // A resolvable group labels itself with its distinct member providers.
        val group = ModelGroup(
            id = "g", name = "Team",
            members = listOf(GroupMember("MainCow/alpha-1"), GroupMember("Second/beta-1"), GroupMember("MainCow/alpha-2")),
        )
        val allowance = currentModelAllowance(emptyList(), null, listOf(group))
        // Providers are empty here, so nothing resolves; with providers it does.
        assertNull(allowance)
        val withProviders = currentModelAllowance(providers, "gone", listOf(group))
        assertEquals("Team", withProviders?.modelLabel)
        assertEquals(listOf("MainCow", "Second"), withProviders?.providers?.map { it.name })
    }

    @Test
    fun conversationSettingsJsonRoundTrips() {
        val settings = ConversationSettings(mainOverride = "alpha-2", effort = "low")
        assertEquals(settings, conversationSettingsFromJson(conversationSettingsToJson(settings)))
        assertEquals(ConversationSettings(), conversationSettingsFromJson(null))
        assertEquals(ConversationSettings(), conversationSettingsFromJson("{}"))
        assertEquals(ConversationSettings(), conversationSettingsFromJson("not json"))
    }

    @Test
    fun allowanceRoutesMatchKnownProvidersHonestly() {
        val deepSeek = allowanceRouteFor(provider("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"))
        assertEquals(AllowanceSource.DeepSeek, deepSeek.source)
        val openRouter = allowanceRouteFor(provider("OpenRouter", "https://openrouter.ai/api/v1", "m"))
        assertEquals(AllowanceSource.OpenRouter, openRouter.source)
        val anthropic = allowanceRouteFor(provider("Anthropic", "https://api.anthropic.com", "claude-sonnet-4-5"))
        assertNull(anthropic.source)
        assertEquals("https://platform.claude.com/cost", anthropic.dashboard)
        // A local/self-hosted endpoint is its own route, never a queried source.
        val local = allowanceRouteFor(provider("Local", "http://192.168.1.5:11434/v1", "llama"))
        assertTrue(local.selfHosted)
        assertNull(local.source)
        // Unknown public providers get the empty route, not an invented dashboard.
        val unknown = allowanceRouteFor(provider("Mystery", "https://example.invalid/v1", "m"))
        assertFalse(unknown.selfHosted)
        assertNull(unknown.source)
        assertNull(unknown.dashboard)
    }
}
