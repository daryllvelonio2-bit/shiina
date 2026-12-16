package com.example.shiina.core.cap.sandbox

/**
 * Result of one sandbox command. [output] is merged stdout and stderr (at most 1 MB),
 * excess dropped and counted in [droppedBytes]; [killedBySystem]: killed by the system (usually OOM); [network]: whether networking was on at runtime.
 */
data class CommandResult(
    val exitCode: Int, val timedOut: Boolean, val killedBySystem: Boolean, val durationMs: Long,
    val output: String, val droppedBytes: Long, val network: Boolean,
)
