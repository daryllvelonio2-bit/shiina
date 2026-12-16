package com.example.shiina.core.screen.uistate

import kotlin.math.hypot
import kotlin.math.min

/**
 * One screen for the model: [elements]' refs have been replaced with model refs, [snapshotId] is this screen's prefix plus a sequence ("p1", "w2"...);
 * [port] is the snapshot as the port gave it, [toPort] maps model ref -> port ref.
 */
data class ModelSnapshot(
    val snapshotId: String,
    val port: ScreenSnapshot,
    val elements: List<UiElement>,
    val toPort: Map<String, String>,
) {
    /** The snapshot with model refs; irreversibility judgment and coordinate conversion both use it. */
    val screen: ScreenSnapshot by lazy {
        val refs = toPort.entries.associate { (model, original) -> original to model }
        port.copy(
            snapshotId = snapshotId,
            elements = elements,
            windows = port.windows.map { window -> window.copy(nodes = window.nodes.map { it.withRefs(refs) }) },
        )
    }
}

/** Why a ref could not be resolved; [wire] is written as `cause` in the tool result. */
enum class StaleCause(val wire: String) {
    /** The snapshotId was never issued by this screen, or is too old and no longer remembered. */
    SnapshotUnknown("snapshot_unknown"),
    /** The ref only existed after the given screen: a new ref paired with an old snapshotId. */
    RefNotInSnapshot("ref_not_in_snapshot"),
    /** The ref is not on the latest screen: the element is gone, or the ref was mistyped. */
    RefRetired("ref_retired"),
    /** The ref is still there, but the element moved far from where it was on the screen the model saw. */
    ElementMoved("element_moved"),
}

sealed interface Resolved {
    /** [relocated]: the model gave an older screen's snapshotId, and the ref still points at the same element on the latest screen. */
    data class Current(val portRef: String, val portSnapshotId: String, val relocated: Boolean) : Resolved
    data class Stale(val cause: StaleCause) : Resolved
}

/** Maximum center displacement allowed when reusing an old ref: this fraction of the screen's short edge (matching the port relocation cap). */
const val STABLE_REF_MAX_SHIFT = RELOCATE_MAX_SHIFT

/** How many screens back an old snapshotId can still be translated; earlier ones count as expired. */
private const val KEEP_CENTERS = 20

/**
 * Stable element refs across screen reads. Port refs are valid only within one read; here, unchanged elements in adjacent screens keep the same model ref,
 * translated back to port refs at action time, while the port still handles expiry and relocation.
 *
 * Reusing an old ref is no looser than the port's relocation ([relocate]): the key (role + name + resource ID) is unique in both old and new screens,
 * the foreground app did not change, the preceding named element in traversal order (the context) is the same or the page as a whole did not move and it is still in place,
 * and center displacement is at most [STABLE_REF_MAX_SHIFT] of the short edge; list elements (inside a scrollable container) additionally require that the page did not scroll and they did not move.
 * Repeated same-named list elements (a row of "Follow" buttons) always get new refs: after scrolling, the same position is a different row.
 * Elements with neither name nor resource ID cannot be recognized as the same, so they also get new refs. Refs increase monotonically within a task, and retired ones are never reused.
 *
 * snapshotId is [prefix] plus a sequence: one prefix per screen, so the ref shows which screen it belongs to.
 */
class RefStabilizer(private val prefix: String = "s") {
    private var nextRef = 1
    private var count = 0
    var latest: ModelSnapshot? = null
        private set
    /** On which screen each ref on the latest screen first appeared; once a ref disappears from a screen it never returns, so it exists continuously in [born, latest screen]. */
    private var born = mapOf<String, Int>()
    /** Centers of each model ref over the last [KEEP_CENTERS] screens; limits cumulative displacement when translating old snapshotIds. */
    private val centers = LinkedHashMap<Int, Map<String, Pair<Int, Int>>>()

    fun next(port: ScreenSnapshot): ModelSnapshot {
        val n = ++count
        val prev = latest?.takeIf { it.port.packageName == port.packageName }
        val shortSide = min(port.width, port.height)
        val before = prev?.let { locators(it.screen) }.orEmpty()
        val after = locators(port)
        val still by lazy { stationary(before, after, shortSide * SAME_SPOT_SHIFT) }
        val prevByKey = prev?.elements?.withIndex()?.groupBy { key(it.value) }.orEmpty()
        val newCount = port.elements.groupingBy(::key).eachCount()
        val toPort = LinkedHashMap<String, String>()
        val bornNow = HashMap<String, Int>()
        val elements = port.elements.mapIndexed { i, e ->
            val k = key(e)
            val old = prevByKey[k]?.singleOrNull()?.takeIf { (j, _) ->
                identifiable(e) && newCount[k] == 1 && relocate(before[j], before, after, shortSide) == Relocation.Found(i) &&
                    // List items are reused: only counts as the same when the page did not scroll and it is still in place
                    (!(before[j].inList || after[i].inList) || (still && shift(before[j], after[i]) <= shortSide * SAME_SPOT_SHIFT))
            }?.value
            val ref = old?.ref ?: "@e${nextRef++}"
            bornNow[ref] = born[ref] ?: n
            toPort[ref] = e.ref
            e.copy(ref = ref)
        }
        born = bornNow
        centers[n] = elements.associate { it.ref to (it.centerX to it.centerY) }
        while (centers.size > KEEP_CENTERS) centers.remove(centers.keys.first())
        return ModelSnapshot("$prefix$n", port, elements, toPort).also { latest = it }
    }

    fun resolve(ref: String, snapshotId: String): Resolved {
        val cur = latest ?: return Resolved.Stale(StaleCause.SnapshotUnknown)
        val n = snapshotId.removePrefix(prefix).takeIf { snapshotId.startsWith(prefix) }?.toIntOrNull()
            ?: return Resolved.Stale(StaleCause.SnapshotUnknown)
        if (n < 1 || n > count) return Resolved.Stale(StaleCause.SnapshotUnknown)
        // A too-old screen kept not even which refs existed then: report snapshot_unknown first, never misreport an unknown/retired ref as ref_retired.
        if (n != count && n !in centers) return Resolved.Stale(StaleCause.SnapshotUnknown)
        // The ref must truly belong to that screen; mistyped combinations from the model are not let through
        val from = born[ref] ?: return Resolved.Stale(StaleCause.RefRetired)
        if (from > n) return Resolved.Stale(StaleCause.RefNotInSnapshot)
        val portRef = cur.toPort[ref] ?: return Resolved.Stale(StaleCause.RefRetired)
        if (n != count) {
            // Small moves between screens can add up to a far move: count from the screen the model saw
            val then = centers[n]?.get(ref) ?: return Resolved.Stale(StaleCause.SnapshotUnknown)
            val now = centers[count]?.get(ref) ?: return Resolved.Stale(StaleCause.SnapshotUnknown)
            val limit = min(cur.port.width, cur.port.height) * STABLE_REF_MAX_SHIFT
            if (hypot((then.first - now.first).toDouble(), (then.second - now.second).toDouble()) > limit) return Resolved.Stale(StaleCause.ElementMoved)
        }
        return Resolved.Current(portRef, cur.port.snapshotId, relocated = n != count)
    }

    private fun identifiable(e: UiElement) = e.name.isNotBlank() || !e.resourceId.isNullOrBlank()

    private fun key(e: UiElement) = e.role + "\u0000" + e.name + "\u0000" + (e.resourceId ?: "")

    private fun shift(a: ElementLocator, b: ElementLocator) =
        hypot((a.centerX - b.centerX).toDouble(), (a.centerY - b.centerY).toDouble())

    /**
     * The same features as when the port reads a screen: the context is the preceding named element in traversal order;
     * an element whose center falls inside another scrollable element's bounds counts as in a list (port snapshots have no parent-child relation, so this is inferred from bounds).
     */
    private fun locators(s: ScreenSnapshot): List<ElementLocator> {
        val panes = s.elements.filter { it.scrollable && it.bounds.size == 4 }
        var last: String? = null
        return s.elements.map { e ->
            val x = normalize(e.centerX, s.width); val y = normalize(e.centerY, s.height)
            val inList = panes.any { p -> p !== e && x in p.bounds[0]..p.bounds[2] && y in p.bounds[1]..p.bounds[3] }
            ElementLocator(e.role, e.name, e.resourceId, e.centerX, e.centerY, last, e.hint, inList)
                .also { if (e.name.isNotBlank()) last = e.name }
        }
    }
}
