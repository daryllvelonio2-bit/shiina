package com.example.shiina.capsule.region

import kotlinx.coroutines.Job

/**
 * An in-progress box selection: its coroutine and the frozen-frame window lying over the screen. The frozen frame opens directly on the overlay host and is not managed by the capsule's windows,
 * so when the capsule collapses or is torn down (lock screen, screen off, fullscreen app, Shiina comes to front, capsule closed, service replaced), [end] must [end] close it together:
 * Cancelling the coroutine runs selection cleanup (restore hidden overlays, reset the capture flag), then closes the frozen frame.
 */
internal class RegionSession {
    private var job: Job? = null
    private var close: (() -> Unit)? = null

    /** Selection started: record the coroutine running it. */
    fun begin(job: Job) {
        this.job = job
        close = null
    }

    /** Frozen-frame window opened: record how to close it. */
    fun attach(close: () -> Unit) {
        this.close = close
    }

    /** This selection ended on its own (finished, cancelled, or cancelled by [end] ). */
    fun finished(job: Job) {
        if (this.job !== job) return
        this.job = null
        close = null
    }

    /** Capsule collapsed or torn down: cancel any in-progress selection and close the frozen frame. Do nothing if there is no selection. */
    fun end() {
        val j = job
        val c = close
        job = null
        close = null
        j?.cancel()
        c?.invoke()
    }
}
