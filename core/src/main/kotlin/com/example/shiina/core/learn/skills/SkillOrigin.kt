package com.example.shiina.core.learn.skills

import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Where an imported skill came from (stored in meta.json's `origin`): the source address, branch or tag, commit, the skill's path in the source,
 * the whole-tree fingerprint at import time ([SkillTree.hash]), licence, and fixes made at import. Later upstream-update checks and showing provenance in the UI rely on it.
 */
@Serializable
data class SkillOrigin(
    /** [KIND_GITHUB], [KIND_URL], [KIND_FILE], [KIND_FOLDER], [KIND_PASTE], [KIND_SHARE], [KIND_MARKET], [KIND_CHAT]. */
    val kind: String,
    /** Source address: GitHub repository address, download link, file name. */
    val url: String? = null,
    val ref: String? = null,
    val commit: String? = null,
    /** The skill directory's path in the source (empty for the root). */
    val path: String? = null,
    val importedAt: Long = 0,
    val treeHash: String? = null,
    val license: String? = null,
    /** Fixes made at import time ([SkillDiscovery] fix codes). */
    val adapters: List<String> = emptyList(),
    /** [FORMAT_STANDARD]: another family's standard skill, stored as-is with a note added at read time; [FORMAT_SHIINA]: already in Shiina format. */
    val format: String = FORMAT_STANDARD,
    /** Edited locally by the user after import. */
    val edited: Boolean = false,
    /** A display name written elsewhere in the source (Codex `agents/openai.yaml` interface.display_name). */
    val display: String? = null,
    /** The original marks it manual-only (Claude `disable-model-invocation`, Codex `allow_implicit_invocation: false`): kept out of the opening index. */
    val manualOnly: Boolean = false,
    /** The MCP servers it declares it needs. */
    val mcp: List<String> = emptyList(),
) {
    val standard: Boolean get() = format == FORMAT_STANDARD

    /** One human-readable provenance line, e.g. `github.com/anthropics/skills - skills/pdf`. */
    fun label(): String {
        val where = url?.removePrefix("https://")?.removePrefix("http://")?.removeSuffix(".git")?.trimEnd('/') ?: kind
        return listOfNotNull(where, path?.takeIf { it.isNotEmpty() }).joinToString(" · ")
    }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        const val KIND_GITHUB = "github"
        const val KIND_URL = "url"
        const val KIND_FILE = "file"
        const val KIND_FOLDER = "folder"
        const val KIND_PASTE = "paste"
        const val KIND_SHARE = "share"
        const val KIND_MARKET = "market"
        const val KIND_CHAT = "chat"
        const val FORMAT_STANDARD = "standard"
        const val FORMAT_SHIINA = "shiina"
        private val json = ShiinaJson.lenientKeysNoDefaults

        fun decode(text: String): SkillOrigin? = runCatching { json.decodeFromString(serializer(), text) }.getOrNull()
    }
}
