package com.example.shiina.core.learn.knowledge

/** Whether a script in a knowledge or skill directory can run right now; when it cannot, [reason] states why. */
data class ScriptState(val file: String, val runnable: Boolean, val reason: String?)

/** Capabilities that can run bundled scripts, for knowledge_read, skill_read, and reference-material notes. */
interface BundledScripts {
    /** This task provides script-running tools (the runtime may still be preparing). */
    fun offered(): Boolean

    /** When the runtime is ready, first reconcile the skill directory with the bundled copy and return true; false when not ready. */
    suspend fun ready(): Boolean

    /** [skillDir] Scripts in the manifest under [skillDir] and whether each can run now. */
    fun scripts(skillDir: String): List<ScriptState>
}
