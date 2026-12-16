package com.example.shiina.cap.phone.shell

/**
 * Whether a cold launch_app (cold=true) may end the process. Ending the process also clears this app's state on every display,
 * so as long as it has a task anywhere besides Shiina's display (even in the background), do not end it; launch normally instead.
 */
enum class ColdStart {
    RESTART, WARM, IN_USE;

    companion object {
        fun decide(taskDisplays: List<Int>, agentDisplay: Int, visibleOnMain: Boolean): ColdStart = when {
            visibleOnMain -> IN_USE
            taskDisplays.any { it != agentDisplay } -> WARM
            else -> RESTART
        }
    }
}
