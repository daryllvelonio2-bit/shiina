package com.example.shiina.core.screen.uistate


/**
 * One set of same-named verb tools for a kind of screen (phone, web...): names are `<id>_<verb>`, parameter shapes are the same, and descriptions and allowed values are given per set.
 * Each surfaced capability provides one set; with no port attached, the tools are still registered (findable by name), just not offered.
 */
class ScreenFamily(
    /** The capability's id, also the prefix of this set's tool names. */
    val id: String,
    /** This screen's read-ref prefix; used to judge refs whose screen cannot be recognized. */
    val snapshotPrefix: String,
    /** The field reporting "where" in read results. */
    val placeKey: String = APP_PLACE,
    /** Keys press_key can press; null means unrestricted. */
    val keys: Set<Int>? = null,
    /** Explanation to the model when [keys] are not allowed. */
    val keysHint: String? = null,
    /** Experience routes record its actions and replay them. */
    val routable: Boolean = false,
    /** Tools in this set whose results are text, callable by `shiina phone` in the sandbox. */
    val sandboxCallable: Boolean = false,
    /** Descriptions for these verbs use this screen's own copies (prompts/tools/<id>_<verb>.md); the rest use shared templates. */
    val ownPrompts: Set<String> = emptySet(),
    /** Explanation to the model when nothing is open on this screen yet (a feedback key). */
    val emptyHint: String = "empty_screen",
) {
    /** Tool name in this set that performs the [base] action. */
    fun tool(base: String) = "${id}_$base"

    companion object {
        const val APP_PLACE = "currentApp"
        const val SITE_PLACE = "currentSite"
    }
}

/** A screen with an attached port, provided by a surfaced capability. */
class Surface(
    val family: ScreenFamily,
    /** This screen's reads and actions go through it. */
    val screen: ScreenPort,
    /** How the confirmation declaration's app field should be written on this screen: throws ArgError when wrong, returns the canonical form when right. */
    val declaredTarget: (String) -> String,
    /** What the declaration's app field says on this screen (used in tool parameter descriptions). */
    val targetNote: String,
    /** This screen's current variant as written in the run state (such as a web page's mobile or desktop variant); null when absent. */
    val mode: (suspend () -> String?)? = null,
) {
    val id: String get() = family.id
}

/**
 * Which screen is being operated on: during a call, the screen it acts on ([enter] to [leave]); with no call in progress, the most recently successfully operated screen, and the first screen at task start.
 * Only used to default where a screen is not named (confirmation, takeover, verification evidence, waiting for UI stability); forwards no calls. Calls may nest (actions inside page scripts).
 */
class SurfaceFocus(val surfaces: List<Surface>) {
    init {
        require(surfaces.isNotEmpty()) { "need at least one surface" }
    }

    /** The most recently successfully operated screen. */
    @Volatile private var settled: Surface = surfaces.first()
    private val acting = ArrayDeque<Surface>()

    val current: Surface get() = synchronized(acting) { acting.lastOrNull() } ?: settled

    operator fun get(id: String): Surface? = surfaces.firstOrNull { it.id == id }

    /** A call begins, acting on screen [id]; when it is not a screen or none is given, keep the current one. */
    fun enter(id: String?) {
        val s = id?.let(::get) ?: current
        synchronized(acting) { acting.addLast(s) }
    }

    /** That call ends; when [succeeded], its screen becomes the most recently operated one -- failures do not count. */
    fun leave(succeeded: Boolean) {
        val s = synchronized(acting) { acting.removeLastOrNull() } ?: return
        if (succeeded) settled = s
    }
}
