package com.example.shiina.i18n

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import java.util.Locale

/**
 * P232 — locale picker root (mounted from settings/LanguagePicker.kt's
 * LanguagePickerPage "all languages" path). Lists ONLY locales with a real
 * `res/values-<lang>` directory (see [ShippedLocales]: today `values/` = en
 * plus `values-fil` / `values-ar` / `values-fa` owned-surface subsets), plus
 * the [AppLanguage.SYSTEM] entry that follows the device locale. Every other
 * [AppLanguage] is shown in a separate, clearly-labelled "saved for when
 * translations land" group — so the picker never implies a full translation
 * exists where only a subset (or nothing) ships.
 *
 * Language choice persists through the public SettingsPrefs setters
 * ([SettingsPrefs.setLanguageTag] / [SettingsPrefs.setLanguage]); clock-format
 * choice persists through [I18nPrefs]
 * (`filesDir/i18n/prefs.json`) because no SettingsPrefs clock getter
 * exists. Applying a picked locale here is intentionally NOT done: this
 * root records choices only. The settings LanguagePickerPage additionally
 * calls `applyLanguage` (settings/LanguagePicker.kt: Locale.setDefault +
 * recreate), which does not switch resource qualifiers without a
 * configuration wrap in MainActivity — blocked-host, see [FooterNote].
 *
 * RTL note (no fake claim): `ar`/`fa` subsets ARE shipped, so Android mirrors
 * layouts for those locales; but the strings in this file are hardcoded
 * English like most of the app (see [StringsAudit]), so an RTL rendering of
 * this picker shows mirrored English text — the page says exactly that
 * instead of claiming a translation.
 */
@Composable
fun LocalePickerRoot(onBack: () -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val layoutDirection = LocalLayoutDirection.current
    var selected by remember(context) { mutableStateOf(AppLanguage.fromTag(SettingsPrefs.getLanguageTag(context))) }
    var clockFormat by remember(context) { mutableStateOf(I18nPrefs.loadClockFormat(context.filesDir)) }
    var note by remember { mutableStateOf<String?>(null) }

    val shipped = remember { AppLanguage.entries.filter { ShippedLocales.isShipped(it.tag) } }
    val notShipped = remember {
        AppLanguage.entries.filter { it != AppLanguage.SYSTEM && !ShippedLocales.isShipped(it.tag) }
    }
    val sampleLocale = remember(selected) {
        if (selected.tag.isNotBlank()) Locale.forLanguageTag(selected.tag)
        else Locale.getDefault()
    }
    // IMP-006: ClockFormat.format allocates a SimpleDateFormat (+ locale
    // pattern reshape) per call; the picker called it per format per
    // recomposition. Format the three samples once per (locale, 12/24h)
    // and reuse the strings.
    val uses24Hour = remember(context) { android.text.format.DateFormat.is24HourFormat(context) }
    val sampleEpochMs = remember(sampleLocale) { System.currentTimeMillis() }
    val sampleByFormat = remember(sampleLocale, uses24Hour, sampleEpochMs) {
        ClockFormat.entries.associateWith { format ->
            format.format(sampleEpochMs, sampleLocale, uses24Hour)
        }
    }

    PlainPage(title = "Language & clock", onBack = onBack) {
        Text(
            ShippedLocales.ENGLISH_FALLBACK_NOTE,
            style = ShiinaType.Caption, color = c.ink3,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        if (layoutDirection == LayoutDirection.Rtl) {
            Text(
                "This screen is currently rendering right-to-left because the device locale is an RTL language. " +
                    "Shiina ships ar/fa subsets for owned surfaces only, and this picker's strings are hardcoded English, " +
                    "so this is the platform mirroring the existing English strings — not a shipped translation of this screen.",
                style = ShiinaType.Caption, color = c.ink2,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        GroupLabel("Available on this build")
        GroupCard {
            // System default first: resolves through SettingsPrefs.getLanguageTag.
            RadioRow(
                title = AppLanguage.SYSTEM.label,
                subtitle = "Currently: ${Locale.getDefault().toLanguageTag()}",
                selected = selected == AppLanguage.SYSTEM,
                plain = true,
                first = true,
            ) {
                selected = AppLanguage.SYSTEM
                SettingsPrefs.setLanguageTag(context, "")
                SettingsPrefs.setLanguage(context, AppLanguage.SYSTEM.label)
                note = "Language: system default (currently ${Locale.getDefault().toLanguageTag()})."
            }
            shipped.forEach { language ->
                RadioRow(
                    title = language.label,
                    subtitle = language.tag,
                    selected = selected == language,
                    plain = true,
                    first = false,
                ) {
                    selected = language
                    SettingsPrefs.setLanguageTag(context, language.tag)
                    SettingsPrefs.setLanguage(context, language.label)
                    note = "Saved language: ${language.label}."
                }
            }
        }
        if (notShipped.isNotEmpty()) {
            GroupLabel("Saved for when translations land")
            GroupCard {
                notShipped.forEach { language ->
                    val rtlSuffix = if (language.isRtl) " · RTL language, not shipped" else ""
                    RadioRow(
                        title = "${language.label} — not shipped yet",
                        subtitle = "${language.tag}$rtlSuffix",
                        selected = selected == language,
                        enabled = true,
                        plain = true,
                        first = false,
                    ) {
                        selected = language
                        SettingsPrefs.setLanguageTag(context, language.tag)
                        SettingsPrefs.setLanguage(context, language.label)
                        note = "Saved as ${language.label} for when translations land; Shiina still shows English today."
                    }
                }
            }
        }
        GroupLabel("Clock format")
        GroupCard {
            ClockFormat.entries.forEach { format ->
                RadioRow(
                    title = format.label,
                    subtitle = sampleByFormat[format].orEmpty(),
                    selected = clockFormat == format,
                    plain = true,
                    first = false,
                ) {
                    clockFormat = format
                    val saved = I18nPrefs.save(context.filesDir, selected.tag.takeIf { it.isNotBlank() }, format)
                    note = if (saved) {
                        "Clock format saved: ${format.label}."
                    } else {
                        "Clock format could not be saved (filesDir/i18n/prefs.json write failed)."
                    }
                }
            }
        }
        if (note != null) {
            Text(
                note!!, style = ShiinaType.Caption, color = c.ink2,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
        FooterNote(
            "Language is saved through SettingsPrefs; clock format is saved in filesDir/i18n/prefs.json because SettingsPrefs has no clock-format field. " +
                "This page only records the choices. The Language page's apply step (Locale.setDefault + recreate) does not switch shipped resource folders by itself — that needs the activity configuration wrap Shiina does not have yet, so picked languages may keep showing English resources until then.",
        )
    }
}
