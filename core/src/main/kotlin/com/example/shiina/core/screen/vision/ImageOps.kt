package com.example.shiina.core.screen.vision

/**
 * Image-processing interface: input is encoded image bytes (screen-capture PNG etc.), output is likewise encoded bytes.
 * Box coordinates [box] are [left, top, right, bottom], normalised to 0-999, in the same terms as screen-read element bounds.
 */
interface ImageOps {
    fun size(img: ByteArray): Pair<Int, Int>

    /** 8x8 grayscale average hash; the smaller the [hamming] distance between two frames, the more alike they are. */
    fun aHash(img: ByteArray): Long

    /** Compress before sending to the model: long edge at most [maxSide]. */
    fun toJpeg(img: ByteArray, maxSide: Int = 1280, quality: Int = 80): ByteArray

    /** Draw a red box expanded by [expandPx] outside [box]. */
    fun drawFrame(img: ByteArray, box: IntArray, expandPx: Int = 3, strokePx: Int = 4): ByteArray

    fun crop(img: ByteArray, box: IntArray): ByteArray

    fun scale(img: ByteArray, factor: Double): ByteArray

    /** Per-pixel ARGB, row-major. */
    fun pixels(img: ByteArray): IntArray

    /** Almost entirely black: protected pages capture exactly like this. */
    fun isMostlyBlack(img: ByteArray): Boolean
}

fun hamming(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)
