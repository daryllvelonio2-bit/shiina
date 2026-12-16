package com.example.shiina.core.chat

import kotlin.random.Random

/**
 * The rule that picks the empty chat's examples (upstream `pickIdeas`): at most [LIMIT]
 * entries, taken from [library] in a random order but wanting a different [scene] each
 * time; when the library leaves the list short, [filler] supplies the rest, also in a
 * random order.
 *
 * Pure and generic over the caller's chip type (the app's `Idea` carries an
 * `ImageVector`, which `:core` must not depend on), so the rule is checkable without a
 * phone and the app's `pickIdeas` stays a thin wrapper over it.
 */
object EmptyIdeas {
    /** How many examples the empty chat shows at most. */
    const val LIMIT = 3

    /**
     * [library] are the already-eligible entries (their apps are installed), [limit] how
     * many to show, [scene] the scene group an entry belongs to (null groups with nothing,
     * so two scene-less entries never block each other), and [filler] supplies generic
     * entries when [library] cannot fill the list.
     */
    fun <T> pick(
        library: List<T>,
        random: Random,
        limit: Int = LIMIT,
        scene: (T) -> String?,
        filler: () -> List<T>,
    ): List<T> {
        val out = mutableListOf<T>()
        val pool = library.shuffled(random).toMutableList()
        while (out.size < limit && pool.isNotEmpty()) {
            val used = out.mapNotNullTo(HashSet(), scene)
            val next = pool.firstOrNull { scene(it) !in used } ?: pool.first()
            out += next
            pool -= next
        }
        if (out.size < limit) out += filler().shuffled(random).take(limit - out.size)
        return out
    }
}