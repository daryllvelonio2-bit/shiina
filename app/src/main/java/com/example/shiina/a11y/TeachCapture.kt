package com.example.shiina.a11y

import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.example.shiina.core.learn.teach.TeachEventKind
import com.example.shiina.core.learn.teach.TeachObservation
import com.example.shiina.skills.TeachCaptureSource

/**
 * P148 live observation source for Teach ("capture once"): forwards the
 * connected [ScreenAccessibility] service's main-display events to core's
 * `TeachTrace.reduce` as [TeachObservation]s, copied at event time (the
 * text is only in memory; core decides what may be stored — password
 * fields are flagged so the reducer drops their content).
 *
 * Honesty: when the accessibility service is not connected there is no
 * source — [isLive] is false and [observe] emits nothing, so callers
 * (TeachRoot) leave the capture section absent instead of simulating a
 * demo. [service] is resolved at observe time so a reconnected service
 * is picked up on the next recording.
 */
class AccessibilityTeachCapture(
    private val service: () -> ScreenAccessibility? = { ScreenAccessibility.instance.value },
) : TeachCaptureSource {

    fun isLive(): Boolean = service() != null

    override suspend fun observe(collect: (TeachObservation) -> Unit) {
        val svc = service() ?: return
        svc.eventsFor(Display.DEFAULT_DISPLAY).collect { event ->
            teachObservation(event)?.let(collect)
        }
    }
}

/** Maps one main-display accessibility event to a teach observation, or null for events the reducer ignores. */
internal fun teachObservation(event: AccessibilityEvent): TeachObservation? {
    val kind = when (event.eventType) {
        AccessibilityEvent.TYPE_VIEW_CLICKED -> TeachEventKind.Click
        AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> TeachEventKind.LongClick
        AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> TeachEventKind.Text
        AccessibilityEvent.TYPE_VIEW_SCROLLED -> TeachEventKind.Scroll
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> TeachEventKind.Window
        else -> return null
    }
    val text = event.text.joinToString(" ") { it.toString() }.trim().takeIf { it.isNotEmpty() }
    return TeachObservation(
        atMs = event.eventTime,
        kind = kind,
        packageName = event.packageName?.toString(),
        className = event.className?.toString(),
        title = null,
        text = text,
        description = event.contentDescription?.toString(),
        viewId = event.source?.let { node -> runCatching { node.viewIdResourceName }.getOrNull().also { node.recycle() } },
        password = event.isPassword,
        // eventsFor(DEFAULT_DISPLAY) already filtered to the main display,
        // whose id is 0 on every API level (TEACH_MAIN_DISPLAY in core).
        displayId = Display.DEFAULT_DISPLAY,
    )
}
