package com.example.shiina.chat

import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.run.record.RunSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * P62 app-side pixel store: screenshot PNGs keyed by the core media id.
 *
 * Core `AnswerSource` / `RunEvent.Media` carry ids only — the pixels travel
 * on the separate `RunSink.media(mediaId, png)` channel (AgentLoop calls
 * `sink.media(shotId, picture)` just before emitting the Media event), so
 * this store is a [RunSink] the producer can delegate to: its `media()`
 * puts the frame under its id and `SourceScreen` resolves zoom/thumbnails
 * by `AnswerSource.mediaIds` instead of guessing from a live capture.
 *
 * In-memory only and capped (oldest evicted), like Mika's on-disk screens
 * but without files: pixels for restored runs from a previous process are
 * simply absent, and the source row then falls back to its excerpt text.
 * [version] ticks on every put/clear so composed callers can re-read.
 */
object SourcePixelStore : RunSink {
    private const val MAX_ENTRIES = 48
    private const val MAX_BYTES = 64 * 1024 * 1024

    private val lock = Any()
    private val pixels = LinkedHashMap<Int, ByteArray>()
    private var totalBytes = 0

    private val _version = MutableStateFlow(0L)

    /** Ticks whenever a frame is stored or the store is cleared. */
    val version: StateFlow<Long> = _version.asStateFlow()

    /** [RunEvent]s carry media ids only; pixels arrive exclusively via [media]. */
    override fun event(e: RunEvent) = Unit

    override fun media(mediaId: Int, png: ByteArray) = put(mediaId, png)

    fun put(mediaId: Int, png: ByteArray) {
        if (png.isEmpty()) return
        // A single frame larger than the whole budget can never be held and
        // must not evict everything else (or itself) trying to fit: reject it.
        if (png.size > MAX_BYTES) return
        val stored = png.copyOf()
        synchronized(lock) {
            // Re-insert so a refreshed frame counts as most-recent.
            pixels.remove(mediaId)?.let { totalBytes -= it.size }
            pixels[mediaId] = stored
            totalBytes += stored.size
            while (pixels.isNotEmpty() && (pixels.size > MAX_ENTRIES || totalBytes > MAX_BYTES)) {
                val eldest = pixels.entries.first()
                pixels.remove(eldest.key)
                totalBytes -= eldest.value.size
            }
        }
        _version.update { it + 1 }
    }

    fun get(mediaId: Int): ByteArray? = synchronized(lock) { pixels[mediaId]?.copyOf() }

    fun has(mediaId: Int): Boolean = synchronized(lock) { pixels.containsKey(mediaId) }

    /** First stored frame for [mediaIds], in list order; null when none is held. */
    fun firstFor(mediaIds: List<Int>): ByteArray? = mediaIds.firstNotNullOfOrNull { get(it) }

    fun mediaIds(): List<Int> = synchronized(lock) { pixels.keys.toList() }

    fun size(): Int = synchronized(lock) { pixels.size }

    fun clear() {
        synchronized(lock) {
            pixels.clear()
            totalBytes = 0
        }
        _version.update { it + 1 }
    }
}
