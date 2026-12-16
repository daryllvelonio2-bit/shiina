package com.example.shiina.core.screen.vision

import com.example.shiina.core.model.Part
import com.example.shiina.core.prompt.Feedback
import kotlinx.coroutines.CancellationException
import java.util.Base64
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Images sent to any model (the main model's screen reads, screenshots and look-backs, the vision model, the verifier) all use this one encoding:
 * JPEG, long edge at most [MAX_SIDE], quality [QUALITY]. A full-resolution PNG costs thousands of tokens and megabytes, while screen reads rely on the control tree,
 * so the picture only needs a legible layout and text. JPEG is also a format every model service (including local services on the phone) can decode; originals may be WebP, HEIC etc.,
 * which many services cannot decode. Which pictures must not be sent (protected pages, payment pages) is the caller's decision; this file only handles encoding.
 */
object ModelImage {
    const val MAX_SIDE = 1280
    const val QUALITY = 80

    /**
     * The in-process image-processing implementation, installed at app start. Used when a caller passes no [ImageOps]: whichever path (subagent, verifier, future additions)
     * forgot to pass one still sends JPEG, never the original. Absent in a pure JVM environment (unit tests).
     */
    @Volatile var installed: ImageOps? = null

    /**
     * Encode into one image for the model; uses [installed] when [ops] is empty. [screenshotId]: which screen read's picture this is; null when not a screen picture.
     * When an encoder exists but cannot decode (corrupt, unrecognised format), do not send the original (sending it in its original format often fails the whole request); replace it with a sentence of explanation so the model tells the user honestly.
     * When neither exists (unit tests), send as-is, recognise mime by file header, and carry dimensions when they can be read.
     */
    fun part(img: ByteArray, ops: ImageOps?, screenshotId: Int? = null): Part {
        val encoder = ops ?: installed ?: return raw(img, screenshotId)
        val jpeg = attempt { encoder.toJpeg(img, MAX_SIDE, QUALITY) } ?: return Part.Text(Feedback["image_unreadable"])
        val size = attempt { encoder.size(jpeg) }
        return Part.Image(Base64.getEncoder().encodeToString(jpeg), "image/jpeg", size?.first ?: 0, size?.second ?: 0, screenshotId)
    }

    private fun raw(img: ByteArray, screenshotId: Int?): Part.Image {
        val size = pngSize(img)
        return Part.Image(Base64.getEncoder().encodeToString(img), mimeOf(img), size?.first ?: 0, size?.second ?: 0, screenshotId)
    }

    /** The size after scaling by [MAX_SIDE] (the same algorithm as [ImageOps.toJpeg]); for estimation. */
    fun scaled(width: Int, height: Int): Pair<Int, Int> {
        val f = MAX_SIDE.toDouble() / max(width, height)
        if (f >= 1.0) return width to height
        return max(1, (width * f).roundToInt()) to max(1, (height * f).roundToInt())
    }

    private inline fun <T> attempt(block: () -> T): T? = try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    private fun mimeOf(b: ByteArray): String = when {
        b.size >= 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte() -> "image/jpeg"
        b.size >= 12 && String(b, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP" -> "image/webp"
        b.size >= 4 && String(b, 0, 4, Charsets.ISO_8859_1) == "GIF8" -> "image/gif"
        else -> "image/png"
    }

    /** Read width and height directly from a PNG's IHDR; null when not a PNG. */
    private fun pngSize(b: ByteArray): Pair<Int, Int>? {
        if (b.size < 24 || b[0] != 0x89.toByte() || b[1] != 'P'.code.toByte() || b[2] != 'N'.code.toByte() || b[3] != 'G'.code.toByte()) return null
        fun int(at: Int) = ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)
        return int(16) to int(20)
    }
}
