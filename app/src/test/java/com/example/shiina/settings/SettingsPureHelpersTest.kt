package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure settings helpers behind the A-items: accent swatch
 * contrast (A31), channel summary from stored state (A26), vendor directory
 * driven by factory kinds (A32/A33), and the licenses list built from the
 * real declared dependencies (A36).
 */
class SettingsPureHelpersTest {

    // --- A31 accent swatch ---

    @Test
    fun swatchPicksTheVariantThatContrastsWithTheCard() {
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        val lightAccent = 0xFF4488FF.toInt()
        val darkAccent = 0xFF99BBFF.toInt()
        // On a white card the darker/light variant must win; on black, the lighter one.
        assertEquals(lightAccent, accentSwatchArgb(white, lightAccent, darkAccent))
        assertEquals(darkAccent, accentSwatchArgb(black, lightAccent, darkAccent))
    }

    @Test
    fun contrastRatioOfIdenticalColorsIsOne() {
        assertEquals(1.0, contrastRatio(0xFF112233.toInt(), 0xFF112233.toInt()), 0.0001)
    }

    @Test
    fun relativeLuminanceOrdersBlackWhite() {
        assertEquals(0.0, relativeLuminance(0xFF000000.toInt()), 0.0001)
        assertEquals(1.0, relativeLuminance(0xFFFFFFFF.toInt()), 0.0001)
    }

    // --- A26 channels summary from real stored state ---

    @Test
    fun channelSummaryReflectsStoredConnections() {
        assertEquals("Not available yet", channelsSummary(emptyList()))
        assertEquals(
            "Not connected",
            channelsSummary(listOf(ChannelConnection("tg", "Telegram", connected = false))),
        )
        assertEquals(
            "+639171234567",
            channelsSummary(
                listOf(ChannelConnection("tg", "Telegram", connected = true, account = "+639171234567")),
            ),
        )
        assertEquals(
            "Connected",
            channelsSummary(listOf(ChannelConnection("tg", "Telegram", connected = true))),
        )
        assertEquals(
            "2 connected",
            channelsSummary(
                listOf(
                    ChannelConnection("tg", "Telegram", connected = true, account = "a"),
                    ChannelConnection("dc", "Discord", connected = true, account = "b"),
                ),
            ),
        )
    }

    // --- A32/A33 vendor directory ---

    @Test
    fun vendorCatalogIsDrivenByFactoryKindsAndHasNoAccountSignIn() {
        assertTrue(VENDOR_CATALOG.isNotEmpty())
        // Every entry's "Can do" line comes from the factory, not a literal.
        for (entry in VENDOR_CATALOG) {
            assertEquals(
                "Can do: ${ProviderModelFactory.canDoFor(entry.name, entry.baseUrl, entry.kind)}",
                entry.canDoLine,
            )
            assertEquals(
                ProviderModelFactory.defaultBaseUrlForKind(entry.kind),
                entry.baseUrl,
            )
        }
        // A33: no account sign-in row masquerading as a vendor.
        assertTrue(VENDOR_CATALOG.none { it.name.contains("Sign in", ignoreCase = true) })
        assertEquals(ProviderModelFactory.KIND_OPENAI_COMPAT, vendorKindFor("Custom endpoint"))
        assertEquals(ProviderModelFactory.KIND_ANTHROPIC, vendorKindFor("Anthropic"))
    }

    // --- A36 licenses from the real dependency list ---

    @Test
    fun licensesCoverRuntimeAndGroupByScope() {
        val groups = licenseGroups()
        assertTrue(groups.isNotEmpty())
        val names = SHIINA_LICENSES.map { it.name }
        assertTrue(names.contains("Kotlin standard library"))
        assertTrue(names.contains("OkHttp"))
        assertTrue(names.contains("Apache Commons Compress"))
        // Every grouped entry keeps its scope label non-blank.
        for ((scope, entries) in groups) {
            assertTrue(scope.label.isNotBlank())
            assertTrue(entries.isNotEmpty())
        }
        // Detail is the licence, plus the note when one exists.
        assertEquals("Apache-2.0", licenseDetail(SHIINA_LICENSES.first()))
        val noted = SHIINA_LICENSES.first { it.note != null }
        assertTrue(licenseDetail(noted).startsWith(noted.license))
        assertTrue(licenseDetail(noted).contains(noted.note!!))
    }

    // --- #78 proxy row value: credential-free display ---

    @Test
    fun proxyRowValueHidesCredentialsAndNeverShowsRaw() {
        assertEquals("Not set", proxyRowValue(null))
        assertEquals("Not set", proxyRowValue(""))
        assertEquals("Not set", proxyRowValue("  "))
        // No credentials: shown as scheme://host:port.
        assertEquals("http://proxy.local:8080", proxyRowValue("http://proxy.local:8080"))
        // Embedded credentials are stripped (ProxyAddress.display).
        assertEquals(
            "http://proxy.local:8080",
            proxyRowValue("http://user:s3cret@proxy.local:8080"),
        )
        assertEquals(
            "socks5://proxy.local:1080",
            proxyRowValue("socks5://user:s3cret@proxy.local:1080"),
        )
        // Unparseable stored text (pre-validation legacy) never shows raw.
        assertEquals("Invalid address", proxyRowValue("not a proxy"))
        assertEquals("Invalid address", proxyRowValue("http://user:s3cret@host"))
    }
}
