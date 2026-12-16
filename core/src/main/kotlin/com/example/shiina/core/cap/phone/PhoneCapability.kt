package com.example.shiina.core.cap.phone

import com.example.shiina.core.capability.Capability
import com.example.shiina.core.capability.CapabilityKey
import com.example.shiina.core.capability.CapabilityStatus
import com.example.shiina.core.capability.Paced
import com.example.shiina.core.screen.uistate.DwellStop
import com.example.shiina.core.screen.uistate.IdleScroll
import com.example.shiina.core.screen.uistate.PlacePace
import com.example.shiina.core.screen.uistate.dwellStopped
import com.example.shiina.core.capability.PromptEnv
import com.example.shiina.core.screen.uistate.Surface
import com.example.shiina.core.screen.observation.Look
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ArgError
import com.example.shiina.core.tool.PACKAGE_NAME_RE
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.screen.uistate.EffectKind
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.sessions
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Phone: the phone screen tool set, plus opening apps and links.
 * [pacing] is the step-by-step pace inside apps (see [AppPacing]): dwell is topped up before screen-changing actions, and browsing-capped apps have screen caps;
 * [appTempo] gives each app's actual pace by package name ([AppTempo]), [appCapped] says which apps limit browsing speed (count screens, capped);
 * when [idle] is given, idle-scroll a few times during dwells on new screens (see [IdleScroll]).
 */
internal class PhoneCapability(
    val screen: ScreenPort,
    /** Speed toggle deepLinks: offers the open-link tool. */
    val deepLinks: Boolean,
    pacing: AppPacing = AppPacing.Off,
    appTempo: (String) -> AppTempo = { AppTempo.NORMAL },
    appCapped: (String) -> Boolean = { false },
    idle: IdleScroll? = null,
) : Capability {
    val dwell = AppDwell(pacing, appTempo, appCapped, idle)

    override val id = PHONE
    private val tools = PhoneGroup.tools

    override val folds = true

    override fun status(): CapabilityStatus = CapabilityStatus.Available

    override fun tools(): List<AgentTool> = tools

    override val family = PHONE_FAMILY

    override val surface = Surface(PHONE_FAMILY, screen, declaredTarget = { app ->
        if (!PACKAGE_NAME_RE.matches(app)) throw ArgError("app", "must be an Android package name")
        app
    }, targetNote = "the exact package name of the app")

    /**
     * The phone paragraph follows the open/list-app tools; withheld when the phone group is withheld.
     * App-access rules are appended only when the user disabled apps (or settings are unreadable): with an empty list the phone tools are never refused by them, and the model need not see this paragraph.
     */
    override fun sections(env: PromptEnv): List<String> {
        if (!env.isOpen(id) || tools.none { it.verb in SECTION_VERBS && it.name in env.offered }) return emptyList()
        val access = screen.appAccess.current()
        return listOfNotNull(
            env.gate(Prompts.capability(PHONE)),
            Prompts.capability(APP_ACCESS).takeIf { access.blocked.isNotEmpty() },
        )
    }

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
        dwell.onIdleScroll = { ctx.sessions[id]?.movedByShiina() }
    }

    /** The user answered: recount screens for browsing-capped apps (the user agreed to keep looking). */
    override fun onUserAnswered(ctx: ToolContext) = dwell.userAnswered()

    /** After a successful outward action in an app, that app gets no screen cap (batch outreach/delivery runs to the app's own limits). */
    override fun onOutwardEnd(ctx: ToolContext, site: String, done: Boolean) = dwell.outwardEnd(site, done)

    /**
     * Dwell per in-app pacing before screen-changing actions: current app and this screen's character count come from the screen the model last read.
     * Screen-changing actions in an app (tap, swipe, back, keys, gestures) stop at a browsing-capped app's screen cap with page_limit; typing, clearing, scrolling,
     * wheel turning, opening other apps, and outward actions themselves are never blocked. When the next action is not position-based (back, keys, directional scroll), idle-scroll during the dwell.
     */
    override suspend fun beforeWrite(ctx: ToolContext, verb: Verb?, outward: Boolean): Paced {
        if (!dwell.paced) return Paced.NONE
        val shown = ctx.sessions[id]?.lastSnapshot
        return try {
            val d = dwell.before(shown?.packageName, shown?.let(::textChars) ?: 0, gate = !outward && verb in BROWSES,
                port = screen.takeIf { verb in IDLE_BEFORE })
            Paced(d.waitMs, d.idleScrolls)
        } catch (e: DwellStop) {
            Paced(stop = dwellStopped(e))
        }
    }

    /** Action done: a big UI change or app switch counts as a new screen (scrolling to read the rest of the same page does not). */
    override fun afterWrite(ctx: ToolContext, verb: Verb?, result: JsonObject) {
        if (!dwell.paced) return
        val effect = result["effect"] as? JsonObject
        val kind = EffectKind.of((effect?.get("kind") as? JsonPrimitive)?.contentOrNull)
        val newScreen = kind == EffectKind.Done || kind == EffectKind.PlaceChanged
        val app = (effect?.get("to") as? JsonPrimitive)?.contentOrNull ?: ctx.sessions[id]?.lastSnapshot?.packageName
        dwell.after(app, newScreen, counts = verb != Verb.Scroll)
    }

    /** Look again: that app's current on-phone UI state. */
    override suspend fun freshLook(ctx: ToolContext, withImage: Boolean): Look? = ctx.sessions[id]?.freshLook(withImage)

    /** After opening an app, watch in the background for late splash ads (see [SplashAdSkipper.watch]); replaced on the next app open. */
    var splashWatch: kotlinx.coroutines.Job? = null

    /** Consecutive system-command failures; one success resets to zero. */
    var commandFailures = 0

    /** This task was already reminded to use dedicated tools instead of shell commands: later commands doing those things do not run. */
    var commandSteered = false

    companion object {
        val KEY = CapabilityKey<PhoneCapability>(PHONE)
        private val SECTION_VERBS = setOf(Verb.LaunchApp, Verb.ListApps)

        /** The app-access rules paragraph (capabilities/app-access.md). */
        private const val APP_ACCESS = "app-access"

        /** In-app screen-changing actions: gated by browsing-capped apps' screen caps. */
        private val BROWSES = setOf(Verb.Tap, Verb.Swipe, Verb.Back, Verb.PressKey, Verb.PhoneGesture)

        /** Non-position-based actions: idle scrolls in the preceding dwell cannot throw them off target. */
        private val IDLE_BEFORE = setOf(Verb.Back, Verb.PressKey, Verb.Scroll)

        /** Characters shown to a person on one screen (input-box text and hints excluded). */
        internal fun textChars(s: ScreenSnapshot): Int =
            s.elements.filter { !it.editable && !it.hint }.sumOf { it.name.codePointCount(0, it.name.length) }

        /** All tools the phone group may offer. */
        fun tools(): List<AgentTool> = PhoneGroup.tools
    }
}

/** This task's phone capability. */
internal val ToolContext.phone: PhoneCapability get() = this[PhoneCapability.KEY]!!
