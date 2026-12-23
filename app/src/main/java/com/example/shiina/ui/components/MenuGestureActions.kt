package com.example.shiina.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/**
 * IMP-010: shared tap / long-press menu wiring for list rows and chat
 * bubbles.
 *
 * Before this file each surface re-implemented the same guardrail by hand:
 * a `combinedClickable(onClick, onLongClick)` whose long-press attaches the
 * menu to exactly one row id (drawer `menuForId` / `projectMenuForId`,
 * message `menuOpen`), whose action items close the menu before acting
 * (`menuOpen = false; action()`), and whose dismissal clears the single
 * anchor. One menu at a time is the invariant: opening a menu replaces the
 * previous anchor, and a tap never opens a menu.
 *
 * [MenuGestureActions] owns that state; [menuTapGestures] and
 * [clickOnlyGesture] are the two gesture shapes that actually occur:
 *  - tap = activate, long-press = open menu ([menuTapGestures])
 *  - tap = activate only, with an explicit no-op long-press so no
 *    long-press ripple/menu behaviour leaks in ([clickOnlyGesture])
 *
 * Surfaces whose tap targets carry coordinates (terminal cells, takeover
 * preview, virtual-display taps), double/triple-tap logic, or a drag do
 * NOT use these helpers — they keep their `detectTapGestures` handlers.
 * The helpers never consume presses themselves beyond what
 * `combinedClickable` already does; coordinate-free activation is all
 * they wrap.
 */

/**
 * The one-open-menu anchor for a list: the id whose menu is showing, or
 * null. Opening [id] replaces any previous anchor (one menu at a time);
 * [dismiss] and [dismissIf] clear it. Pure state holder — the gesture
 * modifiers below call [open] / [dismiss] and callers render the menu
 * when `openId == row.id`, exactly as the hand-rolled `menuForId` /
 * `projectMenuForId` states did.
 */
class MenuGestureActions {
    var openId: String? by mutableStateOf(null)
        private set

    fun open(id: String) {
        openId = id
    }

    fun dismiss() {
        openId = null
    }

    /** Clear the anchor only if it still points at [id] (stale-dismiss guard). */
    fun dismissIf(id: String) {
        if (openId == id) openId = null
    }

    fun isOpen(id: String): Boolean = openId == id
}

/** State holder for [MenuGestureActions] that survives recomposition. */
@Composable
fun rememberMenuGestureActions(): MenuGestureActions =
    remember { MenuGestureActions() }

/**
 * Tap activates [onTap]; long-press opens the menu anchored at [id] in
 * [actions]. This is the drawer-row and message-bubble shape: the tap
 * callback stays owned by the caller (open row / exit select-text), the
 * long-press only ever sets the anchor.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.menuTapGestures(
    actions: MenuGestureActions,
    id: String,
    onTap: () -> Unit,
): Modifier = combinedClickable(
    onClick = onTap,
    onLongClick = { actions.open(id) },
)

/**
 * Tap activates [onTap]; long-press is an explicit no-op. Replaces the
 * per-file `combinedClickableCompat` copies (previously private to
 * `MessageActions.kt`) so small tap-only targets (quote-chip close,
 * cancel-edit) share one definition instead of re-declaring it.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.clickOnlyGesture(onTap: () -> Unit): Modifier = combinedClickable(
    onClick = onTap,
    onLongClick = {},
)
