package com.example.shiina.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the P153 picker honesty helpers in `SpeechModels.kt`:
 * [vendorLanguageOptions] must only offer language tags the live vendor
 * protocols can actually send (via [VendorAsrRouting.languageOf]), and
 * [vendorKindLabel] must name the protocol [VendorAsrRouting.kindOf]
 * detects for a saved config. Pure routing/label logic only — no sockets,
 * no microphone, no Android UI.
 */
class SpeechModelLanguageTest {

    @Test
    fun languageOptionsOfferOnlyProtocolExpressibleTags() {
        val tags = vendorLanguageOptions().map { it.second }
        assertTrue(tags.contains(""))
        assertTrue(tags.contains("en-US"))
        assertTrue(tags.contains("zh-CN"))
        assertTrue(tags.contains("ja-JP"))
        assertTrue(tags.contains("ko-KR"))
        // Saved tags the AsrLanguage enum cannot express fall back to Auto
        // at listen time, so the picker must not present them as choices.
        assertFalse(tags.contains("tl-PH"))
        assertFalse(tags.contains("es-ES"))
        assertFalse(tags.contains("fr-FR"))
        assertFalse(tags.contains("de-DE"))
    }

    @Test
    fun everyOfferedNonEmptyOptionMapsToConcreteAsrLanguage() {
        vendorLanguageOptions().forEach { (_, tag) ->
            if (tag.isNotEmpty()) {
                assertEquals("tag $tag", false, VendorAsrRouting.languageOf(tag) == AsrLanguage.Auto)
            }
        }
    }

    @Test
    fun kindLabelNamesTheDetectedProtocol() {
        assertTrue(
            vendorKindLabel(VoicePrefs.VendorSttConfig(endpoint = "wss://dashscope.aliyuncs.com/api-ws/v1/inference"))
                .contains("Bailian"),
        )
        assertTrue(
            vendorKindLabel(VoicePrefs.VendorSttConfig(name = "My Doubao SR")).contains("Doubao"),
        )
        assertTrue(
            vendorKindLabel(VoicePrefs.VendorSttConfig(name = "Local", endpoint = "ws://192.168.1.5:10095"))
                .contains("Fun-ASR"),
        )
    }
}
