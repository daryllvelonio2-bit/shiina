package com.example.shiina.core.safety.gate

/** The target app could not be restored to Shiina's screen; hand the reason to the model. */
class TargetAppRestoreFailed(val packageName: String, message: String) : Exception(message) {
    internal companion object { const val CODE = "target_app_restore_failed" }
}
