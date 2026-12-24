package com.example.shiina.voice

import android.content.Context

/**
 * M34 — the app-wide media holder for read-aloud playback.
 *
 * One [ReadAloudController] for the whole process, owned here instead of
 * per page. Chat (`chat/ChatModels.kt`), the voice call and the read-aloud
 * settings page all read replies through this same controller, so a reply
 * started in chat is the same playback the settings page and a call can
 * pause/stop — instead of three independent engines each holding its own
 * lazy TTS engine and provider player.
 *
 * Lifecycle: the holder never shuts the controller down. Screens that
 * borrow it must not call [ReadAloudController.shutdown] on dispose
 * (that cancels the shared scope for every other screen); they stop
 * playback with [ReadAloudController.stop] when their own page goes away
 * and leave the shared instance alive for the next screen.
 *
 * The controller stays lazily constructed: asking for it (e.g. chat
 * state creation) still creates no platform TTS engine until something
 * actually speaks, exactly as ChatState's previous eager field did.
 */
object ReadAloudHolder {

    @Volatile
    private var shared: ReadAloudController? = null

    /** The one process-wide read-aloud controller; constructed once. */
    fun controller(context: Context): ReadAloudController =
        shared ?: synchronized(this) {
            shared ?: ReadAloudController(context.applicationContext).also { shared = it }
        }

    /** Test seam: forgets the shared instance without shutting it down. */
    internal fun resetForTesting() {
        synchronized(this) { shared = null }
    }
}
