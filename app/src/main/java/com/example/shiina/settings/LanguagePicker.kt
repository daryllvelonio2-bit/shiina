package com.example.shiina.settings

import android.content.Context
import com.example.shiina.setup.unwrapActivity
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
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import androidx.compose.material3.Text
import java.util.Locale

/**
 * Language choices (A28). The supported set is the union of the device locales
 * that carry a real resource qualifier for this app plus the languages the app
 * already ships strings/headings for. Shipped folders today: `values/` (en)
 * plus `values-fil` / `values-ar` / `values-fa` subsets — picking one of those
 * switches resources via the MainActivity configuration wrap (P226-A28);
 * picking any other language saves it and falls back to English per-string
 * until its folder lands.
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
 * Persists [tag] as the SettingsPrefs language tag and asks the host activity
 * to recreate; MainActivity.attachBaseContext then wraps the recreated
 * activity with a configuration for that tag, which is what actually switches
 * resources (P226-A28). AppCompat is NOT a dependency of this module (checked
 * `app/build.gradle.kts` — no `androidx.appcompat`), so
 * `AppCompatDelegate.setApplicationLocales` is unavailable. `Locale.setDefault`
 * is kept for process-default formatters (dates/numbers), but
 * `LocaleList.setDefault` is deliberately NOT used: it mutates the global list
 * and would fight the per-activity wrap. Returns true when a recreate was
 * requested; with no activity found the persisted tag still applies on the
 * next launch.
 */
fun applyLanguage(context: Context, tag: String): Boolean {
    val clean = tag.trim()
    val locale = runCatching { Locale.forLanguageTag(clean) }.getOrNull()
        ?: return false
    if (locale.language.isBlank()) return false
    SettingsPrefs.setLanguageTag(context, clean)
    Locale.setDefault(locale)
    // IMP-109: reuse the existing Context.unwrapActivity() walk (setup/)
    // rather than a bespoke cursor loop; it advances ctx = ctx.baseContext
    // so a wrapped context (e.g. attachBaseContext) cannot spin forever.
    // No Activity found: no-op beyond the persisted tag (applies next launch).
    val activity = context.unwrapActivity()
    return if (activity != null) {
        activity.recreate()
        true
    } else {
        false
    }
}

/**
 * The language picker content (checklist #65/#66): the explanatory caption,
 * the radio list of device-supported languages, the recreate hint, and the
 * "All languages & clock format" row. Emits plain column content with NO
 * `PlainPage` of its own, so it can sit inside another page's scroll column
 * (AppearancePage's Language group) without nesting two vertical scrolls —
 * the nesting that crashed when the picker page was composed inline there.
 *
 * State is hoisted: [selected]/[hint] are created by the caller (so an inline
 * mount keeps them across recomposition) and [onPick] is the single write
 * path. [onShowAll] reports the "all languages" row; the standalone page
 * swaps in `LocalePickerRoot` in place, the inline mount leaves the swap to
 * its host page. [cardModifier] lets the host page attach its deep-link
 * focus marker to the radio card.
 */
@Composable
fun LanguageSection(
    selected: String,
    onPick: (String) -> Unit,
    hint: String?,
    onShowAll: () -> Unit,
    cardModifier: Modifier = Modifier,
) {
    val c = LocalShiinaColors.current
    val choices = remember { languageChoices() }
    Text(
        "Picking a language switches Shiina's resources when the activity recreates (Filipino, Arabic and Persian ship subsets today; other languages fall back to English per-string until their folders land) and sets the locale used for speech and dates.",
        style = ShiinaType.Caption, color = c.ink3,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
    GroupCard(modifier = cardModifier) {
        choices.forEachIndexed { idx, choice ->
            RadioRow(
                choice.label, choice.tag,
                selected = selected.equals(choice.tag, ignoreCase = true),
                plain = true,
                first = idx == 0,
            ) { onPick(choice.tag) }
        }
    }
    if (hint != null) {
        Spacer(Modifier.height(8.dp))
        Text(hint!!, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(horizontal = 16.dp))
    }
    FooterNote("Saved on this device. Layout direction follows the language automatically (RTL languages mirror).")
    Spacer(Modifier.height(12.dp))
    GroupCard {
        ListRow("All languages & clock format", subtitle = "Shipped locales and clock format", chevron = true, first = true) { onShowAll() }
    }
}

/**
 * Real language picker (A28): lists the device-supported languages, persists
 * the pick in [SettingsPrefs] (bumping [SettingsState.language] so the home
 * row changes), applies it immediately via [applyLanguage], and shows the
 * honest recreate hint when no activity could be recreated from here.
 *
 * Checklist #65/#66: this standalone page is kept only as a thin host for
 * [LanguageSection]; the canonical mount is the Language group inside
 * AppearancePage (one "Language & appearance" page). Callers that still
 * route here (legacy aliases) should prefer AppearancePage.
 */
@Composable
fun LanguagePickerPage(state: SettingsState, onBack: () -> Unit) {
    val context = LocalContext.current
    var selected by remember { mutableStateOf(SettingsPrefs.getLanguageTag(context)) }
    var hint by remember { mutableStateOf<String?>(null) }
    var showAll by remember { mutableStateOf(false) }
    // IMP-073: system Back closes the inline locale picker instead of popping this page.
    androidx.activity.compose.BackHandler(enabled = showAll) { showAll = false }
    if (showAll) {
        com.example.shiina.i18n.LocalePickerRoot(onBack = { showAll = false })
        return
    }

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
        LanguageSection(selected, ::pick, hint, onShowAll = { showAll = true })
    }
}
