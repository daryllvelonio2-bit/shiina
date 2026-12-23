package com.example.shiina.setup

import android.content.Context
import android.content.SharedPreferences
import com.example.shiina.chat.Idea
import com.example.shiina.ui.theme.ShiinaIcons

/**
 * IMP-200 onboarding tour + sample prompts.
 *
 * The tour is a short card sequence (chat, phone control, memory, model
 * groups) shown after setup; state is a boolean + step index in the same
 * prefs file style as onboarding. Sample prompts are first-run cards on
 * the empty chat: tapping one fills the composer (never sends), and each
 * prompt is shown only while it is still relevant (no model configured
 * prompts disappear once a model is saved).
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

    companion object {
        const val FILE = "shiina_onboarding_tour"
        private const val KEY_DONE = "done"
        private const val KEY_STEP = "step"
    }
}

data class TourStep(val title: String, val body: String, val actionLabel: String)

object OnboardingTour {
    val steps: List<TourStep> = listOf(
        TourStep(
            "Say it in chat",
            "Type what you want done. Shiina plans, uses your apps with permission, and shows its work. Try a sample prompt below to start.",
            "Got it",
        ),
        TourStep(
            "Phone control",
            "Optional: connect wireless debugging or Shizuku so Shiina can act on this phone. You can skip it and chat-only still works.",
            "Got it",
        ),
        TourStep(
            "Memory & groups",
            "Memory remembers facts you approve. Model groups let several models back each other up — benchmark them any time in Settings › Models.",
            "Finish tour",
        ),
    )

    fun nextStep(current: Int): Int = (current + 1).coerceAtMost(steps.lastIndex)
    fun isLast(current: Int): Boolean = current >= steps.lastIndex
}

/** First-run sample prompt cards (fill composer, never auto-send). */
data class SamplePrompt(val key: String, val title: String, val prompt: String)

object SamplePrompts {
    val all: List<SamplePrompt> = listOf(
        SamplePrompt("hello", "Say hello", "Hi! What can you help me with today?"),
        SamplePrompt("summarize", "Summarize a page", "Summarize the page I have open"),
        SamplePrompt("remind", "Set a reminder", "Remind me tomorrow at 9 am to check my messages"),
        SamplePrompt("photo", "Take a photo", "Open the camera and take a photo"),
    )

    fun visible(modelConfigured: Boolean, dismissed: Set<String>): List<SamplePrompt> {
        val base = all.filter { it.key !in dismissed }
        // The setup hint is only relevant until a model exists.
        return if (modelConfigured) base.filter { it.key != "hello" } else base
    }

    fun needsModelHint(modelConfigured: Boolean): Boolean = !modelConfigured
}
