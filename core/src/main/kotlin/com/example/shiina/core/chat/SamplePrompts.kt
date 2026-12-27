package com.example.shiina.core.chat

/**
 * IMP-200 sample-prompts gallery + onboarding-tour steps: the pure rules
 * behind the app's first-run chips and tour cards.
 *
 * Pure and Android-free so the rules are checkable with plain JVM tests
 * (`:core:test`); the app supplies prefs/storage and the composer fill.
 * Prompts fill the composer and never auto-send.
 */
object SamplePrompts {

    /** One starter chip: [category] groups it, [needsModelSetup] marks chips whose send needs a model. */
    data class SamplePrompt(
        val key: String,
        val title: String,
        val prompt: String,
        val category: String,
        val needsModelSetup: Boolean = false,
    )

    /** One tour card in the after-setup sequence. */
    data class TourStep(val title: String, val body: String, val actionLabel: String)

    /** The four named gallery categories, in display order. */
    val categories: List<String> = listOf(
        "Control an app",
        "Browse & summarize",
        "Run in Linux sandbox",
        "Schedule a check",
    )

    /**
     * The gallery, every chip previewing a real capability even before
     * paid APIs are configured: phone control, browsing, the Linux
     * sandbox, and scheduled checks — plus a plain chat hello.
     * Every prompt fills the composer; sending is the user's tap.
     */
    val all: List<SamplePrompt> = listOf(
        SamplePrompt(
            "hello", "Say hello", "Hi! What can you help me with today?",
            category = "Chat", needsModelSetup = true,
        ),
        SamplePrompt(
            "control-app", "Control an app",
            "Open Spotify and play my Discover Weekly from the top",
            category = "Control an app", needsModelSetup = true,
        ),
        SamplePrompt(
            "browse-summarize", "Browse & summarize",
            "Summarize the page I have open in the browser",
            category = "Browse & summarize", needsModelSetup = true,
        ),
        SamplePrompt(
            "linux-sandbox", "Run in Linux sandbox",
            "In the Linux sandbox, count the files in my downloads by type",
            category = "Run in Linux sandbox", needsModelSetup = true,
        ),
        SamplePrompt(
            "schedule-check", "Schedule a check",
            "Every weekday at 9 am, tell me the weather and my calendar",
            category = "Schedule a check", needsModelSetup = true,
        ),
        SamplePrompt(
            "photo", "Take a photo", "Open the camera and take a photo",
            category = "Control an app", needsModelSetup = true,
        ),
    )

    /** Keys a user can dismiss; dismissing never resurrects a prompt on later launches. */
    fun dismissedKey(key: String): String = "dismissed-$key"

    /**
     * The chips to show on the empty chat: never-dismissed prompts,
     * with each category capped at [perCategory limit] so one group
     * cannot crowd out the others, and the plain hello hidden once a
     * model exists (it only previews the guided path before setup).
     * Prompts stay visible after a model is configured — they preview
     * phone control, browsing, sandbox and scheduling, not just setup.
     */
    fun visible(
        modelConfigured: Boolean,
        dismissed: Set<String>,
        perCategory: Int = 1,
    ): List<SamplePrompt> {
        val eligible = all.filter { it.key !in dismissed }
            .filter { !(modelConfigured && it.key == "hello") }
        if (perCategory <= 0) return eligible
        val seen = mutableMapOf<String, Int>()
        val out = mutableListOf<SamplePrompt>()
        for (p in eligible) {
            val n = seen[p.category] ?: 0
            if (n >= perCategory) continue
            seen[p.category] = n + 1
            out += p
        }
        return out
    }

    /** Prompts grouped by category, category order preserved, empty groups dropped. */
    fun byCategory(prompts: List<SamplePrompt>): List<Pair<String, List<SamplePrompt>>> =
        prompts.groupBy { it.category }
            .entries
            .sortedBy { val i = categories.indexOf(it.key); if (i < 0) Int.MAX_VALUE else i }
            .map { it.key to it.value }

    /** True while no model is configured — the hint that guides to model setup is relevant. */
    fun needsModelHint(modelConfigured: Boolean): Boolean = !modelConfigured

    /** What tapping a chip does: fill when a model exists, guide to setup when it does not. */
    enum class TapAction { FILL_COMPOSER, GUIDE_TO_MODEL_SETUP }

    fun onTap(modelConfigured: Boolean): TapAction =
        if (modelConfigured) TapAction.FILL_COMPOSER else TapAction.GUIDE_TO_MODEL_SETUP

    /** The tour cards shown after setup; skippable at any step. */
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
