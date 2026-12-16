package com.example.shiina.core.learn.knowledge

/**
 * Apps users usually refer to by 'kind' (calculator, notes, camera...). Each vendor's built-in one has a different name and package,
 * so only the kind and how people refer to it are recorded here; which one this phone has is asked of the system ([AppKindLookup]) or matched against App names on the phone.
 */
enum class AppKind(val words: List<String>) {
    CALCULATOR(listOf("calculator", "calculator", "calculator")),
    CALENDAR(listOf("calendar", "calendar", "calendar", "calendar")),
    CAMERA(listOf("camera", "camera", "camera")),
    CLOCK(listOf("alarm clock", "alarm clock", "clock", "clock", "stopwatch", "alarm clock", "stopwatch")),
    GALLERY(listOf("gallery", "gallery", "gallery", "gallery", "gallery")),
    CONTACTS(listOf("contacts", "contacts", "contacts", "contacts", "contacts")),
    DIALER(listOf("dialer", "dialer", "phone call", "phone call", "dialer")),
    MESSAGES(listOf("messages", "messages", "sms")),
    EMAIL(listOf("email", "email", "email", "email", "email")),
    BROWSER(listOf("browser", "browser", "browser")),
    MAPS(listOf("maps", "maps")),
    MUSIC(listOf("music", "music", "music")),
    FILES(listOf("file manager", "file manager", "file manager")),
    NOTES(listOf("memo", "memo", "notepad", "notepad", "sticky notes", "sticky notes", "notes", "notes", "memo", "notes")),
    WEATHER(listOf("weather", "weather", "weather")),
    RECORDER(listOf("recording", "recording", "voice recorder")),
}

/** Package names of Apps registered by the system on this phone and responsible for a kind (default apps, roles, apps that can handle this kind of action); empty when none is found. */
fun interface AppKindLookup {
    suspend fun holders(kind: AppKind): List<String>
}

/**
 * At the start, find Apps installed on this phone that this user request may refer to, and pass them to the model as candidates (saving the round that lists all Apps first).
 * Only candidates are given: nothing is decided for the model and nothing is opened; when nothing matches or there are too many, none are given and the model lists Apps itself as before.
 *
 * Two layers sharing one set of rules for 'does this text refer to an App':
 * 1. the text contains the full display name of an installed App;
 * 2. the text contains a way of referring to a kind ([AppKind]): Apps the system registers for that kind, plus Apps whose display name itself is such a reference (e.g. the text says 'memo' and the phone calls it 'notes').
 *
 * Rules: longer names win ('WeChat' inside 'WeRead' does not count); a kind reference immediately after an App name (with at most filler like 'in' in between) does not count ('Xiaohongshu notes' is about Xiaohongshu););
 * English words need word boundaries; overly generic display names (such as 'settings' or 'camera') are not matched by display name and are left to the kind layer.
 */
object AppCandidates {
    data class Candidate(val label: String, val pkg: String, val kind: AppKind?)

    /** When a kind has more candidates than this, treat it as ambiguous and give none. */
    internal const val MAX_PER_KIND = 3
    internal const val MAX_TOTAL = 5
    private const val HEADER = "Installed apps the request may refer to (matched from this phone's app names and the system's default apps; " +
        "launch one directly, or list apps if none fits): "

    private data class Span(val start: Int, val end: Int, val label: String?, val pkg: String?, val kind: AppKind?)

    /**
     * [installed] is (package name, display name); [covered] already had its package name given elsewhere (an App-knowledge channel row), so it is not given again.
     */
    suspend fun resolve(
        text: String, installed: List<Pair<String, String>>, lookup: AppKindLookup?, covered: Set<String> = emptySet(),
        otherNames: List<String> = emptyList(),
    ): List<Candidate> {
        val t = text.lowercase()
        val labels = installed.filter { it.second.trim().length >= 2 }
        // Too-generic display names are not used as names; that text is left to the kind layer ('create a new note' is found by the 'notes' kind)
        val named = labels.filter { it.second.trim().lowercase() !in GENERIC_LABELS }
        // All fragments that might count: installed App names, names recognized elsewhere (knowledge entries), and kind references
        val raw = mutableListOf<Span>()
        // Fragment lengths are counted after lowercasing (some letters get longer when lowercased, e.g. Turkish İ) İ)
        named.forEach { (pkg, label) ->
            val term = label.trim().lowercase()
            occurrences(t, term).forEach { raw += Span(it, it + term.length, label.trim(), pkg, null) }
        }
        otherNames.map { it.trim().lowercase() }.filter { it.length >= 2 }.distinct()
            .forEach { n -> occurrences(t, n).forEach { raw += Span(it, it + n.length, null, null, null) } }
        AppKind.entries.forEach { k -> k.words.forEach { w -> w.lowercase().let { term -> occurrences(t, term).forEach { raw += Span(it, it + term.length, null, null, k) } } } }
        // Longer ones first; at equal length, concrete App names before kind references
        val accepted = mutableListOf<Span>()
        for (s in raw.sortedWith(compareBy({ -(it.end - it.start) }, { it.pkg == null }, { it.start }))) {
            if (accepted.any { it.start < s.end && s.start < it.end }) continue
            accepted += s
        }
        // A kind reference immediately after an App name ('Xiaohongshu notes', 'notes in Xiaohongshu') refers to something inside that App;
        // two App names side by side ('Taobao JD price comparison') each count separately
        val kept = accepted.filter { s ->
            s.kind == null || accepted.none { it.kind == null && it.end <= s.start && t.substring(it.end, s.start).let { gap -> gap.length <= 2 && gap.all { c -> c in INSIDE } } }
        }

        val out = LinkedHashMap<String, Candidate>()
        kept.filter { it.pkg != null }.sortedBy { it.start }
            .forEach { out.putIfAbsent(it.pkg!!, Candidate(it.label!!, it.pkg, null)) }
        val byPkg = installed.toMap()
        for (kind in kept.mapNotNull { it.kind }.distinct()) {
            val system = try {
                lookup?.holders(kind).orEmpty()
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }.filter { it in byPkg }
            val byName = labels.filter { (_, l) -> kind.words.any { w -> l.trim().lowercase().contains(w.lowercase()) } }.map { it.first }
            val pkgs = (system + byName).distinct()
            if (pkgs.isEmpty() || pkgs.size > MAX_PER_KIND) continue
            pkgs.forEach { out.putIfAbsent(it, Candidate(byPkg.getValue(it), it, kind)) }
        }
        return out.values.filter { it.pkg !in covered }.take(MAX_TOTAL)
    }

    /** One line for the model; null when there are no candidates. */
    fun line(candidates: List<Candidate>): String? {
        if (candidates.isEmpty()) return null
        return HEADER + candidates.joinToString(" | ") { c ->
            "${c.label} (${c.pkg}" + (c.kind?.let { ", ${it.name.lowercase().replace('_', ' ')}" } ?: "") + ")"
        }
    }

    private fun occurrences(text: String, term: String): List<Int> {
        if (term.isEmpty()) return emptyList()
        val out = mutableListOf<Int>()
        var from = 0
        while (true) {
            val i = text.indexOf(term, from)
            if (i < 0) return out
            val before = text.getOrNull(i - 1)
            val after = text.getOrNull(i + term.length)
            val leftOk = !term.first().isAsciiAlnum() || before == null || !before.isAsciiAlnum()
            val rightOk = !term.last().isAsciiAlnum() || after == null || !after.isAsciiAlnum()
            if (leftOk && rightOk) out += i
            from = i + 1
        }
    }

    /** The few characters in 'in some App': when they sit between an App name and a kind reference, the kind reference is still something inside that App. */
    private const val INSIDE = " in"

    private fun Char.isAsciiAlnum() = this in 'a'..'z' || this in '0'..'9'

    /** Display names too generic and commonly used as ordinary words: not matched by display name ('set an alarm' does not mean open Settings). */
    private val GENERIC_LABELS = setOf(
        "settings", "settings", "settings", "camera", "camera", "camera", "phone", "phone", "phone", "messages", "messages", "messages", "files", "files", "files",
        "phone", "phone", "music", "music", "music", "video", "video", "videos", "themes", "themes", "themes", "tools", "tools", "health", "health",
        "calendar", "calendar", "calendar", "clock", "clock", "clock", "weather", "weather", "weather", "notes", "notes", "notes", "gallery", "gallery", "gallery",
        "email", "email", "email", "maps", "maps", "maps", "calculator", "calculator", "calculator", "voice recorder", "browser", "browser", "browser",
        "contacts", "contacts", "contacts", "contacts", "messages", "store", "app store", "app store", "wallet", "wallet", "search", "search",
    )
}
