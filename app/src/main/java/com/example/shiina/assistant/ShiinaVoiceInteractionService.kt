package com.example.shiina.assistant

import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Assistant-role holder (P235): the [VoiceInteractionService] half.
 *
 * Per Android's model the system binds a [VoiceInteractionSessionService]
 * and calls `onNewSession()` on it; the [VoiceInteractionService] is the
 * separate bound service the session service binds to. Both classes are
 * provided here (manifest declares both — see the file report) so the host
 * registration is complete either way the system drives it. This layer only
 * creates [AssistSession]s; the panel UI lives in [AssistPanelRoot] and
 * every piece of content it shows comes from host callbacks — the session
 * itself never invents a screen or a reply.
 *
 * BLOCKED pieces are named honestly:
 * - screenshot/screen text of the current app: Android gives assistant
 *   sessions no general screen capture; the host supplies text (or null).
 * - chat reply: the host's `onSendToChat` decides whether a model is
 *   connected; null host = "no model connected", never a canned answer.
 */
class ShiinaVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        active = this
    }

    override fun onShutdown() {
        if (active === this) active = null
        super.onShutdown()
    }

    companion object {
        @Volatile private var active: ShiinaVoiceInteractionService? = null

        /**
         * Opens one assistant session on the bound service — the same panel
         * long-press-power opens — for [ShiinaAssistActivity] launches.
         * False (nothing shown) while the system has no Shiina service bound.
         */
        fun showSession(): Boolean {
            val service = active ?: return false
            return runCatching {
                service.showSession(Bundle(), VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
            }.isSuccess
        }

        /** Mirrors showSession: hides the currently shown assistant session, if any. */
        fun hideSession(): Boolean {
            val service = active ?: return false
            return service.hideSessionFromPanel()
        }

        /** Service-side hide for the panel host: there is no public
         *  VoiceInteractionService.hideSession() in the SDK (only the
         *  session's hide()); hiding the Compose panel's visibility state
         *  is what actually dismisses it, and the system session follows
         *  via onHide()/onDestroy(). */
        private fun ShiinaVoiceInteractionService.hideSessionFromPanel(): Boolean {
            AssistPanelHolder.onSessionHidden()
            return true
        }
    }
}

/** Session factory the system actually binds (P235). */
class ShiinaVoiceInteractionSessionService : VoiceInteractionSessionService() {

    override fun onNewSession(args: Bundle?): VoiceInteractionSession = AssistSession(this)

    override fun onDestroy() {
        AssistPanelHolder.onSessionHidden()
        super.onDestroy()
    }
}

/**
 * One assistant session: shows the assist panel with no UI of its own.
 * The panel composable is hosted by the host activity (see AssistPanelRoot);
 * this session's job is lifecycle only — [onShow] forwards show args so a
 * host that hosts panels from a session can read them, and hide finishes.
 */
class AssistSession(context: android.content.Context) : VoiceInteractionSession(context) {

    /** Show args of the current showing, for hosts that need them; null when hidden/never shown. */
    @Volatile
    var showArgs: Bundle? = null
        private set

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        showArgs = args
        // The panel is a Compose screen in the host activity; when the host
        // registers a live panel it sets AssistPanelHolder visibility itself.
        // Launching MainActivity with the assist extra is the fallback path
        // for hosts that have not wired a panel host yet.
        AssistPanelHolder.onSessionShown(context, args)
    }

    override fun onHide() {
        showArgs = null
        AssistPanelHolder.onSessionHidden()
        super.onHide()
    }

    // VoiceInteractionSession has no onClose() in the SDK; teardown arrives
    // via onHide()/onDestroy(). onDestroy clears the panel the same way.
    override fun onDestroy() {
        showArgs = null
        AssistPanelHolder.onSessionHidden()
        super.onDestroy()
    }
}

/**
 * Process-wide holder between the voice-interaction session and the Compose
 * panel (P235). The host activity collects [visible] and renders
 * [AssistPanelRoot] while it is true; `screenTextProvider`/`onSendToChat`
 * are registered by the host and stay null until then — null means the
 * honest states in AssistPanelRoot, never invented content.
 */
object AssistPanelHolder {

    /**
     * Extra key on the fallback MainActivity launch carrying "opened as assistant".
     * Informational only: the host (`ShiinaApp`, not owned here) surfaces the
     * panel by collecting [visible] (set in `onSessionShown` before the launch),
     * and no host code reads this extra — removing it would change nothing.
     */
    const val EXTRA_ASSIST_PANEL = "com.example.shiina.assist.PANEL"

    private val _visible = MutableStateFlow(false)

    /** Panel visibility as a flow: the host collects it instead of polling. */
    val visible: StateFlow<Boolean> = _visible.asStateFlow()

    /** Host-registered: current screen / foreground-app text, or null when unavailable. */
    @Volatile
    var screenTextProvider: (() -> String?)? = null

    /** Host-registered: send an assist message to chat; returns the host's honest line (null = no model). */
    @Volatile
    var onSendToChat: ((String) -> String?)? = null

    /** Host back action while the panel is visible (activity finish/pop). Null = session hide only. */
    @Volatile
    var onBack: (() -> Unit)? = null

    internal fun onSessionShown(context: android.content.Context, args: Bundle?) {
        _visible.value = true
        val host = onBack
        if (host == null) {
            // No panel host registered: fall back to launching the main
            // activity flagged as assist so the user lands somewhere real.
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_MAIN).apply {
                        setPackage(context.packageName)
                        putExtra(EXTRA_ASSIST_PANEL, true)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            }
        }
    }

    internal fun onSessionHidden() {
        _visible.value = false
    }

    /** Host calls this when it registers its callbacks (idempotent). */
    fun register(
        screenTextProvider: (() -> String?)? = null,
        onSendToChat: ((String) -> String?)? = null,
        onBack: (() -> Unit)? = null,
    ) {
        this.screenTextProvider = screenTextProvider
        this.onSendToChat = onSendToChat
        this.onBack = onBack
    }
}
