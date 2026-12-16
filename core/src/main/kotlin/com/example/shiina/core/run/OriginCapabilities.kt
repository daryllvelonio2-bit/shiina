package com.example.shiina.core.run

/**
 * Task origin -> which capabilities it can get, defined in this one place only. Tool assembly consults
 * this table, then layers on this run's origin-independent conditions (condition checks, read-only,
 * feature switches, the user's own words). The device owner's own tasks ([RunProvenance.ownerTask]:
 * on the phone, in the owner's private channel chat, or started by a schedule) get the same capabilities
 * as on the phone; only viewing/operating Shiina's own UI is reserved for on-phone tasks. Group chats,
 * computers (MCP), and child tasks stay withheld as before.
 * P108 (core; at assembly time the host decides item by item via [of] whether to pass each port into tool assembly).
 *
 * | Origin      | Subagents | Own ports | Device files | Create schedules | Manage schedules | Notification texts | Push to owner channel | Media |
 * |-------------|-------|---------|---------|-------|-------|---------|-----------|-----------|
 * | Ui          | ✓     | ✓       | ✓       | ✓     | ✓     | ✓       | ✓         | ✓         |
 * | Channel private | ✓     |         | ✓       | ✓     | ✓     | ✓       | ✓         | ✓         |
 * | Trigger     | ✓     |         | ✓       |       |       | ✓       | ✓         | ✓         |
 * | Channel group |       |         |         | ✓     | ✓     |         |           |           |
 * | Mcp         | ✓     |         |         |       |       |         |           |           |
 * | Child       |       |         |         |       |       |         |           |           |
 */
data class OriginCapabilities(
    /** spawn_agent subagents. */
    val childAgents: Boolean = false,
    /** Viewing/operating Shiina's own UI. */
    val selfPort: Boolean = false,
    /** Reading device files, and importing the workspace from device files and authorized folders (gallery imports ignore origin). */
    val deviceImports: Boolean = false,
    /** Creating scheduled tasks; a channel origin records the channel and results go back there when they fire. */
    val schedule: Boolean = false,
    /** Listing, pausing, and deleting scheduled tasks. */
    val scheduleAdmin: Boolean = false,
    /** Notification texts and summaries collected by proactive capabilities. */
    val notices: Boolean = false,
    /** channel_send_owner: push results to the owner's messaging channel (only really granted when the owner has bound a channel). */
    val channelOwner: Boolean = false,
    /** Images, audio, video, and transcription (generation, saving to the gallery, etc.), only really granted when their own feature switches are on. */
    val media: Boolean = false,
) {
    companion object {
        fun of(run: RunProvenance): OriginCapabilities = when {
            run.ownerTask -> OriginCapabilities(childAgents = true, selfPort = run.origin == RunOrigin.Ui, deviceImports = true,
                schedule = run.origin != RunOrigin.Trigger, scheduleAdmin = run.origin != RunOrigin.Trigger,
                notices = true, channelOwner = true, media = true)
            run.origin == RunOrigin.Channel -> OriginCapabilities(schedule = true, scheduleAdmin = true)
            run.origin == RunOrigin.Mcp -> OriginCapabilities(childAgents = true)
            else -> OriginCapabilities()
        }
    }
}
