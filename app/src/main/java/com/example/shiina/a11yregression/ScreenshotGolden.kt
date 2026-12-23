package com.example.shiina.a11yregression

import android.graphics.Bitmap
import android.graphics.Color
import java.io.File
import kotlin.math.abs

/**
 * IMP-198 screenshot golden comparison: pure pixel-diff with a tolerance.
 * Same size is required; per-pixel channel delta above [threshold] counts
 * as a changed pixel. Returns the fraction of changed pixels (0..1).
 * Goldens live next to the test resources; update mode writes them.
 */
object ScreenshotGolden {
    fun diffFraction(a: Bitmap, b: Bitmap, threshold: Int = 24): Double {
        if (a.width != b.width || a.height != b.height) return 1.0
        var changed = 0L
        val total = a.width.toLong() * a.height.toLong()
        val pa = IntArray(a.width * a.height)
        val pb = IntArray(b.width * b.height)
        a.getPixels(pa, 0, a.width, 0, 0, a.width, a.height)
        b.getPixels(pb, 0, b.width, 0, 0, b.width, b.height)
        for (i in pa.indices) {
            val d = abs(Color.red(pa[i]) - Color.red(pb[i])) +
                abs(Color.green(pa[i]) - Color.green(pb[i])) +
                abs(Color.blue(pa[i]) - Color.blue(pb[i]))
            if (d > threshold * 3) changed++
        }
        return if (total == 0L) 0.0 else changed.toDouble() / total.toDouble()
    }

    /** True when [actual] is within [maxChangedFraction] of [golden]. */
    fun matches(golden: Bitmap, actual: Bitmap, maxChangedFraction: Double = 0.01): Boolean =
        diffFraction(golden, actual) <= maxChangedFraction

    /** Writes [bitmap] as PNG (golden capture / update mode). */
    fun savePng(bitmap: Bitmap, file: File) {
        file.parentFile?.mkdirs()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
