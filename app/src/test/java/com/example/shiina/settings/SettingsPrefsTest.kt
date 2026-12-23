package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * JVM tests for the pure half of [SettingsPrefs]: JSON round-trip, defensive
 * defaults, value normalization and the usage label. The SharedPreferences
 * accessors need Android; everything tested here does not.
 *
 * #82 note: [SettingsSnapshot.floatingCapsule] is a mirror of the canonical
 * capsule prefs (see [SettingsPrefs.getFloatingCapsule]). The JSON field
 * stays so backup/restore and old documents round-trip; the Context-bound
 * delegate is Android-bound, so only the pure mirror contract is asserted
 * here (field round-trips through toJson/fromJson, never dropped).
 */
class SettingsPrefsTest {

    @Test
    fun roundTripPreservesEveryField() {
        val s = SettingsSnapshot(
            webSearch = "Provider",
            floatingCapsule = true,
            defaultHeader = false,
            connectComputer = true,
            readNotifications = true,
            language = "Español",
            personaName = "Shiina",
            personaText = "Be concise and warm",
            visionChoice = "None",
            lightModel = "gpt-5-mini",
            decisionModel = "gpt-5-mini",
            approvalMode = "Auto",
            imageModel = "gpt-image-1",
            videoModel = "runway-gen3",
            ttsModel = "gpt-4o-mini-tts",
            operatingPace = "Careful",
            networkProxy = "http://proxy.local:8080",
            developerOptions = true,
            tokenCalls = 3,
            tokenTotal = 1204,
        )

        assertEquals(s, fromJson(toJson(s)))
    }

    @Test
    fun roundTripKeepsDefaultsWhenFieldsAreOmitted() {
        val s = SettingsSnapshot(
            webSearch = "Off",
            floatingCapsule = false,
            defaultHeader = true,
            connectComputer = false,
            readNotifications = false,
            language = "English",
            personaName = "Default",
            personaText = "",
            visionChoice = "Use main model",
            imageModel = null,
            videoModel = null,
            operatingPace = "Standard",
            networkProxy = null,
            developerOptions = false,
            tokenCalls = 0,
            tokenTotal = 0,
        )

        assertEquals(s, fromJson(toJson(s)))
    }

    @Test
    fun nullBlankAndGarbageJsonFallBackToDefaults() {
        val defaults = SettingsSnapshot()
        assertEquals(defaults, fromJson(null))
        assertEquals(defaults, fromJson(""))
        assertEquals(defaults, fromJson("   "))
        assertEquals(defaults, fromJson("not json"))
        assertEquals(defaults, fromJson("{"))
    }

    @Test
    fun badAndMissingFieldValuesFallBackToDefaults() {
        val raw = """
            {
              "webSearch": "bogus",
              "operatingPace": "weird",
              "floatingCapsule": "yes",
              "defaultHeader": "yes",
              "language": "",
              "tokenCalls": "oops",
              "tokenTotal": -9
            }
        """.trimIndent()
        val s = fromJson(raw)

        assertEquals("Off", s.webSearch)
        assertEquals("Standard", s.operatingPace)
        assertEquals(false, s.floatingCapsule)
        assertEquals(true, s.defaultHeader)
        assertEquals("English", s.language)
        assertEquals("Default", s.personaName)
        assertEquals("", s.personaText)
        assertEquals("Use main model", s.visionChoice)
        assertEquals(null, s.lightModel)
        assertEquals(null, s.decisionModel)
        assertEquals("Ask", s.approvalMode)
        assertEquals(null, s.imageModel)
        assertEquals(null, s.videoModel)
        assertEquals(null, s.ttsModel)
        assertEquals(null, s.networkProxy)
        assertEquals(0, s.tokenCalls)
        assertEquals(0, s.tokenTotal)
    }

    @Test
    fun floatingCapsuleMirrorRoundTripsAndDefaultsOff() {
        // #82: the JSON mirror field still round-trips (backup compat) and
        // still defaults off when absent/garbled; the canonical value is
        // capsule prefs, reached only through the Context delegate.
        assertEquals(true, fromJson(toJson(SettingsSnapshot(floatingCapsule = true))).floatingCapsule)
        assertEquals(false, fromJson(toJson(SettingsSnapshot(floatingCapsule = false))).floatingCapsule)
        assertEquals(false, SettingsSnapshot().floatingCapsule)
    }

    @Test
    fun normalizeWebSearchAcceptsAllowedValuesAndFallsBack() {
        assertEquals("Off", normalizeWebSearch("Off"))
        assertEquals("Built-in", normalizeWebSearch("Built-in"))
        assertEquals("Provider", normalizeWebSearch("Provider"))
        assertEquals("Built-in", normalizeWebSearch(" built-in "))
        assertEquals("Off", normalizeWebSearch(""))
        assertEquals("Off", normalizeWebSearch("bogus"))
    }

    @Test
    fun normalizePaceAcceptsAllowedValuesAndFallsBack() {
        assertEquals("Standard", normalizePace("Standard"))
        assertEquals("Careful", normalizePace("Careful"))
        assertEquals("Slow", normalizePace("Slow"))
        assertEquals("Slow", normalizePace(" slow "))
        assertEquals("Standard", normalizePace(""))
        assertEquals("Standard", normalizePace("bogus"))
    }

    @Test
    fun normalizeApprovalModeAcceptsAllowedValuesAndFallsBackToAsk() {
        assertEquals("Ask", normalizeApprovalMode("Ask"))
        assertEquals("Auto", normalizeApprovalMode("Auto"))
        assertEquals("Auto", normalizeApprovalMode(" auto "))
        assertEquals("Ask", normalizeApprovalMode(""))
        assertEquals("Ask", normalizeApprovalMode("bogus"))
    }

    @Test
    fun usageLabelFormatsWithThousandsSeparator() {
        assertEquals("3 calls · 1,204 tokens", usageLabel(3, 1204))
        assertEquals("0 calls · 0 tokens", usageLabel(0, 0))
        assertEquals("1,000 calls · 12,345 tokens", usageLabel(1000, 12345))
    }
}
