package com.example.shiina.core.learn.replay

import com.example.shiina.core.miniapp.PageValues
import com.example.shiina.core.tool.ToolIndex
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Import failed: [kind] lets the UI choose its wording, [problems] are the per-item problems found by [RouteShareLint]. */
class RouteImportException(val kind: Kind, val problems: List<String> = emptyList()) :
    IllegalArgumentException("${kind.name}${if (problems.isEmpty()) "" else ": " + problems.joinToString("; ")}") {
    enum class Kind {
        /** Not a shared route (not JSON, missing fields, wrong field types). */
        NotRoute,
        /** This version does not recognise the share format version. */
        Unsupported,
        /** Recognisable, but does not pass [RouteShareLint]. */
        Invalid,
    }
}

/**
 * Export and import of routes (Settings > remembered action routes): export as [RouteShare] JSON text; import parses and validates first,
 * then, after preview confirmation, turns it into a local route. Files/text only, through no registry.
 */
object RouteImport {
    /** The human-readable name in lists and shares: the title taken on import, or the template text when absent. */
    fun displayName(r: Route): String = r.title?.takeIf { it.isNotBlank() } ?: PageValues.plain(r.template)

    /** Export: the route's own usage record (success/failure counts, disabled state, last used time) does not go out. */
    fun export(route: Route): RouteShare = RouteShare.of(
        route.copy(successes = 0, consecutiveMisses = 0, missStep = null, consecutiveBlocked = 0, blockedStep = null, disabled = false, lastUsedMs = 0L),
        displayName(route),
    )

    /**
     * Parse text shared by someone else: take from the first `{` to the last `}` (text forwarded through chat apps often carries words before and after),
     * then apply [RouteShareLint]. Throws [RouteImportException] on failure.
     */
    fun parse(text: String, tools: ToolIndex): RouteShare {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) throw RouteImportException(RouteImportException.Kind.NotRoute)
        val body = text.substring(start, end + 1)
        val obj = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        if (obj == null || obj["route"] !is JsonObject) throw RouteImportException(RouteImportException.Kind.NotRoute)
        val schema = (obj["schema"] as? JsonPrimitive)?.intOrNull
        if (schema != null && schema != RouteShare.SCHEMA) throw RouteImportException(RouteImportException.Kind.Unsupported)
        val share = try {
            RouteShare.decode(body)
        } catch (e: IllegalArgumentException) {
            throw RouteImportException(RouteImportException.Kind.NotRoute)
        }
        val problems = RouteShareLint.check(share, tools)
        if (problems.isNotEmpty()) throw RouteImportException(RouteImportException.Kind.Invalid, problems)
        return share
    }

    /** On accepting, store it as a local route: new id, name from the share title, usage record starting from zero. */
    fun toLocal(share: RouteShare, id: String, nowMs: Long, title: String = share.title): Route = share.route.copy(
        id = id, title = title, successes = 0, consecutiveMisses = 0, missStep = null, consecutiveBlocked = 0, blockedStep = null, disabled = false, lastUsedMs = nowMs,
    )

    /** On overwrite, [route] uses the id of the route in the confirmation dialog and carries over that route's usage record. */
    fun save(store: RouteStore, route: Route, overwrite: Boolean) {
        if (overwrite) store.update(route.id) { replacing(route, listOf(it)) }
        else store.put(route)
    }

    /** Find a route that an overwrite might replace, by template. */
    fun duplicates(route: Route, existing: List<Route>): List<Route> = existing.filter { sameTemplate(it, route) }

    /**
     * The name for a saved copy: [base] when free, otherwise `base (2)`, `base (3)`, ... taking the first free one;
     * when [base] itself already ends in ` (n)`, numbering continues from the original name instead of stacking into `X (2) (2)`.
     */
    fun copyName(base: String, taken: Collection<String>): String {
        if (base !in taken) return base
        val root = NUMBERED.matchEntire(base)?.groupValues?.get(1) ?: base
        return generateSequence(2) { it + 1 }.map { "$root ($it)" }.first { it !in taken }
    }

    private val NUMBERED = Regex("(.*) \\((\\d+)\\)")
}
