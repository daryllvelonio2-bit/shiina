package com.example.shiina.core.learn.replay

import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.example.shiina.core.tool.LegacyNames
import com.example.shiina.core.tool.ToolIndex
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.ShiinaJson

/**
 * How a route recognises an element: ids are only valid within one screen read, so they are replaced by role, name, resource id, position (0-999) and index among its kind.
 * An empty [name] means do not match by name; a form like `{1}` means the name comes from a slot in this turn's original words.
 * [uniqueAtRecord]: at record time these features matched only this element on that screen.
 */
@Serializable
data class Selector(
    val role: String,
    val name: String,
    val resourceId: String?,
    val bounds: List<Int>,
    val ordinal: Int,
    val uniqueAtRecord: Boolean = false,
)

/** The anchor of one screen: foreground package + at most [RouteAnchors.MAX] segments of stable text. */
@Serializable
data class Anchors(val packageName: String?, val texts: List<String>)

/** [argsJson] has ids stripped; slots in typed text are written `{1}`. */
@Serializable
data class RouteStep(val tool: String, val argsJson: String, val target: Selector?, val before: Anchors, val after: Anchors)

/** A procedure that has succeeded before. [template] is the sentence after slot values in the original words were replaced with `{n}`. */
@Serializable
data class Route(
    val id: String,
    val template: String,
    val slots: Int,
    val packages: List<String>,
    val appVersions: Map<String, String>,
    val steps: List<RouteStep>,
    val successes: Int = 0,
    val consecutiveMisses: Int = 0,
    val missStep: Int? = null,
    /** The count of consecutive times this step could not be executed or judged for environmental reasons ([ReplayOutcome.Diverged.blocked]), and which step; too many also disables it (a route stuck for a long time no longer runs in vain every time). */
    val consecutiveBlocked: Int = 0,
    val blockedStep: Int? = null,
    val disabled: Boolean = false,
    val lastUsedMs: Long,
    /** The human-readable name: taken from the share title on import (numbered for a saved copy); learned routes have none, and the UI shows the template text. Not part of the fingerprint. */
    val title: String? = null,
)

/** The size caps for a route: steps and bytes written to disk. */
const val MAX_ROUTE_STEPS = 60
const val MAX_ROUTE_BYTES = 64 * 1024

/**
 * Routes recorded before a rename: old tool names in steps are replaced with the tool that can now be recorded in a route (the verbs present on several screens, taking the replayable set).
 * Current names stay; unrecognised ones are kept, and replay stops on them as "not a replayable action".
 */
fun Route.withCurrentToolNames(legacy: LegacyNames, tools: ToolIndex): Route {
    if (steps.all { tools[it.tool] != null }) return this
    return copy(steps = steps.map { st ->
        if (tools[st.tool] != null) st else legacy.resolve(st.tool) { tools[it]?.routable == true }?.let { st.copy(tool = it) } ?: st
    })
}

object RouteCodec {
    private val json = ShiinaJson.lenientKeysEncodeDefaults
    fun encode(r: Route): String = json.encodeToString(Route.serializer(), r)
    fun decode(s: String): Route = json.decodeFromString(Route.serializer(), s)
}

/** Take selectors and anchors from a screen read. */
object RouteAnchors {
    const val MAX = 3
    private const val MAX_LEN = 24
    /** Numbers, times, amounts and the like may change every time, so they are not anchors. */
    private val VOLATILE = Regex("[0-9¥$€£%]")
    private val LIST_ROLES = setOf("list", "grid", "recycler", "scroll")

    fun stable(text: String): Boolean {
        val t = text.trim()
        return t.length in 1..MAX_LEN && !VOLATILE.containsMatchIn(t)
    }

    private fun container(e: UiElement) = e.scrollable || e.role.lowercase() in LIST_ROLES

    private fun inside(e: UiElement, c: UiElement) = e !== c && e.bounds.size == 4 && c.bounds.size == 4 &&
        e.bounds[0] >= c.bounds[0] && e.bounds[1] >= c.bounds[1] && e.bounds[2] <= c.bounds[2] && e.bounds[3] <= c.bounds[3]

    /**
     * Text eligible to be an anchor, deduplicated in on-screen order, those with a resource id first. List and scrollable-area items are content (contacts, messages, products),
     * and text in input boxes is written by the user -- none of that counts; only the page's fixed frame (title bar, tabs, buttons) is taken.
     */
    fun texts(s: ScreenSnapshot): List<String> {
        val boxes = s.elements.filter(::container)
        return s.elements
            .filter { e -> !e.editable && !container(e) && boxes.none { inside(e, it) } && stable(e.name) }
            .sortedBy { it.resourceId == null }
            .map { it.name.trim() }.distinct()
    }

    fun before(s: ScreenSnapshot?, target: UiElement?): Anchors {
        if (s == null) return Anchors(null, emptyList())
        val self = target?.name?.trim()
        return Anchors(s.packageName, texts(s).filter { it != self }.take(MAX))
    }

    /** Text newly appearing after an action (not present on the pre-action screen). */
    fun after(before: ScreenSnapshot?, after: ScreenSnapshot): Anchors {
        val old = before?.let(::texts)?.toSet().orEmpty()
        return Anchors(after.packageName, texts(after).filter { it !in old }.take(MAX))
    }

    /**
     * The name in a selector: for input boxes only the hint text is kept (empty when absent), because that is the UI, not words the user typed;
     * other elements' names must be stable like anchors (short, no digits), otherwise the name is not stored and recognition relies on role, resource id and index.
     */
    fun storedName(e: UiElement): String = when {
        e.editable -> if (e.hint && stable(e.name)) e.name.trim() else ""
        stable(e.name) -> e.name.trim()
        else -> ""
    }

    fun selector(s: ScreenSnapshot, e: UiElement): Selector {
        val name = storedName(e)
        // Match by the stored features: with no stored name, compare only role and resource id
        fun same(x: UiElement) = x.role == e.role && x.resourceId == e.resourceId && (name.isEmpty() || x.name.trim() == e.name.trim())
        val ordinal = s.elements.takeWhile { it !== e }.count(::same)
        return Selector(e.role, name, e.resourceId, e.bounds, ordinal, uniqueAtRecord = s.elements.count(::same) == 1)
    }

    /** The smallest element containing the point (0-999); on a tie, prefer the clickable one. */
    fun elementAt(s: ScreenSnapshot, x: Int, y: Int): UiElement? = s.elements
        .filter { it.bounds.size == 4 && x in it.bounds[0]..it.bounds[2] && y in it.bounds[1]..it.bounds[3] }
        .minWithOrNull(compareBy<UiElement> { (it.bounds[2] - it.bounds[0]).toLong() * (it.bounds[3] - it.bounds[1]) }.thenBy { !it.clickable })
}

/** An effective write: ok and the UI changed, or typed text read back consistently; launching an app or opening a link counts as success (the port has already waited for the target in the foreground). */
fun effectiveWrite(verb: Verb?, result: JsonObject): Boolean {
    if (result["ok"] != JsonPrimitive(true)) return false
    return result["changed"] == JsonPrimitive(true) || result["verification"] == JsonPrimitive("match") ||
        (verb in OPENS && result["changed"] != JsonPrimitive(false))
}

/** Opening an app or a link: success means arriving at the target. */
internal val OPENS = setOf(Verb.LaunchApp, Verb.OpenLink)
