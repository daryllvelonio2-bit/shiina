package com.example.shiina.core.agent

import com.example.shiina.core.safety.guard.DIAGNOSTIC_VERBS
import com.example.shiina.core.screen.observation.Place
import com.example.shiina.core.screen.observation.PlaceKind
import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.tool.Verb

/** Reference material to look up after a tool result, based on it. */
internal sealed interface KnowledgeLookup {
    /** Material for the foreground app. */
    data class App(val pkg: String) : KnowledgeLookup
    /** Material for a website; [host] is already lowercased with www. stripped, looked up only on first entry to each site. */
    data class Site(val host: String) : KnowledgeLookup
}

/**
 * What follows a tool result: which caption goes with an attached image, and which reference material to look up on arriving somewhere. Pure function.
 */
internal object NoticePolicy {
    /** Viewing the UI on the web, reading a page, opening a webpage: arrived at that site. */
    private val SITE_RESULT_VERBS = setOf(Verb.Observe, Verb.ListElements, Verb.Navigate, Verb.ReadPage)

    /** Caption for an image attached to the result; [offScreen] true means an image file read by a tool that does not touch the screen, not a screen capture. */
    fun imageNote(verb: Verb?, offScreen: Boolean): String = when {
        // Replay-resent images placed here count as new images for trimming
        verb == Verb.ViewPastScreens -> Feedback["recalled_note"]
        offScreen -> Feedback["file_image_note"]
        verb in DIAGNOSTIC_VERBS -> Feedback["screenshot_note"]
        // Screen auto-attached after a successful action; only it is the latest, earlier screens become replayable placeholders
        else -> Feedback["action_frame_note"]
    }

    /**
     * Reference material to look up after arriving at [place]: viewing an app's UI means looking up that app; viewing the UI on the web, reading a page, or opening a webpage means looking up that site by domain.
     * Whether the same site was already looked up is tracked by the caller. [ok] is whether this call succeeded.
     */
    fun knowledgeAfter(verb: Verb?, place: Place?, ok: Boolean): List<KnowledgeLookup> = when {
        place == null -> emptyList()
        // Viewing the UI, listing elements, or opening an app: on arriving at that app, look up its material. Apps opened that were not in the opening top 3 are added here (the same item is never injected twice).
        place.kind == PlaceKind.App && (verb == Verb.Observe || verb == Verb.ListElements || verb == Verb.LaunchApp) -> listOf(KnowledgeLookup.App(place.name))
        place.kind == PlaceKind.Site && verb in SITE_RESULT_VERBS && ok -> listOf(KnowledgeLookup.Site(place.name.lowercase().removePrefix("www.")))
        else -> emptyList()
    }
}
