package com.example.shiina.core.learn.replay

import com.example.shiina.core.miniapp.PageValues

/** Procedures that have been learned. */
interface RouteStore {
    fun all(): List<Route>
    fun put(r: Route)
    fun remove(id: String)
    fun clear()
    fun count(): Int

    /** Read [id]'s entry, transform it, write it back; [change] returning null means no change. Implementations used concurrently must lock as a whole, so no other change can intervene between read and write. */
    fun update(id: String, change: (Route) -> Route?) {
        all().firstOrNull { it.id == id }?.let(change)?.let(::put)
    }

    /** When a route with the same template already exists (compared in the original characters, miniapp page-value markers not counting as different, see [sameTemplate]), replace the old route with the new one (see [replacing]). Concurrent implementations must lock as a whole. */
    fun putReplacing(r: Route) {
        val old = all().filter { sameTemplate(it, r) }
        put(replacing(r, old))
        old.filter { it.id != r.id }.forEach { remove(it.id) }
    }
}

/** Restore a disabled route: clear its failure count, so it can be followed again next time. */
fun Route.restored(): Route = copy(disabled = false, consecutiveMisses = 0, missStep = null, consecutiveBlocked = 0, blockedStep = null)

/** The run-record entry for "a route was just disabled" ([com.example.shiina.core.run.record.RunEvent.State]'s name, detail is the route id). */
const val ROUTE_DISABLED_STATE = "route_disabled"

/** The same template: compared in the original characters (miniapp page values carry an invisible pair of markers, see [PageValues]). */
fun sameTemplate(a: Route, b: Route): Boolean = PageValues.plain(a.template) == PageValues.plain(b.template)

/** The same path: every step's tool, parameters and target are the same (anchors vary slightly per screen read and do not count). */
fun samePath(a: Route, b: Route): Boolean =
    a.steps.size == b.steps.size && a.steps.zip(b.steps).all { (x, y) -> x.tool == y.tool && x.argsJson == y.argsJson && x.target == y.target }

/**
 * What a new route carries over when replacing an old route with the same template: success count takes the maximum; an unchanged path keeps the failure count and disabled state
 * (where the same path previously mismatched must not be erased by a fresh record); a changed path is a new procedure, and its failure count starts from zero. A name the new route lacks is carried over from the old one.
 */
fun replacing(r: Route, old: List<Route>): Route {
    val successes = maxOf(r.successes, old.maxOfOrNull { it.successes } ?: 0)
    // A name (the title taken on import) that the new route lacks is carried over from the old route
    val title = r.title ?: old.firstNotNullOfOrNull { it.title }
    val same = old.firstOrNull { samePath(it, r) } ?: return r.copy(successes = successes, title = title)
    return r.copy(successes = successes, consecutiveMisses = same.consecutiveMisses, missStep = same.missStep,
        consecutiveBlocked = same.consecutiveBlocked, blockedStep = same.blockedStep, disabled = same.disabled, title = title)
}
