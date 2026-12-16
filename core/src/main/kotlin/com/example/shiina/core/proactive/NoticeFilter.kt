package com.example.shiina.core.proactive

/** [NoticeFilter.decide]'s verdict: keep, or why it was dropped. */
enum class NoticeDecision {
    Keep,
    /** Not in the user's selected apps. */
    NotWhitelisted,
    /** Shiina's own notifications (all kinds of builds); never taken even if selected. */
    SelfPackage,
    /** An app disabled in "App access". */
    AppBlocked,
    Ongoing,
    GroupSummary,
    ForegroundService,
    NotClearable,
    /** Categories such as progress, media transport controls, background service, call, alarm, navigation, stopwatch. */
    Category,
    /** Both title and body are empty. */
    Blank,
    /** Authentication secrets must never reach the inbox, journal or models. */
    AuthenticationSecret,
}

/**
 * Notification filtering: pure functions. Package name first (whitelist -> self -> App-access blocked), then notification features, finally whether it has content.
 * The package-name gate ([decidePackage]) runs before notification content is read: notifications outside the whitelist never have their content read at all.
 */
object NoticeFilter {
    const val SELF_PREFIX = "com.example.shiina"
    const val TITLE_MAX = 200
    const val TEXT_MAX = 2_000
    const val MESSAGES_MAX = 20

    /** Categories never taken (values identical to android.app.Notification.CATEGORY_*). */
    val DROPPED_CATEGORIES = setOf("progress", "transport", "service", "call", "alarm", "navigation", "stopwatch")

    /** Shiina's own packages: release, .dev, .dev.test, and so on all count. */
    fun isSelf(packageName: String): Boolean = packageName.startsWith(SELF_PREFIX)

    /** The package-name-only gate; [blocked] is the set of package names disabled in "App access". */
    fun decidePackage(packageName: String, whitelist: Set<String>, blocked: Set<String>): NoticeDecision = when {
        packageName !in whitelist -> NoticeDecision.NotWhitelisted
        isSelf(packageName) -> NoticeDecision.SelfPackage
        packageName in blocked -> NoticeDecision.AppBlocked
        else -> NoticeDecision.Keep
    }

    /** The verdict for a whole record. [record] should already have passed [sanitize]; a title containing only control characters also counts as empty. */
    fun decide(record: NoticeRecord, whitelist: Set<String>, blocked: Set<String>): NoticeDecision {
        val byPackage = decidePackage(record.packageName, whitelist, blocked)
        if (byPackage != NoticeDecision.Keep) return byPackage
        return when {
            LearnText.sensitive(listOf(record.title, record.text, record.messages.joinToString(" ") { it.text }).joinToString(" ")) -> NoticeDecision.AuthenticationSecret
            record.ongoing -> NoticeDecision.Ongoing
            record.groupSummary -> NoticeDecision.GroupSummary
            record.foregroundService -> NoticeDecision.ForegroundService
            !record.clearable -> NoticeDecision.NotClearable
            record.category in DROPPED_CATEGORIES -> NoticeDecision.Category
            record.title.isBlank() && record.text.isBlank() -> NoticeDecision.Blank
            else -> NoticeDecision.Keep
        }
    }

    /** Cleaning: strip control characters, bidirectional text controls, and invisible format characters, collapse whitespace to one space, truncate by length; keep only the newest [MESSAGES_MAX] messages. */
    fun sanitize(record: NoticeRecord): NoticeRecord = record.copy(
        title = clean(record.title, TITLE_MAX),
        conversationTitle = record.conversationTitle?.let { clean(it, TITLE_MAX) }?.ifBlank { null },
        text = clean(record.text, TEXT_MAX),
        messages = record.messages
            .map { m -> m.copy(sender = m.sender?.let { clean(it, TITLE_MAX) }?.ifBlank { null }, text = clean(m.text, TEXT_MAX)) }
            .filter { it.text.isNotBlank() }
            .takeLast(MESSAGES_MAX),
    )

    private val BIDI = Regex("[\\u202A-\\u202E\\u2066-\\u2069\\u200E\\u200F\\u061C]")
    // Invisible format characters: soft hyphen, Mongolian vowel separator, word joiner through invisible operators. Embedded in an end tag they would make it not look like a tag;
    // removed together with bidi controls before whitespace collapsing (U+180E still counts as a space on some platforms). U+200C / U+200D are kept: emoji and some scripts need them.
    private val INVISIBLE = Regex("[\\u00AD\\u180E\\u2060-\\u2064]")
    // No (?U): Android's bundled regex engine (ICU) does not recognize that flag and throws on load; the Unicode whitespace class is listed explicitly here
    // so desktop JVM and Android agree. \p{Z} covers spaces and line/paragraph separators, plus zero-width space and BOM.
    private val SPACES = Regex("[\\s\\p{Z}\\u200B\\uFEFF]+")

    internal fun clean(s: String, max: Int): String {
        val noControl = buildString(s.length) { s.forEach { append(if (Character.isISOControl(it)) ' ' else it) } }
        val collapsed = SPACES.replace(INVISIBLE.replace(BIDI.replace(noControl, ""), ""), " ").trim()
        return cap(collapsed, max)
    }

    /**
     * An app's display name, tidied before the model sees it. The name was written by the installed app itself in its package (third-party text), yet we write it outside the untrusted marks
     * and use it as our own label: clean it, cap at [APP_NAME_MAX] characters, and remove characters that could build marks or structure (angle brackets, square brackets, braces, quotes, backticks,
     * colons, commas, semicolons). This only stops it from forming our input's formats; it does not make it trusted -- the words in the name are still there.
     */
    fun appName(raw: String): String =
        clean(buildString(raw.length) { for (ch in raw) append(if (ch in APP_NAME_MARKUP) ' ' else ch) }, APP_NAME_MAX)

    /** Same as above; falls back to [packageName] when the cleaned result is empty (a name made only of symbols), never leaving an empty label. */
    fun appName(raw: String, packageName: String): String = appName(raw).ifEmpty { packageName }

    const val APP_NAME_MAX = 40
    // Compared character by character, no regex: this class is loaded for every notification, and Android's bundled regex engine is pickier about syntax than the desktop JVM (see SPACES below),
    // a form that is fine on desktop may throw on load on the phone.
    private const val APP_NAME_MARKUP = "<>[]{}\"'`:,;"

    /** Caps at [max] UTF-16 units without splitting a surrogate pair. */
    internal fun cap(s: String, max: Int): String {
        if (s.length <= max) return s
        val end = if (Character.isHighSurrogate(s[max - 1])) max - 1 else max
        return s.substring(0, end)
    }
}
