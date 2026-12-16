package com.example.shiina.i18n

import java.io.File
import java.util.Locale

/**
 * P232 — which locales Shiina actually ships resources for.
 *
 * Disk enumeration (wave 10E, `ls app/src/main/res`):
 * - `values/` — default resources (English).
 * - `values-fil/`, `values-ar/`, `values-fa/` — added wave 10E with the
 *   owned-surface subset (settings/about/diagnostics/companion keys only;
 *   every other string falls back to `values/`). `ar`/`fa` are RTL dirs.
 * - `values-night/` — night-mode variant, NOT a locale.
 * - The other 10 Shiina locales (zh-Hans/-Hant, ja, ko, es, pt, ru, id, tr,
 *   vi) ship no folder yet; picking them saves the choice only.
 *
 * [shippedLocales] encodes that enumeration; [enumerateResourceDirs]
 * re-derives it from a `res/` directory. Note [AppLanguage.fromTag] maps
 * unknown tags to ENGLISH, so the suffix check below treats a dir as a
 * locale only when its suffix languageCode matches the mapped entry.
 */
object ShippedLocales {

    /** One real `res/values*` directory and the BCP-47 tag it serves. */
    data class ShippedLocale(
        /** Directory name under `res/`, e.g. `values` or `values-night`. */
        val dirName: String,
        /** BCP-47 tag this directory provides; the unqualified default is `en`. */
        val tag: String,
        val label: String,
        /** True when the directory is a qualifier variant, not a locale. */
        val isQualifierVariant: Boolean = false,
    )

    /**
     * The directories present on disk today. `values-night` is listed so the
     * enumeration is complete and auditable, but flagged as a variant: it
     * must never appear in a locale picker as if it were a language.
     */
    val shippedLocales: List<ShippedLocale> = listOf(
        ShippedLocale(dirName = "values", tag = "en", label = "English"),
        ShippedLocale(dirName = "values-fil", tag = "fil", label = "Filipino"),
        ShippedLocale(dirName = "values-ar", tag = "ar", label = "العربية"),
        ShippedLocale(dirName = "values-fa", tag = "fa", label = "فارسی"),
        ShippedLocale(dirName = "values-night", tag = "en", label = "English (night variant)", isQualifierVariant = true),
    )

    /** Tags a picker may present as shipped. Today: en + fil/ar/fa subsets. */
    val shippedTags: List<String> =
        shippedLocales.filter { !it.isQualifierVariant }.map { it.tag }.distinct()

    fun isShipped(tag: String): Boolean =
        shippedTags.any { it.equals(tag.trim(), ignoreCase = true) }

    /**
     * Re-enumerates `res/values*` directories under [resDir] from disk.
     * A `values-<qualifier>` directory only counts as a locale when its
     * suffix parses as a language tag with a matching [AppLanguage] entry;
     * anything else (`values-night`, `values-v26`, …) is reported as a
     * qualifier variant. Pure filesystem read — callers decide what to do
     * with a changed list.
     */
    fun enumerateResourceDirs(resDir: File): List<ShippedLocale> {
        val dirs = resDir.listFiles()?.filter {
            it.isDirectory && it.name.startsWith("values")
        }?.sortedBy { it.name } ?: return emptyList()
        return dirs.map { dir ->
            val suffix = dir.name.removePrefix("values").removePrefix("-")
            when {
                dir.name == "values" ->
                    ShippedLocale(dir.name, "en", "English")
                suffix.isNotBlank() &&
                    AppLanguage.fromTag(suffix).languageCode ==
                        AppLanguage.modernCode(Locale.forLanguageTag(suffix).language) ->
                    ShippedLocale(dir.name, suffix, AppLanguage.fromTag(suffix).label)
                else ->
                    ShippedLocale(dir.name, "en", dir.name, isQualifierVariant = true)
            }
        }
    }

    /**
     * The honest fallback sentence for the picker: locales without a shipped
     * subset fall back to the default `values/` (English) per-string.
     */
    const val ENGLISH_FALLBACK_NOTE: String =
        "Shiina ships subsets in Filipino, Arabic and Persian (res/values-fil, " +
            "values-ar, values-fa) for settings/about/diagnostics; everything else " +
            "falls back to English (res/values) until more folders ship."
}
