package com.example.shiina.core.run

import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import kotlinx.coroutines.CancellationException
import java.util.concurrent.CopyOnWriteArrayList

/** Event distributor for one Run. Recording, UI, and delivery can each subscribe once; one receiver failing does not affect the others. */
class RunEventBus : RunSink {
    private val listeners = CopyOnWriteArrayList<RunSink>()

    fun subscribe(listener: RunSink): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }

    override fun event(e: RunEvent) {
        listeners.forEach { listener ->
            try { listener.event(e) }
            catch (e: CancellationException) { throw e }
            catch (_: Throwable) { /* A subscriber's failure must not interrupt the run */ }
        }
    }

    override fun media(runId: String?, mediaId: Int, png: ByteArray) {
        listeners.forEach { listener ->
            try { listener.media(runId, mediaId, png) }
            catch (e: CancellationException) { throw e }
            catch (_: Throwable) { /* As above */ }
        }
    }
}
