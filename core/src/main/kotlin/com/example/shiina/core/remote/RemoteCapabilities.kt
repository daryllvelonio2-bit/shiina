package com.example.shiina.core.remote

/**
 * What this build can really serve to a connected computer or AI, derived from the objects that were
 * actually wired in — never from a wish list. The connection page lists these rows and leaves out the
 * ones this build cannot serve, so nothing on the page claims a capability core does not implement.
 * [key] is the same name the API reports on its home response.
 */
data class RemoteCapability(val key: String, val label: String, val served: Boolean, val detail: String)

object RemoteCapabilities {
    /**
     * One row per capability, in the order the page shows them. [phone] is the tool surface this build
     * holds (null or missing tools mean that capability is not served), [desk] says whether utterances
     * from another AI can reach the conversation front desk, and [files]/[records]/[companion]/[history]
     * say whether the task API behind the same door has those implementations.
     */
    fun rows(
        phone: PhoneTools?,
        desk: Boolean,
        files: Boolean,
        records: Boolean,
        companion: Boolean,
        history: Boolean,
    ): List<RemoteCapability> = listOf(
        RemoteCapability("tasks", "Start and follow tasks", true, "shiina_run_task, shiina_wait_task, shiina_answer and the file tools."),
        RemoteCapability(
            "desk", "Hand over an utterance from another AI", desk,
            if (desk) {
                "shiina_send, shiina_read, shiina_file go into the front desk of a conversation."
            } else {
                "Not wired into this build; the wide task tools are served instead."
            },
        ),
        RemoteCapability("files", "Send and fetch files", files, if (files) "Uploads in, exported task files out." else "Not wired into this build."),
        RemoteCapability("export", "Export a task's run record", records, if (records) "The export endpoint and shiina_export_task." else "Not wired into this build."),
        deviceRow(phone, "device_control", "Wake and unlock the phone"),
        deviceRow(phone, "calls", "Cellular calls"),
        deviceRow(phone, "miniapps", "Mini apps"),
        deviceRow(phone, "miniapp_import", "Install a .shiinaapp package"),
        RemoteCapability("console", "Read-only web console", companion, if (companion) "The console pages behind the same token." else "Not wired into this build."),
        RemoteCapability("history", "Read conversation history", history, if (history) "The history endpoints." else "Not wired into this build."),
    )

    /** The capability names the API home response reports, in the same order. */
    fun served(rows: List<RemoteCapability>): List<String> = rows.filter { it.served && it.key != "tasks" }.map { it.key }

    private fun deviceRow(phone: PhoneTools?, key: String, label: String): RemoteCapability {
        val tool = PhoneTools.CAPABILITIES[key]
        val served = tool != null && phone?.has(tool) == true
        return RemoteCapability(key, label, served, if (served) "Served while the phone-side switch is on." else "Not enabled on this phone.")
    }
}