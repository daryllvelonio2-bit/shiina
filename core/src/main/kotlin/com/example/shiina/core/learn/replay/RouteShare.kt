package com.example.shiina.core.learn.replay

import com.example.shiina.core.miniapp.PageValues
import com.example.shiina.core.tool.ToolIndex
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.security.MessageDigest

/**
 * A route shared out: the local route as-is ([route]), plus a human-readable name and description.
 * The route format itself carries no personal data (see [RouteAnchors]: input boxes store only hint text, variable parts of the original words are parameterised into slots,
 * anchors exclude numbers and amounts); before sharing, the UI shows the whole content to the user for confirmation; on import it first passes [RouteShareLint],
 * so what can be rejected at import time (unknown or unreplayable tools, fingerprint mismatch, over limits) does not wait until runtime.
 */
@Serializable
data class RouteShare(
    /** The shared format version; import only recognises versions it knows. */
    val schema: Int = SCHEMA,
    val route: Route,
    val title: String,
    val summary: String = "",
    /** The path fingerprint computed by [RouteFingerprint]: the publishing side deduplicates by it (already shared by someone, no need to upload again), and the importing side checks the content was not altered. */
    val fingerprint: String,
) {
    init {
        require(schema == SCHEMA) { "unsupported route share schema: $schema" }
    }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        const val SCHEMA = 1
        private val json = ShiinaJson.lenientKeysEncodeDefaults

        /** What leaves the app in a share is the original text: miniapp page-value markers in the template (see [PageValues]) are removed. */
        fun of(route: Route, title: String, summary: String = ""): RouteShare {
            val shared = route.copy(template = PageValues.plain(route.template))
            return RouteShare(route = shared, title = title, summary = summary, fingerprint = RouteFingerprint.of(shared))
        }

        fun decode(s: String): RouteShare = json.decodeFromString(serializer(), s)
    }
}

/**
 * Path fingerprint: a hashed form of [samePath] semantics -- each step's tool, parameters and target, plus the template, slot count and apps involved.
 * Anchors are not in the fingerprint (screen reads vary slightly each time, which does not count as different; consistent with [samePath]), so the same route recorded
 * on different devices and systems has the same fingerprint, and the publishing side deduplicates by it. The encoding is written field by field, not relying on a data class toString,
 * guaranteeing stability across versions.
 */
object RouteFingerprint {
    fun of(r: Route): String {
        val d = MessageDigest.getInstance("SHA-256")
        fun line(vararg parts: String) {
            d.update(parts.joinToString("\u0000").toByteArray())
            d.update(LINE)
        }
        line(*r.packages.sorted().toTypedArray())
        // The template is computed in the original characters (miniapp page-value markers do not count as different, see PageValues)
        line(PageValues.plain(r.template), r.slots.toString())
        r.steps.forEach { s -> line(s.tool, s.argsJson, s.target?.encoded().orEmpty()) }
        return d.digest().joinToString("") { "%02x".format(it) }
    }

    private fun Selector.encoded(): String =
        listOf(role, name, resourceId.orEmpty(), bounds.joinToString(","), ordinal.toString(), uniqueAtRecord.toString())
            .joinToString("\u0000")

    private val LINE = byteArrayOf(0x0a)
}

/**
 * Import validation: structural hard constraints are rejected here; soft ones (anchors mismatching after a UI redesign) are handled by runtime mismatch fallback
 * and by version evolution of "whoever got it working updates it", and are not blocked here. An empty returned problem list means it can be accepted.
 */
object RouteShareLint {
    fun check(share: RouteShare, tools: ToolIndex): List<String> {
        val problems = mutableListOf<String>()
        val r = share.route
        if (share.title.isBlank()) problems += "title is blank"
        if (r.template.isBlank()) problems += "template is blank"
        if (r.slots < 0) problems += "negative slot count"
        if (r.disabled) problems += "route is disabled"
        if (r.steps.size > MAX_ROUTE_STEPS) problems += "too many steps: ${r.steps.size} > $MAX_ROUTE_STEPS"
        if (share.encode().toByteArray(Charsets.UTF_8).size > MAX_ROUTE_BYTES) problems += "share exceeds $MAX_ROUTE_BYTES bytes"
        if (RouteFingerprint.of(r) != share.fingerprint) problems += "fingerprint does not match content"
        r.steps.forEachIndexed { i, s ->
            val info = tools[s.tool]
            when {
                info == null -> problems += "step ${i + 1}: unknown tool ${s.tool}"
                !info.routable -> problems += "step ${i + 1}: ${s.tool} is not a replayable action"
            }
            if (jsonObject(s.argsJson) == null) problems += "step ${i + 1}: args are not a JSON object"
        }
        return problems
    }

    /**
     * The apps a route will actually touch (package names recorded in anchors): when reviewing "is this exactly the declared task",
     * the apps written in the declaration must cover it, and a step reaching an app outside the declaration must be blocked. Package names on the screens before and after every step count (as in
     * the part of [Route.packages] that takes anchor package names): when a tap jumps into another app, that app appears only in this step's after screen (there is no next step's before after the last step).
     */
    fun touchedPackages(share: RouteShare): Set<String> =
        share.route.steps.flatMap { listOfNotNull(it.before.packageName, it.after.packageName) }.toSet()

    private val json = ShiinaJson.lenientKeys

    private fun jsonObject(s: String): JsonObject? = try {
        Json.parseToJsonElement(s.ifBlank { "{}" }) as? JsonObject
    } catch (e: SerializationException) {
        null
    }
}
