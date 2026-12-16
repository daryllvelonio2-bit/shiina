package com.example.shiina.core.agent

/** Explicit all-off value for the speed switches; the app's first-run default is decided by FeatureFlags. */
data class SpeedFlags(
    val inlineScreen: Boolean = false,
    val batchSteps: Boolean = false,
    val replay: Boolean = false,
    val deepLinks: Boolean = false,
    val lightSteps: Boolean = false,
    /** Elements first; give the main model an image only when elements are unclear or the model explicitly asks. */
    val adaptiveVision: Boolean = false,
    val tablesAtBirth: Boolean = false,
) {
    private fun on(): Map<String, Boolean> = mapOf(
        "inlineScreen" to inlineScreen, "batchSteps" to batchSteps,
        "replay" to replay, "deepLinks" to deepLinks, "lightSteps" to lightSteps,
        "adaptiveVision" to adaptiveVision, "tablesAtBirth" to tablesAtBirth,
    )

    /** Enabled switch names joined by commas in alphabetical order; "none" for all off. [parse] can read it back. */
    fun describe(): String = on().filterValues { it }.keys.sorted().joinToString(",").ifEmpty { NONE }

    companion object {
        private const val NONE = "none"
        val OFF = SpeedFlags()
        private val KEYS = OFF.on().keys
        /** Graduated or removed switches: stored settings and evaluation parameters may still contain them; skip when read. */
        private val RETIRED = setOf("cacheFriendlyPrune", "parallelTasks", "structuredCompaction")

        /** "none" (or empty) = all off; otherwise comma-separated `key=on|off` or a bare key name (= on). Unknown keys or values throw [IllegalArgumentException]. */
        fun parse(spec: String): SpeedFlags {
            val s = spec.trim()
            if (s.isEmpty() || s == NONE) return OFF
            val set = mutableMapOf<String, Boolean>()
            for (item in s.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
                val key = item.substringBefore('=').trim()
                val value = if ('=' in item) item.substringAfter('=').trim() else "on"
                if (key in RETIRED) continue
                require(key in KEYS) { "unknown speed flag: $key" }
                set[key] = when (value) {
                    "on" -> true
                    "off" -> false
                    else -> throw IllegalArgumentException("speed flag $key must be on or off, got $value")
                }
            }
            fun f(k: String) = set[k] ?: false
            return SpeedFlags(f("inlineScreen"), f("batchSteps"), f("replay"), f("deepLinks"), f("lightSteps"), f("adaptiveVision"), f("tablesAtBirth"))
        }
    }
}
