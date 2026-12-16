package com.example.shiina.core.self

import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.Concurrency
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.fail
import com.example.shiina.core.tool.ok
import com.example.shiina.core.tool.str
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * The model's only entry point for changing Shiina's own settings (implemented by the App; core knows only these keys).
 *
 * What can be changed is the App's call: **models and Keys, and data deletion, are never offered** -- the former would let the model swap out its own brain at the user's expense,
 * and the latter is irreversible. Everything offered is a reversible preference.
 */
interface SelfConfig {
    /** Which settings can be changed now, and each one's current value. */
    fun options(): List<Option>

    /** Change one setting; [value] must be in [Option.choices]. Returns null on success, otherwise a reason. */
    fun set(key: String, value: String): String?

    /** One setting; [label] is its human-readable name, [value] its current value, [choices] its allowed values (empty means free text). */
    data class Option(val key: String, val label: String, val value: String, val choices: List<String> = emptyList())
}

const val SETTINGS_LIST = "settings_list"
const val SETTINGS_SET = "settings_set"

private fun port(ctx: ToolContext): SelfConfig =
    ctx.config.selfConfig ?: error("settings tools are not offered in this run")

/** List the settings Shiina itself can change: key, human-readable name, current value, allowed values. Read-only. */
internal object SettingsList : AgentTool {
    override val verb = Verb.SettingsList
    override val label = "View settings"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe

    override fun available(ctx: ToolContext) = ctx.config.selfConfig != null

    override val def = ToolDef(SETTINGS_LIST, Prompts.tool(SETTINGS_LIST), emptyMap(), emptyList())

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution = ok {
        putJsonArray("settings") {
            port(ctx).options().forEach { o ->
                addJsonObject {
                    put("key", o.key); put("label", o.label); put("value", o.value)
                    if (o.choices.isNotEmpty()) putJsonArray("choices") { o.choices.forEach { add(it) } }
                }
            }
        }
    }
}

/** Change one of Shiina's own settings; key and value must both come from [SettingsList]. */
internal object SettingsSet : AgentTool {
    override val verb = Verb.SettingsSet
    override val label = "Change settings"
    override val risk = Risk.Write
    /** Screen-free: this changes Shiina's own settings, unrelated to the current task's screen. */
    override val offScreen = true

    override fun available(ctx: ToolContext) = ctx.config.selfConfig != null

    override val def = ToolDef(SETTINGS_SET, Prompts.tool(SETTINGS_SET), mapOf(
        "key" to str("The setting key from settings_list."),
        "value" to str("The new value, one of that setting's choices."),
    ), listOf("key", "value"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val key = a.str("key") ?: return fail("missing_key", "Give the setting key from settings_list.")
        val value = a.str("value") ?: return fail("missing_value", "Give the new value.")
        val problem = port(ctx).set(key, value)
        if (problem != null) return fail("bad_value", problem)
        return ok {
            put("key", key)
            put("value", port(ctx).options().firstOrNull { it.key == key }?.value ?: value)
        }.committing()
    }
}
