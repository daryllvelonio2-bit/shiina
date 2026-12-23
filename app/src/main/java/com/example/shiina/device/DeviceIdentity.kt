package com.example.shiina.device

/**
 * M33 — what this phone is: manufacturer, model, Android release, SDK and the supported ABIs
 * (most preferred first), all from Android's public `Build` fields (upstream
 * `core/device/DeviceIdentity.kt`). Feedback templates, diagnostics and the compatibility
 * self-check read this one object instead of each reading `Build` for itself.
 *
 * Upstream keeps this class in `:core`; Shiina's `:core` is outside this change's ownership and
 * already has its own copy of the model-name rule (`core/selfcheck/SelfCheck.kt` `DeviceFacts.modelName`),
 * so the app-side copy lives here and the app reads `Build` exactly once
 * ([DeviceProfiles.identity]). Reported as a cross-area follow-up.
 */
data class DeviceIdentity(
    val manufacturer: String,
    val model: String,
    val androidRelease: String,
    val sdk: Int,
    val abis: List<String>,
) {
    /** Model name, see [modelName]. */
    val modelName: String get() = modelName(manufacturer, model)

    companion object {
        /**
         * Model: when the model already carries the manufacturer name, write the model alone;
         * otherwise write "manufacturer model".
         */
        fun modelName(manufacturer: String, model: String): String =
            if (model.startsWith(manufacturer, ignoreCase = true)) model.trim() else "$manufacturer $model".trim()
    }
}
