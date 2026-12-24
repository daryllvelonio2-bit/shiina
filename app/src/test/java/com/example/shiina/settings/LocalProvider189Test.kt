package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LocalProvider189Test {
    @Test fun localPresetDefaults() {
        assertEquals(ProviderModelFactory.KIND_LOCAL, ProviderModelFactory.inferKind("Local / On-device", "http://127.0.0.1:11434/v1"))
        assertEquals("http://127.0.0.1:11434/v1", ProviderModelFactory.defaultBaseUrlForKind(ProviderModelFactory.KIND_LOCAL))
        assertEquals("llama3.1", ProviderModelFactory.defaultModelFor(ProviderModelFactory.KIND_LOCAL))
        assertTrue(ProviderModelFactory.defaultModelsForKind(ProviderModelFactory.KIND_LOCAL).contains("llama3.1"))
    }

    @Test fun localProviderIsKeylessAndLoopback() {
        val p = ProviderModelFactory.localProvider()
        assertTrue(ProviderModelFactory.isLocalProvider(p))
        assertEquals("", p.apiKey)
        assertEquals(ProviderModelFactory.LOCAL_TRANSPORT_LOOPBACK, ProviderModelFactory.localTransportOf(p))
        assertTrue(ProviderModelFactory.localTransportAvailable(ProviderModelFactory.LOCAL_TRANSPORT_LOOPBACK))
        assertFalse(ProviderModelFactory.localTransportAvailable(ProviderModelFactory.LOCAL_TRANSPORT_SANDBOX))
    }

    @Test fun sandboxTransportRefusesHonestly() {
        val p = ProviderModelFactory.localProvider().copy(kind = ProviderModelFactory.LOCAL_TRANSPORT_SANDBOX)
        assertEquals(ProviderModelFactory.LOCAL_TRANSPORT_SANDBOX, ProviderModelFactory.localTransportOf(p))
        try {
            ProviderModelFactory.build(p, "llama3.1")
            fail("sandbox transport must refuse: no runtime is bundled")
        } catch (e: ProviderModelFactory.LocalRuntimeUnavailable) {
            assertEquals(ProviderModelFactory.LOCAL_TRANSPORT_SANDBOX, e.transport)
        }
    }

    @Test fun vendorCatalogListsLocal() {
        assertTrue(VENDOR_CATALOG.any { it.kind == ProviderModelFactory.KIND_LOCAL })
    }

    @Test fun vendorAbilitiesListsLocalKeyless() {
        val local = Vendors.byName(ProviderModelFactory.LOCAL_PROVIDER_NAME)
        assertEquals("local", local?.id)
        assertTrue(local!!.chatUrls.isNotEmpty())
        assertEquals(ProviderModelFactory.KIND_LOCAL, local.kind)
        assertTrue(local.can(Ability.Chat))
        assertTrue(Vendors.all.any { it.id == "local" })
    }

    @Test fun localKindInferredFromLoopbackUrls() {
        assertEquals(
            ProviderModelFactory.KIND_LOCAL,
            ProviderModelFactory.inferKind("anything", "http://localhost:11434/v1"),
        )
        assertEquals(
            ProviderModelFactory.KIND_LOCAL,
            ProviderModelFactory.inferKind("anything", "http://127.0.0.1:11434/v1"),
        )
        assertEquals(
            ProviderModelFactory.KIND_LOCAL,
            vendorKindFor(ProviderModelFactory.LOCAL_PROVIDER_NAME),
        )
    }

    @Test fun loopbackBuildIsLocalChatModelWithoutTools() {
        val p = ProviderModelFactory.localProvider()
        val model = ProviderModelFactory.build(p, "llama3.1")
        assertEquals("llama3.1", model.name)
        assertFalse(model.capabilities.toolCalls)
        assertEquals(0, model.capabilities.maxImages)
    }

    @Test fun reasoningEffortBuildFallsBackToCompatAdapter() {
        val p = ProviderModelFactory.localProvider(model = "qwen2.5")
        val model = ProviderModelFactory.build(p, "qwen2.5", reasoningEffort = "medium")
        assertEquals("qwen2.5", model.name)
        assertEquals(p.name, model.providerName)
    }

    @Test fun probeReasonSurfacesLocalTransportText() {
        val e = com.example.shiina.core.model.LocalLlmTransport.LocalTransportException(
            "Could not reach the local server at http://127.0.0.1:11434/v1/chat/completions.",
        )
        assertTrue(ProviderModelFactory.probeReason(e).contains("local server"))
    }

    @Test fun transportParsesCompatModelIds() {
        val t = com.example.shiina.core.model.LocalLlmTransport(
            http = okhttp3.OkHttpClient(),
            baseUrl = ProviderModelFactory.LOCAL_BASE_URL,
        )
        assertEquals(
            listOf("llama3.1", "qwen2.5"),
            t.parseModelIds("""{"data":[{"id":"llama3.1"},{"id":"qwen2.5"},{"id":"llama3.1"}]}"""),
        )
        assertEquals(emptyList<String>(), t.parseModelIds("""{"nope":1}"""))
        assertEquals(emptyList<String>(), t.parseModelIds("not json"))
    }

    @Test fun transportPrefersOllamaNativeOnlyOnDefaultLoopback() {
        val ollama = com.example.shiina.core.model.LocalLlmTransport(
            http = okhttp3.OkHttpClient(),
            baseUrl = "http://127.0.0.1:11434/v1",
        )
        assertTrue(ollama.prefersOllamaNative)
        val llamaCpp = com.example.shiina.core.model.LocalLlmTransport(
            http = okhttp3.OkHttpClient(),
            baseUrl = "http://127.0.0.1:8080/v1",
        )
        assertFalse(llamaCpp.prefersOllamaNative)
    }

    @Test fun wireMessagesKeepSystemAndDropBlanks() {
        val t = com.example.shiina.core.model.LocalLlmTransport(
            http = okhttp3.OkHttpClient(),
            baseUrl = ProviderModelFactory.LOCAL_BASE_URL,
        )
        val wire = t.wireMessages(
            "be brief",
            listOf(
                com.example.shiina.core.model.Message(
                    com.example.shiina.core.model.Role.User,
                    listOf(com.example.shiina.core.model.Part.Text("hi")),
                    com.example.shiina.core.model.Author.User,
                ),
                com.example.shiina.core.model.Message(
                    com.example.shiina.core.model.Role.Assistant,
                    listOf(com.example.shiina.core.model.Part.Text("   ")),
                    com.example.shiina.core.model.Author.Shiina,
                ),
            ),
        )
        assertEquals(listOf("system" to "be brief", "user" to "hi"), wire)
    }
}
