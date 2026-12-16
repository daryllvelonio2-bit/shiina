package com.example.shiina.core.screen.visual

import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.tool.RECALL_KEEP
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.refExpired
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The most recent [RECALL_KEEP] screen reads, for view_past_screens look-back; protected pages and payment pages keep no image. */
internal class Recall(val id: Int, val step: Int, val app: String?, val png: ByteArray?, val elementsText: String)

/**
 * Picture ids and look-backs shared by several screens: screenshotId counts up uniformly within one task, so view_past_screens finds any screen's captures.
 * [step] is the round this call belongs to (the loop's "step N"), recorded in look-back records' step.
 */
internal class Shots {
    var step = 0
    var lastId = 0
        private set
    val recalls = ArrayDeque<Recall>()

    fun next(): Int = ++lastId

    fun remember(r: Recall) {
        recalls.addLast(r)
        while (recalls.size > RECALL_KEEP) recalls.removeFirst()
    }

    /**
     * A picture's screenshotId was mistaken for a snapshotId (common when operating from looking at a picture): picture ids are only for look-back and cannot be tapped with.
     * Screen-read ids are never purely numeric; a purely numeric id no larger than an already-issued picture id is this mistake; point that out honestly.
     */
    fun idAsSnapshot(o: JsonObject): ToolExecution? {
        val p = o["snapshotId"] as? JsonPrimitive ?: return null
        val n = p.content.trim().toIntOrNull() ?: return null
        if (n < 1 || n > lastId) return null
        return refExpired(Feedback.format("screenshot_id_as_snapshot", "id" to n), "screenshot_id")
    }
}
