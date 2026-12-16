package com.example.shiina.core.learn.knowledge

enum class Surface { Android, Web, Desktop }

/** One App (APP.md, [Surface.Android]) or site (SITE.md, [Surface.Web]) knowledge entry. */
data class KnowledgeEntry(
    val name: String,
    val display: String,
    val surface: Surface,
    val packages: List<String>,
    val domains: List<String>,
    val aliases: List<String>,
    val open: String?,
    val description: String,
    val body: String?,
    /** Mapping from aliases to their own package names when one App has several package names (e.g. 'Meituan Food Delivery' to its standalone food-delivery package). */
    val packageAliases: Map<String, String> = emptyMap(),
    /** Pages verified on a real device and reachable directly via open_link; written in headers as `links: ["name | uri", "name | uri | package name", ...]`. */
    val links: List<Link> = emptyList(),
    /** Entry name of the same service's other surface: App entries name their site, site entries name their App. */
    val related: List<String> = emptyList(),
    /**
     * App entries: the domains of their linked sites (taken from those SITE.md files' domains). https links on these domains may specify opening in this App,
     * and whether to accept is decided by the system on the spot from the link scopes the App itself declares (see LinkPolicy.onSite); site entries are empty.
     */
    val webDomains: List<String> = emptyList(),
    /** Site-command declarations (sites only); script bodies come from [GuideCatalog.siteCommands]. */
    val commands: List<SiteCommandDecl> = emptyList(),
    /** The body carries a Shiina self-learned, not-yet-verified App-knowledge trial draft. */
    val trial: Boolean = false,
) {
    /** Name shared by a service's App and site: when the site links an App, take the App's name. */
    val service: String get() = if (surface == Surface.Web) related.firstOrNull() ?: name else name
}

/** A directly reachable link; web links must carry [packageName] (which App opens it). */
data class Link(val name: String, val uri: String, val packageName: String? = null)
