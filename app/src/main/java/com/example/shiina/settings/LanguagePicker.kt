package com.example.shiina.settings

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import androidx.compose.material3.Text
import java.util.Locale

/**
 * Language choices (A28). The supported set is the union of the device locales
 * that carry a real resource qualifier for this app plus the languages the app
 * already ships strings/headings for. There is only a default `values/` folder
 * today (English) — no `values-<lang>` folders exist — so the picker lists the
 * device locales Android ships, and the persisted choice is applied to the
 * process locale below; when a translation folder lands, it joins this set.
 */
private val SUPPORTED_LANGUAGE_TAGS: Set<String> = setOf(
    "en", "fil", "tl", "es", "zh", "zh-Hans", "zh-Hant", "ja", "ko", "ar", "hi",
    "id", "ms", "th", "vi", "fr", "de", "pt", "ru",
)

/** One offerable language: BCP-47 [tag] and its self-name in that language. */
data class LanguageChoice(val tag: String, val label: String)

/**
 * The languages offered in the picker: the supported set intersected with what
 * this device actually carries (`Locale.getAvailableLocales`), each labelled in
 * its own language, deduplicated by tag, sorted by label. Falls back to the
 * full supported set when the device reports nothing (never an empty picker).
 */
fun languageChoices(available: Array<Locale> = Locale.getAvailableLocales()): List<LanguageChoice> {
    val byTag = linkedMapOf<String, LanguageChoice>()
    available.forEach { locale ->
        val tag = locale.language.trim().lowercase()
        if (tag.isBlank() || tag !in SUPPORTED_LANGUAGE_TAGS) return@forEach
        val key = when (tag) {
            "zh" -> if (locale.script.equals("Hant", ignoreCase = true) || locale.country.equals("TW", ignoreCase = true)) "zh-Hant" else "zh-Hans"
            else -> tag
        }
        if (key !in byTag) {
            val display = Locale.forLanguageTag(key)
            byTag[key] = LanguageChoice(key, display.getDisplayLanguage(display).replaceFirstChar { it.uppercase() })
        }
    }
    SUPPORTED_LANGUAGE_TAGS.forEach { tag ->
        if (tag !in byTag) {
            val display = Locale.forLanguageTag(tag)
            byTag[tag] = LanguageChoice(tag, display.getDisplayLanguage(display).replaceFirstChar { it.uppercase() })
        }
    }
    // English first (the shipped strings), the rest alphabetical by self-name.
    return byTag.values.sortedWith(compareBy({ it.tag != "en" }, { it.label.lowercase() }))
}

/** Persisted display label for a stored tag, e.g. "fil-PH" → "Filipino" (else English). */
fun languageLabelForTag(tag: String?): String {
    val clean = tag?.trim().orEmpty()
    if (clean.isBlank() || clean.equals("en", ignoreCase = true)) return "English"
    val display = runCatching { Locale.forLanguageTag(clean) }.getOrNull() ?: return "English"
    return display.getDisplayLanguage(display).replaceFirstChar { it.uppercase() }.ifBlank { "English" }
}

/**
 * Applies [tag] to the process default locale. AppCompat is NOT a dependency of
 * this module (checked `app/build.gradle.kts` — no `androidx.appcompat`), so
 * `AppCompatDelegate.setApplicationLocales` is unavailable; this uses
 * `Locale.setDefault` + `LocaleList.setDefault` and asks the host activity to
 * recreate, which is the documented fallback path. Returns true when a
 * recreate was requested.
 */
fun applyLanguage(context: Context, tag: String): Boolean {
    val locale = runCatching { Locale.forLanguageTag(tag.trim()) }.getOrNull()
        ?: return false
    Locale.setDefault(locale)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
        LocaleList.setDefault(LocaleList(locale))
    }
    var activity: Activity? = context as? Activity
    while (activity == null) {
        val parent = (context as? android.content.ContextWrapper)?.baseContext ?: break
        activity = parent as? Activity
    }
    return if (activity != null) {
        activity.recreate()
        true
    } else {
        false
    }
}

/**
 * Real language picker (A28): lists the device-supported languages, persists
 * the pick in [SettingsPrefs] (bumping [SettingsState.language] so the home
 * row changes), applies it immediately via [applyLanguage], and shows the
 * honest recreate hint when no activity could be recreated from here.
 */
@Composable
fun LanguagePickerPage(state: SettingsState, onBack: () -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val choices = remember { languageChoices() }
    var selected by remember { mutableStateOf(SettingsPrefs.getLanguageTag(context)) }
    var hint by remember { mutableStateOf<String?>(null) }

    fun pick(tag: String) {
        selected = tag
        SettingsPrefs.setLanguageTag(context, tag)
        state.language = languageLabelForTag(tag)
        val recreated = applyLanguage(context, tag)
        hint = if (recreated) {
            "Language set to ${languageLabelForTag(tag)}."
        } else {
            "Language saved as ${languageLabelForTag(tag)}. Restart Shiina to apply it everywhere."
        }
    }

    PlainPage(title = "Language", onBack = onBack) {
        Text(
            "Shiina ships in English today; picking a language sets the device locale Shiina uses for speech and dates, and is kept for translations as they land.",
            style = ShiinaType.Caption, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        GroupCard {
            choices.forEachIndexed { idx, choice ->
                RadioRow(
                    choice.label, choice.tag,
                    selected = selected.equals(choice.tag, ignoreCase = true),
                    plain = idx == 0,
                ) { pick(choice.tag) }
            }
        }
        if (hint != null) {
            Spacer(Modifier.height(8.dp))
            Text(hint!!, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(horizontal = 16.dp))
        }
        FooterNote("Saved on this device. Layout direction follows the language automatically (RTL languages mirror).")
    }
}
