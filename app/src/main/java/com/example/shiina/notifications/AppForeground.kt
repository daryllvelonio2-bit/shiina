package com.example.shiina.notifications

/**
 * IMP-191: process-wide "Shiina is on screen" tracker.
 *
 * Two signals, both already owned by existing lifecycle hooks:
 * - [appInForeground]: MainActivity STARTED (onStart sets true, onStop
 *   sets false). This is the coarse signal the goal asks for: while the
 *   user is inside Shiina at all, proactive banners stay silent.
 * - [foregroundId]: the conversation currently composed on screen
 *   (ChatScreen sets it via its DisposableEffect). This is the fine
 *   signal task notifications already use: a run whose chat is open
 *   posts no progress/attention/result banner.
 *
 * Kept here (not on TaskNotifications) so the task, proactive and
 * reminder posters share one truth instead of three shadowing copies.
 * Default false/null: never claim foreground before any lifecycle ran.
 */
object AppForeground {
    @Volatile var appInForeground: Boolean = false
    @Volatile var conversationId: String? = null

    /** True when [pkg] should not raise a proactive banner right now. */
    fun silencesProactive(pkg: String?): Boolean = appInForeground && !pkg.isNullOrBlank()

    /** True when a task for [id] is already visible in its open chat. */
    fun silencesTask(id: String?): Boolean = id != null && id == conversationId

    /** Pure core of [silencesProactive] over plain values (unit tests). */
    fun proactiveSilenced(inForeground: Boolean, pkg: String?): Boolean =
        inForeground && !pkg.isNullOrBlank()

    /** Pure core of [silencesTask] over plain values (unit tests). */
    fun taskSilenced(id: String?, foregroundId: String?): Boolean =
        id != null && id == foregroundId

    /** Pure post decision: true only when not silenced and a banner was posted. */
    fun shouldPostTask(conversationId: String?, foregroundId: String?, posted: Boolean): Boolean =
        posted && !taskSilenced(conversationId, foregroundId)
}
