package com.example.shiina.core.model

import com.example.shiina.core.agent.AgentLoop

/**
 * History sent to the model after an interjection interrupts a streaming reply (see AgentLoop.keepInterrupted): the user's words,
 * the interrupted reply that had only text (its sentences may break off halfway, with no thinking or calls), then the interjection and runtime state as two user messages.
 * Every provider's adapter must turn it into a legal request verbatim.
 */
internal object InterruptedHistory {
    const val ASK = "Explain photosynthesis in detail"
    const val PARTIAL = "Photosynthesis is how green plants use light energy to turn carbon dioxide and water"
    val STEER = "${AgentLoop.STEER_MARKER}\nkeep it brief"
    const val RUNTIME = "Current place: no screen or page read yet"

    val messages = listOf(
        Message(Role.User, listOf(Part.Text(ASK)), Author.User),
        Message(Role.Assistant, listOf(Part.Text(PARTIAL)), Author.Shiina),
        Message(Role.User, listOf(Part.Text(STEER)), Author.User),
        Message(Role.User, listOf(Part.Text(RUNTIME)), Author.Shiina),
    )
}
