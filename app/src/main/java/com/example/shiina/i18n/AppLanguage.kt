package com.example.shiina.i18n

import java.io.File
import java.util.Locale

/**
 * P232 — app-language + clock-format model (groundwork).
 *
 * Mika parity target: `i18n/AppLanguage.kt` (14 entries: System + 13 locales)
 * and `ClockFormat` (locale pattern re-shaped to system 12/24h). Shiina today
 * has no language store, no `values-<lang>` folder, and `ChatLogic.formatTimeMark`
 * hardcodes 12-hour `am/pm` (host-owned). This object adds only the pure model
 * plus an honest local store; applying a locale (LocaleManager on API 33+,
 * legacy Context wrap below) is host wiring in MainActivity, not done here.
 *
 * [LOCALES] mirrors Mika's 13 shipped tags. Android resource dirs differ:
 * Indonesian is `values-in`, Traditional Chinese `values-b+zh+Hant`.
 * [shippedTags] is derived from those dirs; Shiina ships none today.
 */
enum class AppLanguage(val tag: String, val label: String, val speechTag: String?) {
    SYSTEM("", "System default", null),
    SIMPLIFIED_CHINESE("zh-Hans", "简体中文", "zh-CN"),
    TRADITIONAL_CHINESE("zh-Hant", "繁體中文", "zh-TW"),
    ARABIC("ar", "العربية", "ar-MA"),
    PERSIAN("fa", "فارسی", "fa-IR"),
    ENGLISH("en", "English", "en-US"),
    JAPANESE("ja", "日本語", "ja-JP"),
    KOREAN("ko", "한국어", "ko-KR"),
    SPANISH("es", "Español", "es-ES"),
    PORTUGUESE("pt", "Português", "pt-BR"),
    RUSSIAN("ru", "Русский", "ru-RU"),
    INDONESIAN("id", "Bahasa Indonesia", "id-ID"),
    TURKISH("tr", "Türkçe", "tr-TR"),
    VIETNAMESE("vi", "Tiếng Việt", "vi-VN"),
    FILIPINO("fil", "Filipino", "fil-PH"),
    TAGALOG("tl", "Tagalog", "tl-PH"),
    ;

    val languageCode: String?
        get() = tag.takeIf { it.isNotBlank() }
            ?.let { Locale.forLanguageTag(it).language }
            ?.let { modernCode(it) }

    /** Resource dir Android expects (`values-in` for id, `values-b+zh+Hant` for zh-Hant). */
    val resourceDir: String?
        get() = when (this) {
            SYSTEM -> null
            ENGLISH -> "values"
            INDONESIAN -> "values-in"
            CHINESE_TRADITIONAL -> "values-b+zh+Hant"
            CHINESE_SIMPLIFIED -> "values-zh"
            else -> "values-${languageCode ?: tag}"
        }

    val isRtl: Boolean
        get() = languageCode in setOf("ar", "fa", "he", "ur")

    companion object {
        fun modernCode(language: String): String = when (language) {
            "in" -> "id"; "iw" -> "he"; "ji" -> "yi"; else -> language
        }

        /** Exact tag, then Chinese script rule, then language code; unknown -> ENGLISH (Mika rule). */
        fun fromTag(tag: String?): AppLanguage {
            if (tag.isNullOrBlank()) return SYSTEM
            entries.firstOrNull { it.tag.equals(tag.trim(), true) }?.let { return it }
            val locale = Locale.forLanguageTag(tag.trim())
            val code = modernCode(locale.language)
            if (code.isBlank()) return ENGLISH
            if (code == "zh") {
                return if (locale.script == "Hant") TRADITIONAL_CHINESE else SIMPLIFIED_CHINESE
            }
            return entries.firstOrNull { it.languageCode == code } ?: ENGLISH
        }

        fun fromResourceDir(dirName: String): AppLanguage? = when (dirName) {
            "values" -> ENGLISH
            "values-in" -> INDONESIAN
            "values-b+zh+Hant" -> TRADITIONAL_CHINESE
            "values-zh" -> CHINESE_SIMPLIFIED
            else -> {
                val suffix = dirName.removePrefix("values-")
                if (suffix.isBlank() || suffix.first().isDigit() || suffix == "night") null
                else fromTag(suffix).takeIf { it != ENGLISH || suffix.startsWith("en") }
            }
        }
    }
}

object ShippedLocales {
    /** Enumerates real `res/values*` dirs; qualifier dirs (night, v26) are not locales. */
    fun enumerate(resDir: File): List<AppLanguage> {
        val dirs = resDir.listFiles()?.filter {
            it.isDirectory && it.name.startsWith("values")
        }?.sortedBy { it.name }.orEmpty()
        return dirs.mapNotNull { AppLanguage.fromResourceDir(it.name) }.distinct()
    }

    /** Tags a picker may present as translated. Today: none (no values-<lang> in Shiina). */
    fun shippedTags(resDir: File): List<String> = enumerate(resDir).map { it.tag }

    const val FALLBACK_NOTE: String =
        "Shiina ships no values-<language> folder yet, so every language falls back to " +
            "English (res/values). Picking a language saves the choice on this device."
}

/**
 * Clock-format choice. No store exists in Shiina today, so [I18nPrefs] owns it.
 * [patternFor] reshapes a locale short-time pattern to the chosen hour cycle,
 * preserving quoted literals and day-period placement (Mika `ClockFormat` rule).
 */
enum class ClockFormat(val id: String, val label: String) {
    SYSTEM("system", "System default"),
    H24("h24", "24-hour"),
    H12("h12", "12-hour");

    fun effectivePattern(locale: Locale, uses24Hour: Boolean): String {
        val base = java.text.DateFormat.getTimeInstance(
            java.text.DateFormat.SHORT, locale,
        ).let { (it as? java.text.SimpleDateFormat)?.toPattern() ?: "HH:mm" }
        val want24 = when (this) {
            SYSTEM -> uses24Hour
            H24 -> true
            H12 -> false
        }
        return reshape(base, want24, locale)
    }

    fun format(epochMs: Long, locale: Locale, uses24Hour: Boolean): String {
        val fmt = java.text.SimpleDateFormat(effectivePattern(locale, uses24Hour), locale)
        return fmt.format(java.util.Date(epochMs))
    }

    companion object {
        fun fromId(id: String?): ClockFormat =
            entries.firstOrNull { it.id.equals(id?.trim(), true) } ?: SYSTEM

        internal fun reshape(base: String, use24Hour: Boolean, locale: Locale): String {
            val hasDayPeriod = unquoted(base).any { it in DAY_PERIOD }
            val out = StringBuilder()
            var quoted = false
            var i = 0
            while (i < base.length) {
                val ch = base[i]
                if (ch == '\'') { quoted = !quoted; out.append(ch); i++; continue }
                if (quoted) { out.append(ch); i++; continue }
                var j = i
                while (j < base.length && base[j] == ch) j++
                when (ch) {
                    in HOURS -> out.append(
                        when {
                            use24Hour -> "HH"
                            (ch == 'h' || ch == 'K') && j - i >= 2 -> "hh"
                            else -> "h"
                        },
                    )
                    in DAY_PERIOD -> if (!use24Hour) out.append('a')
                    else -> out.append(base, i, j)
                }
                i = j
            }
            val pattern = out.toString().trim { it.isWhitespace() || Character.isSpaceChar(it) }
            return when {
                use24Hour || hasDayPeriod -> pattern
                locale.language in setOf("zh", "ja", "ko") -> "a$pattern"
                else -> "$pattern a"
            }
        }

        private val HOURS = setOf('h', 'H', 'k', 'K')
        private val DAY_PERIOD = setOf('a', 'b', 'B')
        internal fun unquoted(pattern: String): String =
            pattern.split('\'').filterIndexed { idx, _ -> idx % 2 == 0 }.joinToString("")
    }
}

/** Honest local store: `filesDir/i18n/prefs.json`. Language tag + clock choice only. */
object I18nPrefs {
    private const val DIR = "i18n"
    private const val FILE = "prefs.json"

    fun file(filesDir: File): File = File(File(filesDir, DIR), FILE)

    fun loadLanguageTag(filesDir: File): String? = runCatching {
        val f = file(filesDir)
        if (!f.isFile) return null
        org.json.JSONObject(f.readText()).optString("languageTag").takeIf { it.isNotBlank() }
    }.getOrNull()

    fun loadClockFormat(filesDir: File): ClockFormat = runCatching {
        val f = file(filesDir)
        if (!f.isFile) return ClockFormat.SYSTEM
        ClockFormat.fromId(org.json.JSONObject(f.readText()).optString("clockFormat"))
    }.getOrDefault(ClockFormat.SYSTEM)

    fun save(filesDir: File, tag: String?, clock: ClockFormat): Boolean = runCatching {
        val dir = File(filesDir, DIR)
        if (!dir.exists()) dir.mkdirs()
        val doc = org.json.JSONObject().put("clockFormat", clock.id)
        if (!tag.isNullOrBlank()) doc.put("languageTag", tag)
        file(filesDir).writeText(doc.toString())
        true
    }.getOrDefault(false)
}
