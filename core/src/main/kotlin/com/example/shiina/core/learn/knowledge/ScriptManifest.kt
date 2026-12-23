package com.example.shiina.core.learn.knowledge

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import com.example.shiina.core.workspace.SandboxPaths
import com.example.shiina.core.ShiinaJson

/**
 * One item in a skill script manifest (`scripts/manifest.json`); [file] is a path relative to the skill directory.
 * [interpreter] Only imported skills have [interpreter] (determined by extension and shebang, see SkillDeps); `apk:`, `py:`, and `npm:` entries in [needs] are installed on an imported skill's first run.
 */
@Serializable
data class ScriptEntry(
    val file: String, val runnable: Boolean, val needs: List<String> = emptyList(), val network: Boolean = false, val reason: String? = null,
    val interpreter: String? = null,
)

/**
 * A skill directory's `scripts/manifest.json`: `[{file, runnable, needs, network, reason?}]`; [ScriptEntry.file] is relative to the skill directory.
 * run_bundled_script and knowledge_read, skill_read all follow it.
 */
object ScriptManifest {
    const val NEEDS_NETWORK = "needs network access: the user can turn on \"Allow scripts to go online\" (allow scripts to go online) in Shiina's settings"
    private val json = ShiinaJson.lenientKeysNoDefaults

    fun encode(entries: List<ScriptEntry>): String = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(ScriptEntry.serializer()), entries)
    private val INTERPRETERS = mapOf("py" to "/usr/bin/python3", "mjs" to "/usr/bin/node", "js" to "/usr/bin/node", "sh" to "/bin/sh", "bash" to "/bin/bash", "cjs" to "/usr/bin/node")

    /** Empty when unreadable; entries whose path is not relative to the skill directory are dropped. */
    fun parse(text: String): List<ScriptEntry> = try {
        json.decodeFromString<List<ScriptEntry>>(text).filter { safe(it.file) }
    } catch (e: SerializationException) {
        emptyList()
    } catch (e: IllegalArgumentException) {
        emptyList()
    }

    /** Use absolute paths: unaffected by same-named files in the workspace or by PATH. */
    fun interpreterFor(file: String): String? = INTERPRETERS[file.substringAfterLast('.', "").lowercase()]

    /** Whether it can run now, with a reason when it cannot: entries marked not runnable use their own reason; entries needing network while networking is off prompt opening it in Settings. */
    fun effectiveRunnable(e: ScriptEntry, networkAllowed: Boolean): Pair<Boolean, String?> = when {
        !e.runnable -> false to (e.reason ?: "cannot be run for now")
        (e.interpreter ?: interpreterFor(e.file)) == null -> false to "unsupported script type"
        e.network && !networkAllowed -> false to NEEDS_NETWORK
        else -> true to null
    }

    private fun safe(rel: String): Boolean {
        if (rel.isBlank() || rel.startsWith("/")) return false
        val base = "${SandboxPaths.SKILLS}/x"
        return SandboxPaths.normalize(rel, base)?.startsWith("$base/") == true
    }
}
