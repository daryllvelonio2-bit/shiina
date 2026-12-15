package com.example.shiina.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Locale

/**
 * JVM tests for the pure halves of the i18n package (P232):
 * [AppLanguage.fromTag], [ClockFormat.fromId]/effectivePattern/format,
 * the shipped-locale facts in [ShippedLocales], and
 * [StringsAudit]'s filesystem scan over a temp source tree.
 *
 * Android-bound pieces are harness-only: [AppLanguage.isRtl] calls
 * `android.text.TextUtils` (stubbed on the JVM), `AppLanguage.current/save`
 * go through SettingsPrefs/SharedPreferences, and [I18nPrefs] reads
 * filesDir. `java.text` date formatting is real JVM API, so
 * [ClockFormat.format] with an explicit UTC default-zone pin... note the
 * implementation formats in the JVM default zone; tests therefore pin
 * `TimeZone.setDefault(UTC)` around the format calls and restore it.
 */
class AppLanguageTest {

    @Test
    fun fromTagMatchesExactThenPrimaryElseSystem() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag(null))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag(""))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag("   "))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromTag("en"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromTag("EN"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromTag("en-US"))
        assertEquals(AppLanguage.FILIPINO, AppLanguage.fromTag("fil"))
        assertEquals(AppLanguage.SPANISH, AppLanguage.fromTag("es-ES"))
        assertEquals(AppLanguage.CHINESE_SIMPLIFIED, AppLanguage.fromTag("zh-Hans"))
        assertEquals(AppLanguage.CHINESE_TRADITIONAL, AppLanguage.fromTag("zh-Hant"))
        assertEquals(AppLanguage.CHINESE_SIMPLIFIED, AppLanguage.fromTag("zh"))
        assertEquals(AppLanguage.ARABIC, AppLanguage.fromTag("ar-EG"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag("xx-YY"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag("klingon"))
    }

    @Test
    fun languageEnumTagsAndLabelsAreStable() {
        assertEquals("", AppLanguage.SYSTEM.tag)
        assertEquals("System default", AppLanguage.SYSTEM.label)
        assertEquals("zh-Hans", AppLanguage.CHINESE_SIMPLIFIED.tag)
        assertEquals("简体中文", AppLanguage.CHINESE_SIMPLIFIED.label)
        assertEquals("Filipino", AppLanguage.FILIPINO.label)
        assertEquals("Tagalog", AppLanguage.TAGALOG.label)
    }

    @Test
    fun clockFormatFromIdIsCaseInsensitiveWithSystemFallback() {
        assertEquals(ClockFormat.SYSTEM, ClockFormat.fromId(null))
        assertEquals(ClockFormat.SYSTEM, ClockFormat.fromId(""))
        assertEquals(ClockFormat.SYSTEM, ClockFormat.fromId("bogus"))
        assertEquals(ClockFormat.SYSTEM, ClockFormat.fromId("system"))
        assertEquals(ClockFormat.H24, ClockFormat.fromId("h24"))
        assertEquals(ClockFormat.H24, ClockFormat.fromId(" H24 "))
        assertEquals(ClockFormat.H12, ClockFormat.fromId("h12"))
    }

    @Test
    fun clockFormatFixedPatternsIgnoreLocale() {
        assertEquals("HH:mm", ClockFormat.H24.effectivePattern(Locale.US))
        assertEquals("h:mm a", ClockFormat.H12.effectivePattern(Locale.GERMANY))
        assertEquals("", ClockFormat.SYSTEM.pattern)
        assertEquals("24-hour", ClockFormat.H24.label)
        assertEquals("12-hour", ClockFormat.H12.label)
    }

    @Test
    fun clockFormatFormatRendersInTheDefaultZone() {
        val previous = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
            // 1_700_000_000_000 ms = 2023-11-14T22:13:20Z.
            val at = 1_700_000_000_000L
            assertEquals("22:13", ClockFormat.H24.format(at, Locale.US))
            assertEquals("10:13 PM", ClockFormat.H12.format(at, Locale.US))
        } finally {
            java.util.TimeZone.setDefault(previous)
        }
    }

    // ------------------------------------------------------------ shipped list

    @Test
    fun shippedLocalesTodayAreEnglishOnly() {
        assertEquals(listOf("en"), ShippedLocales.shippedTags)
        assertTrue(ShippedLocales.isShipped("en"))
        assertTrue(ShippedLocales.isShipped("EN"))
        assertFalse(ShippedLocales.isShipped("fil"))
        assertFalse(ShippedLocales.isShipped("es"))
        assertFalse(ShippedLocales.isShipped(""))
        // The night variant is auditable data, never a shipped tag.
        assertEquals(2, ShippedLocales.shippedLocales.size)
        assertTrue(ShippedLocales.shippedLocales[1].isQualifierVariant)
        assertEquals("values-night", ShippedLocales.shippedLocales[1].dirName)
        assertTrue(ShippedLocales.ENGLISH_FALLBACK_NOTE.contains("English only"))
    }

    @Test
    fun enumerateResourceDirsClassifiesLocaleDirsVsQualifiers() {
        val res = Files.createTempDirectory("res-test").toFile()
        try {
            File(res, "values").mkdir()
            File(res, "values-night").mkdir()
            File(res, "values-fil").mkdir()
            File(res, "values-v26").mkdir()
            File(res, "drawable").mkdir()
            File(res, "values-stray-file").writeText("not a dir")

            val enumerated = ShippedLocales.enumerateResourceDirs(res)
            assertEquals(
                listOf("values", "values-fil", "values-night", "values-v26"),
                enumerated.map { it.dirName },
            )
            val byDir = enumerated.associateBy { it.dirName }
            assertEquals("en", byDir.getValue("values").tag)
            assertFalse(byDir.getValue("values").isQualifierVariant)
            assertEquals("fil", byDir.getValue("values-fil").tag)
            assertEquals("Filipino", byDir.getValue("values-fil").label)
            assertFalse(byDir.getValue("values-fil").isQualifierVariant)
            assertTrue(byDir.getValue("values-night").isQualifierVariant)
            assertTrue(byDir.getValue("values-v26").isQualifierVariant)
        } finally {
            res.deleteRecursively()
        }
    }

    @Test
    fun enumerateResourceDirsOfMissingRootIsEmpty() {
        assertTrue(ShippedLocales.enumerateResourceDirs(File("no-such-res-dir-xyz")).isEmpty())
    }
}
