package com.example.shiina.core.screen.vision

import java.util.UUID

/** 0-999 normalised coordinates, in the same coordinate system as tap. */
data class Point(val x: Int, val y: Int)

/**
 * Points found by find_visually: registered by (ref, snapshotId), keeping only the most recent [capacity] (first in, first out),
 * remembering the hash of the screenshot when found, so tap can judge from it whether the picture changed. Cleared by the caller [clear] after any write.
 */
class LocateRegistry(private val capacity: Int = 20) {
    private class Entry(val point: Point, val hash: Long)

    private var next = 1
    private val entries = LinkedHashMap<String, Entry>()

    /** Return (ref, snapshotId), shaped like ("@v3", "loc_..."). Ids are not reused within one task. */
    fun put(x: Int, y: Int, hash: Long): Pair<String, String> {
        val ref = "@v${next++}"
        val snapshotId = "loc_${UUID.randomUUID()}"
        entries[key(ref, snapshotId)] = Entry(Point(x, y), hash)
        while (entries.size > capacity) entries.remove(entries.keys.first())
        return ref to snapshotId
    }

    fun get(ref: String, snapshotId: String): Pair<Point, Long>? = entries[key(ref, snapshotId)]?.let { it.point to it.hash }

    fun clear() = entries.clear()

    /** [snapshotId] belongs to a point registered here and still kept. */
    fun has(snapshotId: String): Boolean = entries.keys.any { it.startsWith("$snapshotId|") }

    private fun key(ref: String, snapshotId: String) = "$snapshotId|$ref"
}
