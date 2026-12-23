package com.example.shiina.remoteapp

import com.example.shiina.core.workspace.AtomicFiles
import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Which remote path is used (the phone's own Tailscale node, or a self-hosted gateway) and whether
 * Tailscale is on, kept as one small JSON file (no secrets: Tailscale's sign-in state lives in its own
 * directory). An empty [mode] means it was never chosen: a paired gateway uses the gateway, anything else
 * uses Tailscale. [enabled] is true only after "sign in to Tailscale" was pressed, and goes back to false
 * on sign-out.
 */
@Serializable
data class TailscaleConfig(val mode: String? = null, val enabled: Boolean? = null) {
    val on get() = enabled == true
}

class TailscaleSettingsStore(private val dir: File) {
    private val file = File(dir, "remote-tailscale.json")
    private val mutable = MutableStateFlow(runCatching { json.decodeFromString<TailscaleConfig>(file.readText()) }.getOrNull() ?: TailscaleConfig())
    val config: StateFlow<TailscaleConfig> = mutable.asStateFlow()

    @Synchronized fun setMode(mode: String) = save(config.value.copy(mode = mode))
    @Synchronized fun setEnabled(on: Boolean) = save(config.value.copy(enabled = on))

    private fun save(next: TailscaleConfig) {
        dir.mkdirs()
        check(AtomicFiles.write(file, json.encodeToString(TailscaleConfig.serializer(), next), durable = false)) { "Cannot save remote settings" }
        mutable.value = next
    }

    companion object {
        const val TAILSCALE = "tailscale"
        const val GATEWAY = "gateway"
        private val json = ShiinaJson.lenientKeysEncodeDefaults
    }
}
