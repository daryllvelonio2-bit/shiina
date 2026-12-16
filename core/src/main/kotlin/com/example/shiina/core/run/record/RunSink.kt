package com.example.shiina.core.run.record

/** Receiver of run records. Implementations swallow write errors themselves: a logging failure must not affect the task. */
interface RunSink {
    fun event(e: RunEvent)

    /** [png] is the [mediaId]-th stored frame of run [runId]; a null [runId] means the legacy entry point (no opening information). */
    fun media(runId: String?, mediaId: Int, png: ByteArray) {}

    companion object {
        val NONE: RunSink = object : RunSink {
            override fun event(e: RunEvent) {}
        }
    }
}
