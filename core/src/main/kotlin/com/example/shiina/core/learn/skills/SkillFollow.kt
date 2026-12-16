package com.example.shiina.core.learn.skills

import com.example.shiina.core.learn.knowledge.SiteMatch
import com.example.shiina.core.learn.knowledge.SkillPlaces
import com.example.shiina.core.screen.observation.Place
import com.example.shiina.core.screen.observation.PlaceKind
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.tool.ToolIndex
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.argStr
import com.example.shiina.core.tool.parseArgs
import com.example.shiina.core.tool.placeAfter
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject

/**
 * Which personal skills this run actually followed. Having read one via `skill_read` only shows it was looked at; results must be credited to skills actually followed (#569):
 *
 * 1. After reading it, successfully acted (tap, type, open an app, open a web page, run a command, ..., see [ACTION_VERBS]); answering or giving up right after reading does not count.
 * 2. When a skill's header declares an app or website, a successful action in the same run must be confirmable as happening in one of those places.
 *
 * Everything is counted from what actually happened in the run record, not from the model's own declarations. Prefer under-crediting: missing one only means this run is not credited, while a mistaken credit can get a good skill suspended.
 */
object SkillFollow {
    /** [places] gives the apps and websites a skill declares; null when the skill is unknown, counted as declaring none. */
    fun followed(events: List<RunEvent>, used: List<RunEvent.SkillUsed>, tools: ToolIndex, places: (String) -> SkillPlaces?): Set<String> =
        used.groupBy { it.name }.filter { (name, reads) ->
            val readAt = reads.minOf { it.atMs }
            actedAfter(events, readAt, tools, places(name) ?: SkillPlaces())
        }.keys

    private fun actedAfter(events: List<RunEvent>, at: Long, tools: ToolIndex, places: SkillPlaces): Boolean {
        val domains = places.domains.toList()
        return events.filterIsInstance<RunEvent.ToolResult>().any { result ->
            val verb = tools.verb(result.tool)
            if (result.atMs <= at || verb !in ACTION_VERBS) return@any false
            val content = parseArgs(result.resultJson)
            if (content["ok"] != JsonPrimitive(true)) return@any false
            if (!places.declared) return@any true
            val place = actionPlace(verb, content) ?: return@any false
            when (place.kind) {
                PlaceKind.App -> place.name in places.packages
                PlaceKind.Site -> SiteMatch.score(place.name, domains) != null
                else -> false
            }
        }
    }

    private fun actionPlace(verb: Verb?, content: JsonObject): Place? {
        content.argStr("actionApp")?.let { return Place.app(it) }
        content.argStr("actionSite")?.let { return Place.site(it) }
        if (verb == Verb.LaunchApp) {
            val opened = content["opened"] as? JsonObject
            opened?.takeUnless { it["picker"] == JsonPrimitive(true) || it["needsUser"] == JsonPrimitive(true) }
                ?.argStr("package")?.let { return Place.app(it) }
        }
        if (verb != Verb.LaunchApp && verb != Verb.Navigate &&
            (content["effect"] as? JsonObject)?.argStr("kind") == "place_changed") return null
        return placeAfter(verb, content)
    }
}
