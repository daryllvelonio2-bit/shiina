package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D3/M15: the vendor catalogue's pure half — the ability table the "add
 * provider" screens render, with no Compose and no Android types.
 */
class VendorAbilitiesTest {

    @Test
    fun everyCatalogueEntryCanDoSomething() {
        assertTrue("the catalogue is not empty", Vendors.all.isNotEmpty())
        Vendors.all.forEach { v ->
            assertTrue("${v.id} has at least one ability", v.abilities.isNotEmpty())
            assertEquals("${v.id} has no duplicate abilities", v.abilities.distinct(), v.abilities)
        }
    }

    @Test
    fun aChatVendorNamesItsOfficialAddressAndKind() {
        Vendors.offering(Ability.Chat).forEach { v ->
            assertTrue("${v.id} has an official address", v.chatUrls.isNotEmpty())
            assertTrue("${v.id} starts with https or loopback http", v.chatUrls.all { it.startsWith("https://") || it.startsWith("http://127.0.0.1") || it.startsWith("http://localhost") })
            assertTrue("${v.id} has a buildable kind", v.kind.isNotBlank())
        }
    }

    @Test
    fun mediaOnlyVendorsHaveNoChatAddress() {
        val mediaOnly = Vendors.all.filter { it.chatUrls.isEmpty() }
        assertTrue("Kling is media-only", mediaOnly.any { it.id == "kling" })
        mediaOnly.forEach { v ->
            assertFalse("${v.id} does not claim chat", v.can(Ability.Chat))
            assertTrue("${v.id} does something", v.image != null || v.video.isNotEmpty() || v.search != null)
        }
    }

    @Test
    fun everyImageVendorListsModelIds() {
        Vendors.offering(Ability.Image).forEach { v ->
            assertTrue("${v.id} lists image models", v.imageModels.isNotEmpty())
            assertEquals("${v.id} model ids are unique", v.imageModels.distinct(), v.imageModels)
        }
    }

    @Test
    fun everyVideoVendorResolvesToCoreBackendsWithModels() {
        Vendors.offering(Ability.Video).forEach { v ->
            assertTrue("${v.id} names backend ids", v.video.isNotEmpty())
            assertTrue("${v.id} resolves to models", v.videoModels.isNotEmpty())
        }
    }

    @Test
    fun onlyTheFlaggedAbilitiesNeedTheirOwnAccount() {
        val openAi = Vendors.byId("openai")!!
        assertTrue("chat rides the chat key", openAi.sharesKey(Ability.Chat))
        assertTrue("images ride the chat key", openAi.sharesKey(Ability.Image))
        assertFalse("speech needs its own account", openAi.sharesKey(Ability.Speak))

        val bailian = Vendors.byId("bailian")!!
        assertFalse("asr needs its own account", bailian.sharesKey(Ability.Listen))
        assertTrue("images ride the chat key", bailian.sharesKey(Ability.Image))

        val kling = Vendors.byId("kling")!!
        assertFalse("a media-only vendor shares nothing", kling.sharesKey(Ability.Video))
    }

    @Test
    fun aSavedProviderResolvesToItsCatalogueEntry() {
        val byUrl = Vendors.of(StoredProvider("My OpenAI", "https://api.openai.com/v1/", "k", listOf("gpt-5")))
        assertEquals("openai", byUrl?.id)
        val byHost = Vendors.of(StoredProvider("Anthropic work", "https://api.anthropic.com/v1", "k", listOf("c")))
        assertEquals("anthropic", byHost?.id)
        // A relay is never guessed onto a vendor: the pages keep its own data.
        assertNull(Vendors.of(StoredProvider("Relay", "https://relay.example.com/v1", "k", listOf("m"))))
    }

    @Test
    fun modelsForReturnsTheDocumentedIdsPerAbility() {
        val openAi = Vendors.byId("openai")!!
        assertEquals(openAi.imageModels, Vendors.modelsFor(openAi, Ability.Image))
        assertEquals(openAi.videoModels, Vendors.modelsFor(openAi, Ability.Video))
        assertTrue("chat ids are not invented here", Vendors.modelsFor(openAi, Ability.Chat).isEmpty())
    }

    @Test
    fun filtersMapToTheAbilitiesThePagesAsk() {
        assertEquals(VendorFilter.All, VendorFilter.of(null))
        assertEquals(VendorFilter.Image, VendorFilter.of(Ability.Image))
        assertEquals(VendorFilter.Video, VendorFilter.of(Ability.Video))
        assertEquals(VendorFilter.Search, VendorFilter.of(Ability.Search))
        assertEquals(VendorFilter.Voice, VendorFilter.of(Ability.Listen))
        assertEquals(VendorFilter.Voice, VendorFilter.of(Ability.Speak))
        assertEquals(VendorFilter.Chat, VendorFilter.of(Ability.Chat))
        assertTrue("voice covers listen and speak", VendorFilter.Voice.abilities.containsAll(listOf(Ability.Listen, Ability.Speak)))
    }
}