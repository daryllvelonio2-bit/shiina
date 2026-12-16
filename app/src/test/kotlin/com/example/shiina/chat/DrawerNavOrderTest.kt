package com.example.shiina.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * M24 — pins the drawer-nav order and the one-time order migration
 * (upstream `normalizeNavOrder` + `RaisedNav`): a saved order that predates
 * the "connect"/"channels" rows has no "connect" key, so the raised rows
 * move to the top exactly once; from the first drag on, the user's own
 * order (which contains "connect") wins.
 */
class DrawerNavOrderTest {

    @Test
    fun firstOpenUsesDefaultOrder() {
        assertEquals(ALL_DRAWER_NAV_KEYS, orderedDrawerKeys(emptyList()))
        assertEquals(
            listOf("connect", "channels", "browser", "saved", "plans", "files", "mini", "calls", "teach", "companion"),
            ALL_DRAWER_NAV_KEYS,
        )
    }

    /** An order saved before the raised rows existed: the three raised rows go on top once, the rest keeps the user's order. */
    @Test
    fun earlierSavedOrderGetsTheRaisedRowsOnTopOnce() {
        val before = listOf("saved", "plans", "files", "mini", "calls", "teach")
        val raised = orderedDrawerKeys(before)
        assertEquals(
            listOf("connect", "channels", "browser", "saved", "plans", "files", "mini", "calls", "teach", "companion"),
            raised,
        )
        // From the first drag on the saved order contains "connect", so no raised rows are prepended: the user's
        // relative order stays, and keys the saved order lacks slot back in at their default spots
        assertEquals(
            listOf("channels", "browser", "saved", "plans", "files", "mini", "calls", "teach", "connect", "companion"),
            orderedDrawerKeys(listOf("browser", "saved", "teach", "connect")),
        )
    }

    /** Unknown keys drop out; keys with no saved position slot back at their default spot. */
    @Test
    fun savedOrderDropsUnknownAndSlotsNewKeysAtTheirDefaultSpot() {
        val saved = listOf("connect", "calls", "gone", "saved")
        assertEquals(
            listOf("connect", "channels", "browser", "plans", "files", "mini", "calls", "saved", "teach", "companion"),
            orderedDrawerKeys(saved),
        )
    }

    /** The migration runs exactly once: a raised (already migrated) order is returned unchanged. */
    @Test
    fun migratedOrderIsStable() {
        val raised = orderedDrawerKeys(listOf("saved", "plans", "files", "mini", "calls", "teach"))
        assertEquals(raised, orderedDrawerKeys(raised))
    }
}
