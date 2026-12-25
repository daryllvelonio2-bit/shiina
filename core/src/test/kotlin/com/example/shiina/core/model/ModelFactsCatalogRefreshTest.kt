package com.example.shiina.core.model

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.time.Instant

class ModelFactsCatalogRefreshTest {
    private val catalog = """{"providers":{"https://api.openai.com/v1":{"remote-model":{"c":777,"v":true,"t":true,"o":999}}}}"""

    @Test fun refreshInstallsValidCatalogCachesItAndHonoursMaxAge() = runTest {
        val server = MockWebServer()
        server.start()
        val dir = Files.createTempDirectory("facts-cache").toFile()
        val cache = File(dir, "models/catalog.json")
        var time = Instant.parse("2026-12-24T00:00:00Z")
        try {
            val refresh = ModelFactsCatalogRefresh(OkHttpClient(), cache, now = { time }, maxAge = Duration.ofHours(6))
            server.enqueue(MockResponse().setResponseCode(200).setBody(catalog))
            val url = server.url("/catalog.json").toString()
            assertTrue(refresh.refresh(url))
            assertEquals(1, server.requestCount)
            assertTrue(cache.isFile)
            assertEquals(999, ModelFacts.outputTokens("https://api.openai.com/v1", "remote-model"))

            // Within maxAge: no network request, no reinstall.
            time = time.plus(Duration.ofHours(1))
            assertFalse(refresh.refresh(url))
            assertEquals(1, server.requestCount)

            // Past maxAge: a failed/invalid refresh keeps the active facts and cached copy.
            time = time.plus(Duration.ofHours(6))
            server.enqueue(MockResponse().setResponseCode(500).setBody("oops"))
            assertFalse(refresh.refresh(url))
            assertEquals(2, server.requestCount)
            assertTrue(ModelFacts.usingInstalledCatalog)
            server.enqueue(MockResponse().setResponseCode(200).setBody("not-json"))
            assertFalse(refresh.refresh(url, force = true))
            assertEquals(999, ModelFacts.outputTokens("https://api.openai.com/v1", "remote-model"))

            // A fresh process can install the saved copy without touching the network.
            ModelFacts.clearInstalledCatalog()
            assertFalse(ModelFacts.usingInstalledCatalog)
            val restored = ModelFactsCatalogRefresh(OkHttpClient(), cache)
            assertTrue(restored.loadCached())
            assertEquals(777, ModelFacts.fill("https://api.openai.com/v1", ListedModel("remote-model")).contextTokens)
        } finally {
            ModelFacts.clearInstalledCatalog()
            server.shutdown()
            dir.deleteRecursively()
        }
    }
}
