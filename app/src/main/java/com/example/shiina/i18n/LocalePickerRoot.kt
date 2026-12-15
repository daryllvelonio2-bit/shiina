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
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import java.util.Locale

/**
 * P232 — locale picker root. Lists ONLY locales with a real
 * `res/values-<lang>` directory (see [ShippedLocales]: today that is the
 * default `values/` = English only), plus the [AppLanguage.SYSTEM] entry
 * that follows the device locale. Every other [AppLanguage] is shown in a
 * separate, clearly-labelled "saved for when translations land" group —
 * the same honesty contract `settings2/LanguageRoot.kt` already uses — so
 * the picker never implies a translation exists.
 *
 * Language choice persists through the public SettingsPrefs setters via
 * [AppLanguage.save]; clock-format choice persists through [I18nPrefs]
 * (`filesDir/i18n/prefs.json`) because no SettingsPrefs clock getter
 * exists. Applying a picked locale to the process (`applyLanguage` in
 * `settings/LanguagePicker.kt`) is intentionally NOT done here — this
 * root records choices and says so in [FooterNote].
 *
 * RTL note (no fake claim): only Arabic (`ar`) among the offered tags is
 * right-to-left, and it is not shipped, so no RTL layout is exercised by
 * this picker today. When a `values-ar` folder lands, Android mirrors
 * layouts automatically for `ar` locales; the strings in this file are
 * hardcoded English like the rest of the app (see [StringsAudit]) and
 * would need migrating before any RTL claim could be tested.
 */
@Composable
fun LocalePickerRoot(onBack: () -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val layoutDirection = LocalLayoutDirection.current
    var selected by remember(context) { mutableStateOf(AppLanguage.current(context)) }
    var clockFormat by remember(context) { mutableStateOf(I18nPrefs.getClockFormat(context)) }
    var note by remember { mutableStateOf<String?>(null) }

    val shipped = remember { AppLanguage.entries.filter { ShippedLocales.isShipped(it.tag) } }
    val notShipped = remember {
        AppLanguage.entries.filter { it != AppLanguage.SYSTEM && !ShippedLocales.isShipped(it.tag) }
    }
    val sampleLocale = remember(selected) {
        if (selected.tag.isNotBlank()) Locale.forLanguageTag(selected.tag)
        else Locale.getDefault()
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
                    "Shiina has no shipped RTL translation, so this is the platform mirroring the existing English strings.",
                style = ShiinaType.Caption, color = c.ink2,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        GroupLabel("Available on this build")
        GroupCard {
            // System default first: resolves through SettingsPrefs.getLanguageTag.
            RadioRow(
                title = AppLanguage.SYSTEM.label,
                subtitle = "Currently: ${systemTag(context)}",
                selected = selected == AppLanguage.SYSTEM,
            ) {
                selected = AppLanguage.SYSTEM
                AppLanguage.save(context, AppLanguage.SYSTEM)
                note = "Language: system default (currently ${systemTag(context)})."
            }
            shipped.forEach { language ->
                RadioRow(
                    title = language.label,
                    subtitle = language.tag,
                    selected = selected == language,
                ) {
                    selected = language
                    AppLanguage.save(context, language)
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
                    ) {
                        selected = language
                        AppLanguage.save(context, language)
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
                    subtitle = "${format.format(System.currentTimeMillis(), sampleLocale)}" +
                        if (format.pattern.isNotBlank()) " (${format.pattern})" else "",
                    selected = clockFormat == format,
                ) {
                    clockFormat = format
                    val saved = I18nPrefs.setClockFormat(context, format)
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
                "This page records the choices — the existing Language & appearance page applies the locale to the running app.",
        )
    }
}
