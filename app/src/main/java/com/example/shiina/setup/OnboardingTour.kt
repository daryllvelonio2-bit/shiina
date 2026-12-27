package com.example.shiina.setup

import android.content.Context
import android.content.SharedPreferences

/**
 * IMP-200 onboarding tour + sample prompts (app shell).
 *
 * The tour is a short card sequence (chat, phone control, memory, model
 * groups) shown after setup; state is a boolean + step index in the same
 * prefs file style as onboarding. Sample prompts are first-run cards on
 * the empty chat: tapping one fills the composer (never sends), each
 * prompt is shown only while it is not dismissed, and when no model is
 * configured the tap guides to model setup instead of filling.
 *
 * The pure rules (gallery, categories, visibility, tour steps) live in
 * `:core` `SamplePrompts` so they stay JVM-testable; this file only owns
 * the Android prefs storage.
 */
class OnboardingTourPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    var done: Boolean
        get() = prefs.getBoolean(KEY_DONE, false)
        set(v) { prefs.edit().putBoolean(KEY_DONE, v).apply() }

    var step: Int
        get() = prefs.getInt(KEY_STEP, 0)
        set(v) { prefs.edit().putInt(KEY_STEP, v.coerceAtLeast(0)).apply() }

    /** Keys the user dismissed on the empty chat; they never reappear. */
    val dismissed: Set<String>
        get() = prefs.getStringSet(KEY_DISMISSED, emptySet()).orEmpty()

    fun dismiss(key: String) {
        val next = dismissed + key
        prefs.edit().putStringSet(KEY_DISMISSED, next).apply()
    }

    fun isDismissed(key: String): Boolean = key in dismissed

    companion object {
        const val FILE = "shiina_onboarding_tour"
        private const val KEY_DONE = "done"
        private const val KEY_STEP = "step"
        private const val KEY_DISMISSED = "dismissed_prompts"
    }
}

/** App aliases over the pure `:core` tour/sample rules (single source of truth). */
typealias SamplePrompt = com.example.shiina.core.chat.SamplePrompts.SamplePrompt
typealias TourStep = com.example.shiina.core.chat.SamplePrompts.TourStep

object OnboardingTour {
    val steps: List<TourStep> = com.example.shiina.core.chat.SamplePrompts.steps

    fun nextStep(current: Int): Int = com.example.shiina.core.chat.SamplePrompts.nextStep(current)
    fun isLast(current: Int): Boolean = com.example.shiina.core.chat.SamplePrompts.isLast(current)
}

/** First-run sample prompt cards (fill composer, never auto-send). Delegates to `:core`. */
object SamplePrompts {
    val all: List<SamplePrompt> = com.example.shiina.core.chat.SamplePrompts.all
    val categories: List<String> = com.example.shiina.core.chat.SamplePrompts.categories

    fun visible(modelConfigured: Boolean, dismissed: Set<String>): List<SamplePrompt> =
        com.example.shiina.core.chat.SamplePrompts.visible(modelConfigured, dismissed)

    fun needsModelHint(modelConfigured: Boolean): Boolean =
        com.example.shiina.core.chat.SamplePrompts.needsModelHint(modelConfigured)

    fun byCategory(prompts: List<SamplePrompt>): List<Pair<String, List<SamplePrompt>>> =
        com.example.shiina.core.chat.SamplePrompts.byCategory(prompts)

    fun onTap(modelConfigured: Boolean): com.example.shiina.core.chat.SamplePrompts.TapAction =
        com.example.shiina.core.chat.SamplePrompts.onTap(modelConfigured)
}
