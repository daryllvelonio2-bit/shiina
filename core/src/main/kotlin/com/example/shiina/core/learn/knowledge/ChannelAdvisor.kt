package com.example.shiina.core.learn.knowledge

import com.example.shiina.core.net.UrlHost

/**
 * Facts for choosing a channel: installed package names, site hostnames signed in to in Shiina, whether the built-in browser is usable,
 * and site hostnames that recently hit human verification or access blocks in Shiina.
 */
data class ChannelFacts(
    val installed: Set<String>,
    val loggedInSites: Set<String>,
    val webAvailable: Boolean,
    val challengedSites: Set<String> = emptySet(),
)

/** One 'available channels' line at the start of a task: code supplies only facts; the model chooses by the web rules. */
object ChannelAdvisor {
    private const val HEADER = "Available channels: "
    /** Only the first few are listed, comparable to the maximum reference materials injected per task. */
    private const val MAX_CHANNELS = 3

    /**
     * Example: 'Available channels: Xiaohongshu - App: installed (com.xingin.xhs), with an App procedure; Web: xiaohongshu.com, with a web procedure, signed in in Shiina (m.xiaohongshu.com)'.
     * [entries] in match order, taking only the first [MAX_CHANNELS] channels. Null when there is nothing to say.
     */
    fun line(entries: List<KnowledgeEntry>, skills: GuideCatalog?, facts: ChannelFacts): String? {
        val parts = entries.groupBy { it.service }.mapNotNull { (name, same) -> channel(name, same, skills, facts) }.take(MAX_CHANNELS)
        if (parts.isEmpty()) return null
        return HEADER + parts.joinToString(" | ")
    }

    private fun channel(name: String, same: List<KnowledgeEntry>, skills: GuideCatalog?, facts: ChannelFacts): String? {
        val packages = same.flatMap { it.packages }.distinct()
        // App The site name related to an App entry is the site's main domain
        val domains = same.flatMap { it.domains + if (it.surface == Surface.Android) it.related else emptyList() }.map { it.trim().lowercase().removePrefix("www.") }.filter { it.isNotEmpty() }.distinct()
        val app = if (packages.isEmpty()) null else {
            val state = packages.firstOrNull { it in facts.installed }?.let { "app: installed ($it)" } ?: "app: not installed"
            if (skills?.hasRoute(name, "android") == true) "$state, known way to do it in the app" else state
        }
        val web = domains.firstOrNull()?.takeIf { facts.webAvailable }?.let { d ->
            fun ofSite(hosts: Set<String>) = hosts.firstOrNull { s -> domains.any { dd -> UrlHost.sameSite("https://$dd", "https://$s") } }
            val loggedIn = ofSite(facts.loggedInSites)
            val challenged = ofSite(facts.challengedSites)
            val notes = listOfNotNull(
                "known way to do it on the web".takeIf { skills?.hasRoute(name, "browser") == true },
                loggedIn?.let { "signed in within Shiina ($it)" },
                challenged?.let { "recently hit a verification or block here ($it); the user can clear this site's data in settings" },
            )
            (listOf("web: $d") + notes).joinToString(", ")
        }
        if (app == null && web == null) return null
        return "${same.first().display} — " + listOfNotNull(app, web).joinToString("; ")
    }
}
