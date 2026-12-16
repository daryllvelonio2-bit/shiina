package com.example.shiina.core.frontdesk

/**
 * Who handed this piece of work to the assistant: a computer or another AI (MCP),
 * a messaging channel, or a schedule. Words typed on the phone, a browser page ask
 * and a capsule send name nobody, so they are null.
 */
enum class DeskInitiator { Computer, Channel, Schedule }

/**
 * Which initiator the small source line above a turn names. The run record writes
 * the initiator's name ([com.example.shiina.core.run.RunOrigin] lowercased, see
 * `RunEvent.TaskStarted.origin`); this reads that same name. Anything it does not
 * know — a turn started on the phone, or an origin added later — is null, and the
 * line is simply not drawn rather than guessed.
 */
object DeskAttribution {
    /** [origin] is the initiator recorded in the run record; turns started on the phone write nothing (null). */
    fun initiator(origin: String?): DeskInitiator? = when (origin?.trim()?.lowercase()) {
        "mcp" -> DeskInitiator.Computer
        "channel" -> DeskInitiator.Channel
        "trigger" -> DeskInitiator.Schedule
        else -> null
    }

    /** The name a stored turn or run record carries for [origin], the same spelling [initiator] reads. */
    fun recordedName(origin: com.example.shiina.core.run.RunOrigin): String = origin.name.lowercase()
}
