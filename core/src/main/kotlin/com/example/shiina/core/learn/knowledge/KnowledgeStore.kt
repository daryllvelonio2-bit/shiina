package com.example.shiina.core.learn.knowledge

import com.example.shiina.core.prompt.Feedback
import java.io.File

private val GENERIC = setOf("app", "apps", "web", "www", "site", "browser")

// Too-generic Chinese words: only an explicit 'open/enter/go' + word counts as a hit ('set an alarm' does not count)
private val GENERIC_ZH = setOf(
    "settings", "browser", "search", "maps", "camera", "gallery", "calendar", "clock", "weather", "music",
    "video", "files", "messages", "phone", "email", "mall", "apps", "phone",
)
private val NAMING_PREFIXES = listOf("open ", "enter ", "go to ")

// Common system-class App names. When a brand word is immediately followed by one (e.g. 'SomeBrand App Store'), it refers to that App, not the brand's own mall or other entry
private val APP_KINDS = listOf(
    "app store", "app store", "browser", "wallet", "calendar", "clock", "camera", "gallery", "file manager", "themes", "cloud space",
    "fitness", "calculator", "sticky notes", "memo", "voice recorder", "game center", "phone manager", "weather",
)

/**
 * Built-in knowledge + user supplements: [notes] by entry name (App name or site domain), attached after the matching entry's body and marked as user-written;
 * [learnedNotes] are Shiina's self-learned App-knowledge supplements, attached last and marked as on trial or verified.
 * Matching is deterministic string matching and calls no model.
 */
class KnowledgeStore(private val bundled: List<KnowledgeEntry>, notes: Map<String, String> = emptyMap(),
    learnedNotes: Map<String, LearnedNote> = emptyMap()) {
    private val entries: List<KnowledgeEntry> = bundled.map { e ->
        val personal = notes[e.name]
        val learned = learnedNotes[e.name]
        if (personal == null && learned == null) return@map e
        e.copy(body = listOfNotNull(e.body, personal?.let { "$NOTES_HEADER\n$it" },
            learned?.let { Feedback.format(if (it.trial) "knowledge.learned_trial" else "knowledge.learned", "notes" to it.text) }).joinToString("\n\n"),
            trial = learned?.trial == true)
    }

    /** Entry [name]'s built-in body itself (without user or self-learned supplements); used as the 'existing description' when drafting a self-learned supplement. */
    fun builtIn(name: String): String? = bundled.firstOrNull { it.name == name && it.body != null }?.body

    private fun pick(c: List<KnowledgeEntry>): KnowledgeEntry? = c.firstOrNull { it.body != null } ?: c.firstOrNull()

    fun byPackage(pkg: String): KnowledgeEntry? = pick(entries.filter { pkg in it.packages })

    /** Site knowledge matching the hostname (most specific domain first, see [SiteMatch]). */
    fun byDomain(host: String): KnowledgeEntry? = pick(SiteMatch.best(host, entries) { it.domains })

    /**
     * Entries hitting the task text. Installed-App entries first, then those with bodies, then by matched-term length (longer is more specific).
     * [installed] is installed Apps (package name, display name): when a matched term is immediately followed by an installed App's name,,
     * it refers to that App (e.g. 'SomeBrand' + 'App Store') and does not count as a hit.
     */
    fun matchTask(text: String, limit: Int = 2, installed: List<Pair<String, String>> = emptyList()): List<KnowledgeEntry> {
        val t = text.lowercase()
        val packages = installed.map { it.first }.toSet()
        val followers = (APP_KINDS + installed.map { it.second.trim().lowercase() }.filter { it.length >= 2 }).distinct()
        return entries.mapNotNull { e -> score(e, t, followers)?.let { e to it } }
            .sortedWith(compareBy({ it.first.packages.none(packages::contains) }, { it.first.body == null }, { -it.second }))
            .map { it.first }
            .distinctBy { it.service } // For one service's App and site, only the higher-ranked one is given; the other is given by package name/domain when that App/site is entered
            .take(limit)
    }

    /** “'Xiaohongshu' to com.xingin.xhs; exact match by name/display name/alias (case-insensitive), Android entries only. */
    fun packageFor(nameOrAlias: String): String? {
        val q = nameOrAlias.trim().lowercase()
        if (q.isEmpty()) return null
        return entries.filter { it.packages.isNotEmpty() }
            .filter { e -> (listOf(e.name, e.display) + e.aliases).any { it.lowercase() == q } }
            .let { c -> c.firstOrNull { it.body != null } ?: c.firstOrNull() }
            ?.let { e -> e.packageAliases.entries.firstOrNull { it.key.lowercase() == q }?.value ?: e.packages.first() }
    }

    private fun score(e: KnowledgeEntry, text: String, followers: List<String>): Int? {
        var best = -1
        val terms = (listOf(e.display, e.name) + e.aliases).map { it.trim().lowercase() }
        // An entry's own name (e.g. 'SomeBrand Mall') does not count as 'another App'
        val others = followers.filter { f -> terms.none { it.endsWith(f) } }
        for (x in terms) {
            if (x.length < 2 || x in GENERIC || (x.all { it.isDigit() } && x.length < 3)) continue
            val hit = if (x in GENERIC_ZH) NAMING_PREFIXES.any { text.contains(it + x) } else containsTerm(text, x, others)
            if (hit) best = maxOf(best, x.length)
        }
        for (d in e.domains) {
            val x = d.trim().lowercase()
            // Domains are also English words and need boundaries: otherwise x.com would hit xx.com and zhihu.com would hit nzhihu.com
            if (x.length >= 3 && containsTerm(text, x)) best = maxOf(best, x.length)
        }
        return best.takeIf { it >= 0 }
    }

    // English/digit words require word boundaries so 'mm' does not hit 'command'; other text matches as plain substrings
    // [others] are other Apps' names: when a matched term is immediately followed by one, the term is only part of that App's name
    private fun containsTerm(text: String, term: String, others: List<String> = emptyList()): Boolean {
        var from = 0
        while (true) {
            val i = text.indexOf(term, from)
            if (i < 0) return false
            val before = text.getOrNull(i - 1)
            val after = text.getOrNull(i + term.length)
            val leftOk = !term.first().isAsciiAlnum() || before == null || !before.isAsciiAlnum()
            val rightOk = !term.last().isAsciiAlnum() || after == null || !after.isAsciiAlnum()
            var followerAt = i + term.length
            while (text.getOrNull(followerAt) == ' ') followerAt++
            val namesOther = others.any { text.startsWith(it, followerAt) }
            if (leftOk && rightOk && !namesOther) return true
            from = i + 1
        }
    }

    private fun Char.isAsciiAlnum() = this in 'a'..'z' || this in '0'..'9'

    companion object {
        /** Title of user supplements attached after App/site knowledge. */
        const val NOTES_HEADER = "## The user's own notes (written by the user; when they differ from the text above or the current screen, the current screen takes precedence)"

        /**
         * Read App (APP.md, Android) and site (SITE.md, web) knowledge from the build-generated index; bodies come from the main file with the header removed,
         * App and Apps and sites link to each other via [KnowledgeEntry.related].
         */
        fun loadBundled(loader: ClassLoader = KnowledgeStore::class.java.classLoader): List<KnowledgeEntry> {
            val catalog = GuideCatalog.loadBundled(loader)
            val infos = catalog.items.associateBy { it.kind to it.name }
            val siteDomains = catalog.rows.filter { it.kind == KnowledgeIndex.SITE }.associate { it.name to it.domains }
            return catalog.rows.filter { it.kind == KnowledgeIndex.APP || it.kind == KnowledgeIndex.SITE }.map { e ->
                val app = e.kind == KnowledgeIndex.APP
                KnowledgeEntry(
                    name = e.name, display = e.display, surface = if (app) Surface.Android else Surface.Web,
                    packages = e.packages, domains = e.domains, aliases = e.aliases,
                    open = e.open, description = e.description,
                    body = catalog.fullText(infos.getValue(e.kind to e.name))?.trim()?.ifEmpty { null },
                    packageAliases = e.packageAliases,
                    links = e.links.map { raw -> raw.split('|').map(String::trim).let { Link(it[0], it[1], it.getOrNull(2)) } },
                    related = if (app) e.sites else e.apps,
                    webDomains = if (app) e.sites.flatMap { siteDomains[it].orEmpty() }.distinct() else emptyList(),
                    commands = e.commands,
                )
            }
        }

        /** A user's supplement for an App/site: `<dir>/apps/<id>/NOTES.md`, `<dir>/sites/<id>/NOTES.md`, by entry name. */
        fun loadNotes(dir: File): Map<String, String> =
            listOf("apps", "sites").flatMap { sub ->
                File(dir, sub).listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }.mapNotNull { d ->
                    File(d, "NOTES.md").takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }?.let { d.name to it }
                }
            }.toMap()
    }
}
