package com.example.shiina.cap.phone.setup

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Raise a hand when a task needs the phone but the built-in helper is not running: the chat page puts a 'Go to setup' line under that exchange.
 * Web and file tasks never reach this. Built by [com.example.shiina.cap.phone.PhoneServices], shared by tasks and the chat page.
 */
class PhoneSetupPrompt(context: Context) {
    /** The run that found the phone not ready: its conversation, and (when the run record can be opened) its id; the chat page hangs the prompt under that exchange. */
    data class Need(val conversationId: String?, val runId: String?)

    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _needed = MutableStateFlow<Need?>(null)
    val needed: StateFlow<Need?> = _needed.asStateFlow()

    fun request(conversationId: String?, runId: String?) {
        _needed.value = Need(conversationId, runId)
    }

    fun clear() {
        _needed.value = null
    }

    /** Auto-enter the guide on first open; once seen (finished, or tapped 'Later'), never auto-enter again. */
    fun guideSeen(): Boolean = prefs.getBoolean(SEEN, false)

    fun markGuideSeen() {
        prefs.edit().putBoolean(SEEN, true).apply()
    }

    private companion object {
        const val PREFS = "phone_setup"
        const val SEEN = "guide_seen"
    }
}
