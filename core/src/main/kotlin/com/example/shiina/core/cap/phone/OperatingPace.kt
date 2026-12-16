package com.example.shiina.core.cap.phone

import com.example.shiina.core.screen.uistate.PlacePace
import kotlin.random.Random

/**
 * The "operation pace" setting: fast or human-like operation inside apps. Gestures themselves (landing pause, press duration, landing offset, arc) are human-like in all three, see [GesturePacing].
 *
 * - [FAST] (default): no extra dwell between actions, typing writes the whole text at once, no screen cap; browsing-capped apps are preset to "human" in per-app overrides and still slow down;
 * - [STANDARD]: typing in chunks, brief dwells between actions (about 0.5-1.2 s on the same screen, about 1-2 s on a new screen),
 *   browsing-capped apps use the slow set (longer dwells, reading by characters, screen caps, slower typing);
 * - [HUMAN]: every app dwells and types on the slow set; screen caps still apply only to browsing-capped apps.
 *
 * The global tier and per-app overrides ([AppPacePlan]) together decide each app's actual pace.
 */
enum class OperatingPace {
    FAST, STANDARD, HUMAN;

    /** This task's step-by-step pace in apps (as without per-app overrides; see [AppPacePlan] with them). */
    fun appPacing(random: Random = Random.Default): AppPacing = when (this) {
        FAST -> AppPacing.Off
        STANDARD -> AppPacing.human(random)
        HUMAN -> AppPacing.human(random, limits = AppPacing.Limits.CAREFUL)
    }

    /** Which pace set this tier operates under in apps (dwell and typing; see [AppTempo]). */
    val tempo: AppTempo
        get() = when (this) {
            FAST -> AppTempo.FAST
            STANDARD -> AppTempo.NORMAL
            HUMAN -> AppTempo.CAREFUL
        }

    /** Typing pace in apps whose app knowledge says [pace]. */
    fun typing(pace: PlacePace, random: Random = Random.Default): TypingPacing = when {
        this == FAST -> TypingPacing.Instant
        this == HUMAN || pace == PlacePace.CAREFUL -> TypingPacing.human(random, TypingPacing.Limits.CAREFUL)
        else -> TypingPacing.human(random)
    }

    /** Typing pace in apps running at [tempo] (fast writes at once, careful types slower). */
    fun typing(tempo: AppTempo, random: Random = Random.Default): TypingPacing = when (tempo) {
        AppTempo.FAST -> TypingPacing.Instant
        AppTempo.CAREFUL -> TypingPacing.human(random, TypingPacing.Limits.CAREFUL)
        AppTempo.NORMAL -> TypingPacing.human(random)
    }

    /** Typing pace in apps under this tier (fast writes at once, human/careful slower; used after per-app overrides). */
    fun typing(random: Random = Random.Default): TypingPacing = typing(tempo, random)

    companion object {
        val DEFAULT = FAST

        /** The stored name (case-insensitive); null when unrecognized. */
        fun parse(value: String?): OperatingPace? = entries.firstOrNull { it.name.equals(value?.trim(), ignoreCase = true) }
    }
}
