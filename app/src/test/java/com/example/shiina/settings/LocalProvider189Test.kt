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
}
