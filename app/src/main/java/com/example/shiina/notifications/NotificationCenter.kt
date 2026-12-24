package com.example.shiina.notifications

import androidx.compose.runtime.Composable

/**
 * Checklist #85 (+ IMP-065): `NotificationCenterRoot` used to be a second,
 * orphaned notifications page (Rules / Catch-up / Recorded) that no route
 * mounted, while the mounted Read notifications page hid its diagnostics
 * behind an in-page swap and never reached these sections. The two are now
 * one page: [com.example.shiina.settings2.ProactiveRoot] carries the switch,
 * Access deep-links, the read-apps picker, producer + diagnostics sections,
 * Needs you, Digest counts, Catch-up, Rules and Recorded in one scroll.
 *
 * This alias stays so any existing caller keeps resolving to that one page
 * (same stores verbatim: listener snapshot read path, `rules.json` read-time
 * filter, `watermarks.json` catch-up window, `proactive-allow.json`
 * whitelist). The verdict-0 stub rows it used to show are gone with the merge.
 */
@Composable
fun NotificationCenterRoot(
    onBack: () -> Unit,
    /** P191: opens today's hint talk (host: ShiinaApp owns navigation + ChatState). */
    onOpenHints: (() -> Unit)? = null,
    /** In-page focus key (e.g. ProactiveDiag deep links); forwarded to [com.example.shiina.settings2.ProactiveRoot]. */
    focusKey: String? = null,
) {
    com.example.shiina.settings2.ProactiveRoot(onBack = onBack, onOpenHints = onOpenHints, focusKey = focusKey)
}
