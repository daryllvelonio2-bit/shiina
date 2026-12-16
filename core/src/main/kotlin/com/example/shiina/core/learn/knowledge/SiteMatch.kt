package com.example.shiina.core.learn.knowledge

/**
 * Which site knowledge a host belongs to: by an entry's domains, a host matches if it equals a domain or is a subdomain of it;
 * when several match, the longest matching domain wins (the most specific, e.g. shop.example.com beats example.com).
 * Both site-knowledge injection (KnowledgeStore.byDomain) and site-command lookup (GuideCatalog.siteCommands) use it, and both sides recognise the same set.
 */
object SiteMatch {
    /** The length of the longest domain in [domains] that [host] matches; null when none match. */
    fun score(host: String, domains: List<String>): Int? {
        val h = host.lowercase().removePrefix("www.")
        return domains.map { it.lowercase() }.filter { h == it || h.endsWith(".$it") }.maxOfOrNull { it.length }
    }

    /** The most specific items in [items] matching [host] (ties are all kept, order unchanged); empty when none match. */
    fun <T> best(host: String, items: List<T>, domains: (T) -> List<String>): List<T> {
        val scored = items.mapNotNull { i -> score(host, domains(i))?.let { i to it } }
        val top = scored.maxOfOrNull { it.second } ?: return emptyList()
        return scored.filter { it.second == top }.map { it.first }
    }
}
