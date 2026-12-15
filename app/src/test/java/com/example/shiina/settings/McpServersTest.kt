package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure helpers on [McpServers]. The SharedPreferences halves
 * need Android, but the JSON codec, label and URL checks are pure and covered
 * here (same split as ProviderStoreTest / MemoryStoreTest).
 */
class McpServersTest {

    private fun server(id: String, name: String, url: String, enabled: Boolean = true) =
        McpServer(id, name, url, enabled)

    @Test
    fun jsonRoundTripPreservesAllFields() {
        val servers = listOf(
            server("a", "Filesystem", "http://localhost:3000"),
            server("b", "Search", "https://example.com/mcp", enabled = false),
        )

        assertEquals(servers, McpServers.fromJson(McpServers.toJson(servers)))
    }

    @Test
    fun toJsonOfEmptyListIsEmptyArray() {
        assertEquals("[]", McpServers.toJson(emptyList()))
        assertTrue(McpServers.fromJson(McpServers.toJson(emptyList())).isEmpty())
    }

    @Test
    fun fromJsonReturnsEmptyForNullOrGarbage() {
        assertTrue(McpServers.fromJson(null).isEmpty())
        assertTrue(McpServers.fromJson("").isEmpty())
        assertTrue(McpServers.fromJson("   ").isEmpty())
        assertTrue(McpServers.fromJson("not json").isEmpty())
        assertTrue(McpServers.fromJson("{bad json").isEmpty())
    }

    @Test
    fun fromJsonSkipsMalformedEntries() {
        val raw = """
            [
              {"id":"ok","name":"Good","url":"https://example.com","enabled":false},
              {"id":"","name":"Blank id","url":"https://example.com"},
              {"id":"no-name","url":"https://example.com"},
              {"id":"no-url","name":"No URL"},
              "not an object",
              7
            ]
        """.trimIndent()

        val parsed = McpServers.fromJson(raw)
        assertEquals(1, parsed.size)
        assertEquals(server("ok", "Good", "https://example.com", false), parsed.first())
    }

    @Test
    fun fromJsonDefaultsMissingEnabledToTrue() {
        val parsed = McpServers.fromJson("""[{"id":"x","name":"Bare","url":"http://host"}]""")

        assertEquals(listOf(server("x", "Bare", "http://host")), parsed)
    }

    @Test
    fun countLabelUsesCorrectPluralization() {
        assertEquals("0 servers", McpServers.countLabel(0))
        assertEquals("1 server", McpServers.countLabel(1))
        assertEquals("12 servers", McpServers.countLabel(12))
    }

    @Test
    fun validUrlAcceptsOnlyHttpAndHttps() {
        assertTrue(McpServers.validUrl("http://localhost:8080"))
        assertTrue(McpServers.validUrl("https://example.com/mcp"))
        assertTrue(McpServers.validUrl("HTTP://EXAMPLE.COM"))

        assertFalse(McpServers.validUrl(""))
        assertFalse(McpServers.validUrl("   "))
        assertFalse(McpServers.validUrl("example.com"))
        assertFalse(McpServers.validUrl("ftp://example.com"))
        assertFalse(McpServers.validUrl("javascript:alert(1)"))
        assertFalse(McpServers.validUrl("http://"))
    }
}
