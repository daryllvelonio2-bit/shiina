package com.example.shiina.settings2

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.settings.languageChoices
import com.example.shiina.settings.languageLabelForTag
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * P227 Language destination — NEW settings2 root.
 *
 * On disk (`ls app/src/main/res`) there are only `values/` (default) and
 * `values-night/` — no `values-<lang>` folder exists in this repo, which is
 * exactly what the existing picker already documents
 * (`settings/LanguagePicker.kt:31`: "There is only a default `values/` folder
 * today"). So this root lists the locales the app actually ships resources
 * for — the default (English) only — plus that honest fact, and persists the
 * pick through the public [SettingsPrefs] setter that exists today
 * (`setLanguageTag`, `SettingsPrefs.kt:178`), reusing the public
 * [languageChoices] list so the offered tags agree with the existing
 * `LanguagePickerPage` instead of forking them. Picks outside the shipped
 * set are saved for when translations land, and the page says so; applying a
 * locale to the process (`applyLanguage`) stays the existing picker's job —
 * this root changes the persisted choice only, and says that too.
 */
private val SHIPPED_LOCALE_TAGS = listOf("en")

@Composable
fun LanguageRoot(onBack: () -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val choices = remember { languageChoices() }
    var selected by remember(context) { mutableStateOf(SettingsPrefs.getLanguageTag(context)) }
    var note by remember { mutableStateOf<String?>(null) }

    PlainPage(title = "Language", onBack = onBack) {
        Text(
            "Shiina ships resources in ${SHIPPED_LOCALE_TAGS.joinToString(", ")} only (res/values). " +
                "Other choices are saved on this device and apply when translations land.",
            style = ShiinaType.Caption, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        GroupCard {
            choices.forEachIndexed { idx, choice ->
                val shipped = choice.tag in SHIPPED_LOCALE_TAGS
                RadioRow(
                    title = if (shipped) choice.label else "${choice.label} — not shipped yet",
                    subtitle = choice.tag,
                    selected = selected.equals(choice.tag, ignoreCase = true),
                    plain = idx == 0,
                ) {
                    selected = choice.tag
                    SettingsPrefs.setLanguageTag(context, choice.tag)
                    SettingsPrefs.setLanguage(context, languageLabelForTag(choice.tag))
                    note = if (shipped) {
                        "Saved language: ${languageLabelForTag(choice.tag)}."
                    } else {
                        "Saved as ${languageLabelForTag(choice.tag)} for when translations land; Shiina still shows English today."
                    }
                }
            }
        }
        if (note != null) {
            Text(
                note!!, style = ShiinaType.Caption, color = c.ink2,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        FooterNote("Saved on this device. The existing Language & appearance page applies the locale; this page only records the choice.")
    }
}
