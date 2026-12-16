package com.example.shiina.a11y

import android.view.accessibility.AccessibilityNodeInfo

// Traversing the accessibility node tree: each limit is passed in separately. The sequence is lazy, stops when found, and does not fetch extra parent or child nodes.

/** Ancestors upward (excluding self), nearest first, at most [max]; stops at the root. */
internal fun AccessibilityNodeInfo.ancestors(max: Int): Sequence<AccessibilityNodeInfo> =
    generateSequence(parent) { it.parent }.take(max)

/** Self, then at most [maxUp] levels of ancestors upward. */
internal fun AccessibilityNodeInfo.selfAndAncestors(maxUp: Int): Sequence<AccessibilityNodeInfo> =
    generateSequence(this) { it.parent }.take(maxUp + 1)

/** Self and descendants below, level by level (breadth-first), at most [max]. */
internal fun AccessibilityNodeInfo.breadthFirst(max: Int): Sequence<AccessibilityNodeInfo> = sequence {
    val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(this@breadthFirst) }
    var visited = 0
    while (queue.isNotEmpty() && visited++ < max) {
        val n = queue.removeFirst()
        yield(n)
        for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
    }
}
