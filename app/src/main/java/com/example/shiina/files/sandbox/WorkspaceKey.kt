package com.example.shiina.files.sandbox

// Shiina's WorkspaceKey (app/src/main/java/com/example/shiina/cap/
// sandbox/WorkspaceKey.kt, Apache-2.0). One adaptation: Shiina validates project
// ids via ProjectStore.isValidId; Shiina's ProjectStore (instance class, ids
// are UUIDs in projects/shiina-projects.json) has no isValidId, so Shiina's id
// regex itself ([A-Za-z0-9_-]{1,64}) is validated inline here.

/**
 * Sandbox workspace identity: either owned by a single conversation ([Conversation]) or by a whole project ([Project]).
 *
 * Conversations and the built-in fixed workspaces (`self-check`, `mcp-settings`) keep their original ID as the transport identity ([wire]),
 * with host directory `c-<id>` (or `h-<hash>`); project workspaces use `p:<id>` as the transport identity and host directory `p-<id>`.
 * Valid conversation IDs contain no `:`, so the two never collide in on-disk directories or serialised keys.
 *
 * Note: the host directory name itself is computed by Shiina's
 * [com.example.shiina.files.SandboxWorkspaceDirs.dirNameFor] (see [SandboxDirs]),
 * which is the single rule [com.example.shiina.files.SandboxPortImpl] uses too;
 * for every id Shiina's own rule accepts, the two rules agree.
 */
sealed interface WorkspaceKey {
    val wire: String

    data class Conversation(val id: String) : WorkspaceKey {
        override val wire: String get() = id
    }

    data class Project(val id: String) : WorkspaceKey {
        init {
            require(isValidProjectId(id)) { "invalid project workspace id: $id" }
        }

        override val wire: String get() = "$PROJECT_PREFIX$id"
    }

    companion object {
        private const val PROJECT_PREFIX = "p:"

        /** Shiina ProjectStore's id shape ([A-Za-z0-9_-]{1,64}); Shiina project ids are UUIDs. */
        private val PROJECT_ID = Regex("[A-Za-z0-9_-]{1,64}")

        fun isValidProjectId(id: String): Boolean = PROJECT_ID.matches(id)

        fun parse(wire: String): WorkspaceKey =
            if (wire.startsWith(PROJECT_PREFIX)) {
                val id = wire.removePrefix(PROJECT_PREFIX)
                if (isValidProjectId(id)) Project(id) else Conversation(wire)
            } else {
                Conversation(wire)
            }
    }
}
