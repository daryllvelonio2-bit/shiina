package com.example.shiina.core.proactive

/**
 * Catch-up after unlock: notifications still in the notification shade, only those posted after the lock-screen period (and after the feature was enabled).
 * Ones posted before the lock screen were already received live while unlocked; a backlog that existed before the feature was enabled is not taken at all.
 */
object CatchUp {
    fun select(active: List<NoticeRecord>, enabledAtMs: Long, lastLockedAtMs: Long): List<NoticeRecord> {
        val since = maxOf(enabledAtMs, lastLockedAtMs)
        return active.filter { it.postedAtMs > since }.sortedBy { it.postedAtMs }
    }
}
