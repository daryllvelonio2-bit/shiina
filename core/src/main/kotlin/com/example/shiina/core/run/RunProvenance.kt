package com.example.shiina.core.run

/** Who started this run; kept entirely separate from the Invoker of a single action. */
enum class RunOrigin { Ui, Channel, Trigger, Mcp, Child }

/** Whether the user can promptly handle questions or confirmations during this run. */
enum class Attendance { Present, Reachable, Unattended }

data class RunProvenance(
    val origin: RunOrigin = RunOrigin.Ui,
    val attendance: Attendance = Attendance.Present,
    /** A task started in a group chat (or a schedule created in a group chat firing on time): other people are in the group too, so capabilities stay withheld as usual. False for private chats and on the phone. */
    val groupChat: Boolean = false,
    /** Child task: the parent task that spawned it is the device owner's own task. A child task follows its parent task's identity. */
    val ownerParent: Boolean = false,
) {
    /**
     * The device owner's own task: started on the phone, in the owner's private channel chat, or by a
     * schedule (group chats excluded). These tasks get the same capabilities as on the phone; irreversible
     * steps proceed as usual, and anything that needs asking (dialing, reset-and-clear) asks the owner.
     * Child tasks spawned by an owner task count too; tasks handed over from a computer (MCP) do not.
     */
    val ownerTask: Boolean get() = !groupChat && (origin in OWNER_ORIGINS || origin == RunOrigin.Child && ownerParent)

    private companion object {
        val OWNER_ORIGINS = setOf(RunOrigin.Ui, RunOrigin.Channel, RunOrigin.Trigger)
    }
}
