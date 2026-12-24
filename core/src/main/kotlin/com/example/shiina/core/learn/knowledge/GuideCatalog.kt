package com.example.shiina.core.learn.knowledge

import com.example.shiina.core.learn.skills.ImportedSkillNote
import com.example.shiina.core.learn.skills.PLUGIN_KIND
import com.example.shiina.core.learn.skills.SkillMeta
import com.example.shiina.core.learn.skills.PersonalSkills
import com.example.shiina.core.learn.skills.PluginSkills
import com.example.shiina.core.learn.skills.SkillStatus
import com.example.shiina.core.learn.teach.TeachSkill
/** Built-in App knowledge (kind `app`), site knowledge (`site`), skills (`skill`), the user's personal skills (`personal`), or plugin skills (`plugin`); [files] are the readable files (main file first, the rest attachments). */
data class GuideInfo(
    val kind: String,
    val name: String,
    val display: String,
    val description: String,
    val aliases: List<String>,
    val terms: List<String>,
    val files: List<String>,
    /** Related App / site name. */
    val apps: List<String> = emptyList(),
    val sites: List<String> = emptyList(),
    /** Whether it enters the opening index: imported skills marked manual-only in the source do not enter (still findable via skill_search and readable by name). */
    val indexed: Boolean = true,
    /** Imported from elsewhere (ranked last when the opening index is over budget). */
    val imported: Boolean = false,
)

/** Apps (package names) and websites (domains) a skill declares it needs; both empty means none were declared. */
data class SkillPlaces(val packages: Set<String> = emptySet(), val domains: Set<String> = emptySet()) {
    val declared: Boolean get() = packages.isNotEmpty() || domains.isNotEmpty()
}

sealed interface GuideView {
    data class Found(
        val info: GuideInfo, val file: String, val content: String, val truncated: Boolean, val totalChars: Int,
    ) : GuideView

    data class Failed(val error: String, val message: String) : GuideView
}

private const val SKILL_FILE = "SKILL.md"
/** A document may mention tools this device lacks; warn at injection and knowledge_read / skill_read boundaries. */
const val UNAVAILABLE_TOOLS_NOTE = "(Note: scripts mentioned in the text and tools this phone does not have are not available; use only the tools in your tool list.)"
/** Note when the device supports the sandbox: skill scripts can run per the manifest. */
const val SANDBOX_TOOLS_NOTE = "(Note: scripts marked runnable can be run with run_bundled_script; other scripts and tools this phone does not have are not available.)"

/** Note for injected reference material and knowledge_read / skill_read, depending on whether sandbox tools are provided. */
fun toolsNote(sandboxAvailable: Boolean): String = if (sandboxAvailable) SANDBOX_TOOLS_NOTE else UNAVAILABLE_TOOLS_NOTE
const val FIND_LIMIT = 10
/** Score threshold for the App/site knowledge index by task text at task start: name/display name/alias must at least partially match. */
const val RECOMMEND_MIN_SCORE = 60
const val PERSONAL_KIND = "personal"
/** App and website knowledge (handled by knowledge_search / knowledge_read); skills are a separate group (built-in and personal skills). */
val KNOWLEDGE_KINDS = setOf(KnowledgeIndex.APP, KnowledgeIndex.SITE)
val SKILL_KINDS = setOf(KnowledgeIndex.SKILL, PERSONAL_KIND, PLUGIN_KIND)

/**
 * Read-only catalog: lookup by name/alias/description and text reading. The built-in part comes from the build-generated [KnowledgeIndex.RESOURCE] and each directory,
 * merged with the user's personal skills (kind = `personal`, only those in use; same-named ones fully override built-ins).
 */
class GuideCatalog private constructor(
    private val loader: ClassLoader,
    internal val rows: List<IndexEntry>,
    private val personal: PersonalSkills? = null,
    /** Rewrite applied when loading a personal skill body (pre-rename tool names become current ones); as-is by default. */
    private val rewrite: (String) -> String = { it },
    /** Read-only skills of enabled plugins; names carry the plugin namespace and never override built-in/personal skills. */
    private val plugins: PluginSkills? = null,
) {
    private val bundledItems: List<GuideInfo> = rows.map(::info)

    // IMP-034: `items` (and everything built on it: find/view/fullText) used to
    // re-derive the personal merge on EVERY access — personalEntries() re-reads
    // every personal skill's file and re-parses its front matter, filter and
    // map included. Cache the merged list keyed by cheap version snapshots of
    // both live sources: personal.list() (already read by the old getter, but
    // only the (name, markdown.hashCode, status) triple is kept) and
    // plugins.entries() (the GuideInfo list itself, compared by equality —
    // GuideInfo is a data class, so any enable/disable/name change misses).
    // Freshness contract is unchanged: accepting/disabling/toggling a skill
    // changes list() content and misses; a bare markdown edit to a personal
    // skill file changes hashCode and misses. Bundled rows never change.
    // The getter stays synchronous and non-suspending (find/view/fullText and
    // every Compose reader call it directly): a version-miss rebuild is the
    // same synchronous work the old getter did on every call, just now only
    // on a real change. No async load, no runBlocking, no locking around the
    // cached lists (immutable snapshots swapped atomically).
    //
    // IMP-034 (hardening): the body cache rides the SAME version key.
    // [viewPersonal]/[fullText] used to call personalEntries() directly on
    // every read — re-reading every personal SKILL.md and re-parsing its
    // front matter even when [items] hit its cache. personalEntriesCached()
    // now reuses the entries built by the last [items] build under the same
    // (personalVersion, pluginVersion) key (plugin version rides along
    // though personal bodies do not depend on it: one key, one build, no
    // second snapshot race). A read before any [items] access builds under
    // the current key; a version miss rebuilds exactly as before.
    @Volatile private var itemsVersion: Pair<List<Triple<String, Int, String>>, List<GuideInfo>>? = null
    @Volatile private var itemsCache: List<GuideInfo>? = null
    @Volatile private var entriesCache: List<PersonalEntry>? = null
    @Volatile private var entriesVersion: Pair<List<Triple<String, Int, String>>, List<GuideInfo>>? = null

    /** Personal entries under the current version key (see [items]): cached with [personalEntries], rebuilt only on a real personal/plugin change. Built under the same monitor as [items] on a miss. */
    private fun personalEntriesCached(): List<PersonalEntry> {
        val version = personalVersion() to pluginVersion()
        entriesCache?.takeIf { entriesVersion == version }?.let { return it }
        synchronized(this) {
            entriesCache?.takeIf { entriesVersion == version }?.let { return it }
            val built = personalEntries()
            entriesVersion = version
            entriesCache = built
            return built
        }
    }

    private fun personalVersion(): List<Triple<String, Int, String>> =
        personal?.list().orEmpty().filter { it.status == SkillStatus.active || it.status == SkillStatus.trial }
            .map { Triple(it.name, it.markdown.hashCode(), it.status.name) }

    private fun pluginVersion(): List<GuideInfo> = plugins?.entries().orEmpty()

    /** Personal and plugin skills are re-checked on every access (cheap version snapshot); the merged list is reused while both sources are unchanged. Plugins do not override built-in/personal skills. */
    val items: List<GuideInfo>
        get() {
            val version = personalVersion() to pluginVersion()
            val cached = itemsCache
            if (cached != null && itemsVersion == version) return cached
            synchronized(this) {
                itemsCache?.takeIf { itemsVersion == version }?.let { return it }
                val entries = personalEntries()
                val mine = entries.map { it.info }
                val personalNames = mine.map { it.name }.toSet()
                val bundled = bundledItems.filter { it.name !in personalNames }
                val reserved = personalNames + bundled.map { it.name }
                val merged = mine + pluginVersion().filter { it.name !in reserved } + bundled
                itemsVersion = version
                itemsCache = merged
                // IMP-034: same version key — personal-body reads reuse this
                // build instead of re-parsing every personal SKILL.md.
                entriesVersion = version
                entriesCache = entries
                return merged
            }
        }

    /**
     * [route] `android`: App knowledge named [name] exists; `browser`: site knowledge named [name] exists, or an App named [name] is related to a site.
     */
    fun hasRoute(name: String, route: String): Boolean = when (route) {
        "android" -> bundledItems.any { it.kind == KnowledgeIndex.APP && it.name == name }
        "browser" -> bundledItems.any { it.name == name && (it.kind == KnowledgeIndex.SITE || (it.kind == KnowledgeIndex.APP && it.sites.isNotEmpty())) }
        else -> false
    }

    /**
     * Scoring: exact whole-word name/display/alias match > containment (or the whole term appears in the query) > search term > description; each whitespace-separated word scores separately,
     * at least one word must hit and the total must be at least [minScore] to return. When [among] is given, only those kinds are searched (see [KNOWLEDGE_KINDS], [SKILL_KINDS]).
     */
    fun find(query: String, kind: String? = null, limit: Int = FIND_LIMIT, minScore: Int = 0, among: Set<String>? = null): List<GuideInfo> {
        val tokens = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        return items.filter { (kind == null || it.kind == kind) && (among == null || it.kind in among) }
            .mapNotNull { s -> score(s, tokens).takeIf { it > 0 && it >= minScore }?.let { s to it } }
            .sortedByDescending { it.second }
            .take(limit).map { it.first }
    }

    private fun score(s: GuideInfo, tokens: List<String>): Int {
        val names = (listOf(s.name, s.display) + s.aliases).map { it.lowercase() }
        val terms = s.terms.map { it.lowercase() }
        val descWords = s.description.lowercase().split(Regex("[^a-z0-9]+")).toSet()
        // Distinct tokens (the task text repeats function words like "on"/"then"); punctuation stuck to a word ("Xianyu,") is trimmed for matching
        return tokens.map { it.trim { c -> !c.isLetterOrDigit() } }.filter { it.isNotEmpty() }.distinct().map { t ->
            when {
                names.any { it == t } -> 100
                // A single ASCII character as a substring matches almost every English name and description, so only exact equality counts
                t.length == 1 && t[0].code < 128 -> 0
                // A name appearing inside the token (a whole sentence in spaceless text, or "xianyu," with its comma), or the token as a whole word of a multi-word name
                names.any { it.split(Regex("[^a-z0-9]+")).contains(t) || (it.length >= 2 && t.contains(it)) } -> 60
                terms.any { it == t } -> 50
                terms.any { it.contains(t) } -> 40
                // Description words count whole-word (a substring like "on" in "content" must not score), and short function words do not count at all
                t.length >= 3 && t in descWords -> 20
                else -> 0
            }
        }.sum()
    }

    /** [name] may be `app:meituan` / `site:jd.com` / `skill:documents` / `personal:xxx` / `plugin:<plugin id>/<skill>`, or just a name (duplicate names report ambiguity). */
    /** [note] is a note placed before the body (see [toolsNote]). When [among] is given only those kinds are read; when the name belongs to the other group, say which tool to use instead. */
    fun view(name: String, file: String? = null, note: String = UNAVAILABLE_TOOLS_NOTE, among: Set<String>? = null): GuideView {
        val n = name.trim()
        val prefixed = n.substringBefore(':', "").takeIf { it in KnowledgeIndex.KINDS || it == PERSONAL_KIND || it == PLUGIN_KIND }
        val id = if (prefixed != null) n.substringAfter(':') else n
        val named = items.filter { it.name == id && (prefixed == null || it.kind == prefixed) }
        val hits = named.filter { among == null || it.kind in among }
        val knowledge = among == KNOWLEDGE_KINDS
        val info = when (hits.size) {
            0 -> return GuideView.Failed(if (knowledge) "knowledge_not_found" else "skill_not_found", when {
                named.isNotEmpty() && knowledge -> "'$n' is a skill, not App or website knowledge; read it with skill_read."
                named.isNotEmpty() -> "'$n' is App or website knowledge, not a skill; read it with knowledge_read."
                knowledge -> "No App or website knowledge named '$n'. Use knowledge_search to find it."
                else -> "No skill named '$n'. Use skill_search to find it."
            })
            1 -> hits.single()
            else -> return GuideView.Failed(if (knowledge) "ambiguous_name" else "ambiguous_skill",
                "'$n' exists as ${hits.joinToString { it.kind }}; use ${hits.joinToString(" or ") { "${it.kind}:${it.name}" }}.")
        }
        val main = info.files.first()
        val path = (file?.trim()?.takeIf { it.isNotEmpty() } ?: main).removePrefix("./")
        if (info.kind == PERSONAL_KIND) return viewPersonal(info, path, note)
        if (info.kind == PLUGIN_KIND) return viewPlugin(info, path, note)
        if (path !in info.files)
            return GuideView.Failed("file_not_found", "No file '$path' in ${info.kind}:${info.name}. Available: ${info.files.joinToString()}.")
        val text = (if (path == main) fullText(info) else read(info, path))
            ?: return GuideView.Failed("file_not_found", "File '$path' could not be read.")
        return GuideView.Found(info, path, note + "\n" + text, false, text.length)
    }

    // A broken personal skill errors explicitly and never falls back to a same-named built-in skill
    private fun viewPersonal(info: GuideInfo, path: String, note: String): GuideView {
        if (path !in info.files) return GuideView.Failed("file_not_found",
            if (info.files.size == 1) "Personal skill ${info.name} has only $SKILL_FILE." else "No file '$path' in personal:${info.name}. Available: ${info.files.joinToString()}.")
        if (path != SKILL_FILE) {
            val bytes = personal?.readFile(info.name, path) ?: return GuideView.Failed("file_not_found", "File '$path' could not be read.")
            val text = bytes.takeIf { b -> b.none { it == 0.toByte() } }?.let { runCatching { Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(it)).toString() }.getOrNull() }
                ?: return GuideView.Found(info, path, "(Binary file, ${bytes.size} bytes, at ${ImportedSkillNote.sandboxDir(info.name)}/$path; open it with a script or run_command.)", false, 0)
            return GuideView.Found(info, path, text, false, text.length)
        }
        val body = personalEntriesCached().find { it.info.name == info.name }?.body
            ?: return GuideView.Failed("personal_skill_invalid",
                "The user's personal skill '${info.name}' is damaged and cannot be read; do not rely on it. The user can fix or delete it in Settings › Skills.")
        val text = if (info.imported && personal?.get(info.name)?.standardImport == true) {
            val s = personal.get(info.name)!!
            val meta = SkillMeta.of(s.markdown)
            ImportedSkillNote.note(info.name, meta, s.origin, sandbox = note == SANDBOX_TOOLS_NOTE) + "\n" +
                ImportedSkillNote.resolvePaths(body, info.name, meta.name)
        } else body
        return GuideView.Found(info, SKILL_FILE, text, false, text.length)
    }

    // Plugin skills are third-party content: mark the source and treat the body as untrusted
    private fun viewPlugin(info: GuideInfo, path: String, note: String): GuideView {
        if (path !in info.files) {
            return GuideView.Failed("file_not_found", "No file '$path' in plugin skill ${info.name}. Available: ${info.files.joinToString()}.")
        }
        val body = plugins?.read(info, path)
            ?: return GuideView.Failed("file_not_found", "Plugin skill ${info.name} could not be read; the plugin may have been disabled or removed.")
        val pluginId = info.name.substringBefore('/')
        val text = "(third-party plugin skill: $pluginId)\n$note\n$body"
        return GuideView.Found(info, path, text, false, text.length)
    }

    /** Body of the main file (APP.md / SITE.md / SKILL.md), header removed. Null for a broken personal skill. */
    fun fullText(info: GuideInfo): String? {
        if (info.kind == PERSONAL_KIND) return personalEntriesCached().find { it.info.name == info.name }?.body
        if (info.kind == PLUGIN_KIND) return plugins?.read(info, info.files.first())
        return read(info, KnowledgeIndex.fileOf(info.kind))
    }

    private fun read(info: GuideInfo, file: String): String? =
        resource("${KnowledgeIndex.dirOf(info.kind)}/${info.name}/$file")?.let { FrontMatter.parse(it.toString(Charsets.UTF_8)).second }

    /** Directory inside the sandbox (under `/opt/shiina/skills`), also the `source` argument of run_bundled_script, e.g. `skills/documents`, `skills/research`. Plugin skills do not use this entry point. */
    fun scriptSource(info: GuideInfo): String = when {
        info.kind == PLUGIN_KIND -> ""
        info.kind == PERSONAL_KIND -> if (info.imported && personal?.get(info.name)?.standardImport == true) ImportedSkillNote.scriptSource(info.name) else ""
        else -> "${KnowledgeIndex.dirOf(info.kind).substringAfterLast('/')}/${info.name}"
    }

    /**
     * Scripts to sync into the sandbox: for each entry with `scripts/manifest.json`, the manifest itself plus the files it lists.
     * Keys are paths relative to `/opt/shiina/skills`.
     */
    fun scriptFiles(): Map<String, ByteArray> {
        val out = sortedMapOf<String, ByteArray>()
        for (info in bundledItems) {
            val src = "${KnowledgeIndex.dirOf(info.kind)}/${info.name}"
            val manifest = resource("$src/scripts/manifest.json") ?: continue
            val dir = scriptSource(info)
            out["$dir/scripts/manifest.json"] = manifest
            for (e in ScriptManifest.parse(manifest.toString(Charsets.UTF_8))) resource("$src/${e.file}")?.let { out["$dir/${e.file}"] = it }
        }
        return out
    }

    /** Scripts marked runnable in the manifest (and of a runnable script type), as `directory/file`, e.g. `skills/documents/scripts/extract_pdf.py`. */
    fun runnableScripts(): Set<String> {
        val out = sortedSetOf<String>()
        for (info in bundledItems) {
            val manifest = resource("${KnowledgeIndex.dirOf(info.kind)}/${info.name}/scripts/manifest.json") ?: continue
            for (e in ScriptManifest.parse(manifest.toString(Charsets.UTF_8))) {
                if (e.runnable && ScriptManifest.interpreterFor(e.file) != null) out += "${scriptSource(info)}/${e.file}"
            }
        }
        return out
    }

    /** Whether built-in site knowledge declares site commands (if not, no site-command tool is provided). */
    fun hasSiteCommands(): Boolean = rows.any { it.kind == KnowledgeIndex.SITE && it.commands.isNotEmpty() }

    /**
     * Site commands declared by the site owning host [host], with script bodies; empty when none. Sites are recognized by the same rule as when injecting site knowledge ([SiteMatch], most specific domain first),),
     * and a recognized site with no commands means none, with no fallback to other sites.
     */
    fun siteCommands(host: String): List<SiteCommand> {
        val site = SiteMatch.best(host, rows.filter { it.kind == KnowledgeIndex.SITE }) { it.domains }.firstOrNull()
            ?: return emptyList()
        val dir = "${KnowledgeIndex.dirOf(KnowledgeIndex.SITE)}/${site.name}"
        return site.commands.mapNotNull { d ->
            resource("$dir/${d.file}")?.toString(Charsets.UTF_8)?.let { SiteCommand(site.name, d, SiteCommandFile.parse(d.file, it).body) }
        }
    }

    /** The pace written by the site knowledge for host [host]'s site (site recognition as in [siteCommands]); null when absent. */
    fun sitePace(host: String): String? =
        SiteMatch.best(host, rows.filter { it.kind == KnowledgeIndex.SITE }) { it.domains }.firstOrNull()?.pace

    /**
     * Apps and websites declared in personal skill [name]'s header, converted to package names and domains. Each item is recognized by App/site knowledge names and aliases (case-insensitive),),
     * recognized ones become the package name/domain registered by that knowledge, following the mutual App/site knowledge links (declaring the website counts even when actually done in its App););
     * unrecognized items that look like package names or domains (contain a dot, no spaces) stay as-is (self-learned skills write package names); others (display names, misspellings) do not count as declared,
     * so one unmatched item does not make this skill permanently unrecognizable as followed. Null when this personal skill does not exist (or is neither in use nor on trial).
     */
    fun skillPlaces(name: String): SkillPlaces? {
        val skill = personal?.get(name)?.takeIf { it.status == SkillStatus.active || it.status == SkillStatus.trial } ?: return null
        val meta = FrontMatter.parse(skill.markdown).first
        fun many(k: String) = (meta[k] as? List<*>)?.filterIsInstance<String>() ?: listOfNotNull((meta[k] as? String)?.takeIf { it.isNotEmpty() })
        fun known(kind: String, entry: String) = rows.filter { r ->
            r.kind == kind && (r.name.equals(entry, true) || r.aliases.any { it.equals(entry, true) } ||
                entry in r.packages || r.domains.any { it.equals(entry, true) })
        }
        fun raw(entry: String) = entry.takeIf { '.' in it && entry.none(Char::isWhitespace) }
        val entries = many("apps") + many("sites") + many("domains")
        val apps = entries.flatMap { known(KnowledgeIndex.APP, it) }.toMutableSet()
        val sites = entries.flatMap { known(KnowledgeIndex.SITE, it) }.toMutableSet()
        // App Registered mutually by App and site knowledge: the Bilibili App declares sites: [bilibili.com], and the site declares apps: [bilibili] apps: [bilibili]
        apps += sites.flatMap { s -> s.apps.flatMap { known(KnowledgeIndex.APP, it) } }
        sites += apps.flatMap { a -> a.sites.flatMap { known(KnowledgeIndex.SITE, it) } }
        val unresolved = entries.filter { e -> known(KnowledgeIndex.APP, e).isEmpty() && known(KnowledgeIndex.SITE, e).isEmpty() }.mapNotNull(::raw)
        return SkillPlaces(
            packages = apps.flatMap { it.packages }.toSet() + unresolved,
            domains = sites.flatMap { it.domains }.toSet() + unresolved,
        )
    }

    /** The pace written by the App knowledge owning package name [packageName] (the package name is in its packages); null when absent. */
    fun appPace(packageName: String): String? =
        rows.firstOrNull { it.kind == KnowledgeIndex.APP && packageName in it.packages }?.pace

    /** Package names of Apps that built-in App knowledge marks for throttled browsing (pace: careful) (the initial contents of the per-app action-pacing list in Settings). */
    fun carefulApps(): List<String> =
        rows.filter { it.kind == KnowledgeIndex.APP && it.pace == "careful" }.flatMap { it.packages }.sorted()

    private fun resource(rel: String): ByteArray? = loader.getResourceAsStream(rel)?.use { it.readBytes() }

    /** [body] is null: the SKILL.md header is missing, the name does not match, or the body is empty. */
    private class PersonalEntry(val info: GuideInfo, val body: String?)

    private fun personalEntries(): List<PersonalEntry> =
        personal?.list().orEmpty().filter { it.status == SkillStatus.active || it.status == SkillStatus.trial }.map { s ->
            val trialNote = if (s.status == SkillStatus.trial) "[Unverified personal skill draft: use it only as a trial; the result must be checked.]\n" else ""
            val trialTag = if (s.status == SkillStatus.trial) "[unverified: check the result when trying it] " else ""
            if (s.standardImport) {
                // Another standard format: keep the source text unchanged, take the stored name as authoritative, and fill a missing description by the same rules (see SkillMeta)
                val meta = SkillMeta.of(s.markdown)
                val text = rewrite(meta.body)
                return@map PersonalEntry(
                    GuideInfo(
                        kind = PERSONAL_KIND, name = s.name,
                        display = s.origin?.display ?: meta.display ?: meta.name?.takeIf { it != s.name } ?: s.name,
                        description = trialTag + meta.summary, aliases = meta.aliases, terms = emptyList(),
                        files = listOf(SKILL_FILE) + personal?.files(s.name).orEmpty(),
                        indexed = s.origin?.manualOnly != true && !meta.manualOnly, imported = true,
                    ),
                    text.takeIf { it.isNotBlank() || meta.description.isNotBlank() }?.let { trialNote + it },
                )
            }
            // Tool names written before a rename become current ones, so the model only reads usable names
            val (meta, body) = FrontMatter.parse(s.markdown).let { (m, b) -> m to rewrite(b) }
            fun one(k: String) = meta[k] as? String
            fun many(k: String) = (meta[k] as? List<*>)?.filterIsInstance<String>() ?: listOfNotNull(one(k)?.takeIf { it.isNotEmpty() })
            val valid = one("name") == s.name && body.isNotBlank()
            val demonstrated = TeachSkill.isDemonstrated(s)
            val demoNote = if (demonstrated) TeachSkill.USE_NOTE + "\n" else ""
            PersonalEntry(
                GuideInfo(
                    kind = PERSONAL_KIND, name = s.name, display = one("display")?.takeIf { it.isNotEmpty() } ?: s.name,
                    description = trialTag + (if (demonstrated) TeachSkill.INDEX_NOTE else "") + (one("description") ?: ""),
                    aliases = many("aliases"),
                    terms = many("apps") + many("domains"), files = listOf(SKILL_FILE),
                    apps = many("apps"), sites = many("sites") + many("domains"),
                    imported = s.imported,
                ),
                body.takeIf { valid }?.let { demoNote + trialNote + it },
            )
        }

    companion object {
        // IMP-034: the bundled index (KnowledgeIndex.RESOURCE) is build-time
        // immutable per ClassLoader, yet loadBundled() re-read + re-decoded
        // it on every call (per chat run in prepareToolAssembly, per
        // SkillsScreen edit validation, per KnowledgeScreen composition).
        // Memoize the decoded catalog by loader identity; the constructor's
        // bundledItems map still runs once. A different loader (tests'
        // fixtureLoader) is a different key — no cross-fixture bleed.
        private val bundledMemo = java.util.concurrent.ConcurrentHashMap<ClassLoader, GuideCatalog>()
        fun loadBundled(loader: ClassLoader = GuideCatalog::class.java.classLoader): GuideCatalog =
            bundledMemo.computeIfAbsent(loader) {
                val rows = it.getResourceAsStream(KnowledgeIndex.RESOURCE)?.use { KnowledgeIndex.decode(it.readBytes().toString(Charsets.UTF_8)) }
                GuideCatalog(it, rows.orEmpty())
            }

        /** Built-in catalog + personal skills + plugin skills; [rewrite] is the rewrite applied when loading a personal skill body (pre-rename tool names become current ones). */
        fun withPersonal(
            bundled: GuideCatalog,
            personal: PersonalSkills,
            rewrite: (String) -> String = { it },
            plugins: PluginSkills? = null,
        ): GuideCatalog =
            GuideCatalog(bundled.loader, bundled.rows, personal, rewrite, plugins)

        /** Built-in catalog + plugin skills only (tests, or scenarios without personal skills). */
        fun withPlugins(bundled: GuideCatalog, plugins: PluginSkills): GuideCatalog =
            GuideCatalog(bundled.loader, bundled.rows, null, { it }, plugins)

        private fun info(e: IndexEntry) = GuideInfo(
            kind = e.kind, name = e.name, display = e.display, description = e.description,
            aliases = e.aliases, terms = e.terms, files = listOf(KnowledgeIndex.fileOf(e.kind)) + e.files,
            apps = e.apps, sites = e.sites,
        )
    }
}
