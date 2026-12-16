package com.example.shiina.core.learn.skills

import com.example.shiina.core.learn.knowledge.GuideInfo

/** The kind of plugin skills; names are `<plugin-id>/<skill-name>`, read-only, appearing and disappearing as plugins are enabled or disabled. */
const val PLUGIN_KIND = "plugin"

/** Read-only skills provided by enabled plugins; the implementation is provided by the app layer and read live from the current registry. */
interface PluginSkills {
    /** Return only enabled plugins' skills; kind = [PLUGIN_KIND], name = `<pluginId>/<skillName>`. */
    fun entries(): List<GuideInfo>

    /** Read one file's body (SKILL.md or an attachment, header removed); null when unreadable. */
    fun read(info: GuideInfo, file: String): String?
}
