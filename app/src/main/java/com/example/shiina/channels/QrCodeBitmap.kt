package com.example.shiina.channels

import android.graphics.Bitmap
import android.graphics.Color

/**
 * IMP-097 — minimal QR encoder for the WeChat pairing link.
 *
 * No QR library exists in gradle/libs.versions.toml / app/build.gradle.kts
 * (verified 2026-12-24), and adding one is outside this pass, so this file
 * encodes byte-mode, error-correction level M, versions 1-10 directly
 * (ISO/IEC 18004): Reed-Solomon over GF(256) with primitive polynomial
 * 0x11D, standard format/version information, and lowest-penalty mask
 * selection. The same algorithm was verified byte-identical against
 * qrencode 4.1.1 (-l M) module-for-module and decodable by zbarimg for
 * representative inputs (short text through 213 UTF-8 bytes, version 10).
 * Payloads longer than version 10-M (213 bytes) return null; the caller
 * then falls back to showing the raw link text plus Copy/Open actions.
 * Rendering is high-contrast black-on-white with a 4-module quiet zone so
 * phone cameras can scan the on-screen code.
 */
object QrCodeBitmap {
    // Level-M block table, versions 1..10: (ecCodewordsPerBlock, groups of
    // (blockCount, dataCodewordsPerBlock)).
    private val ecBlocks: Array<Pair<Int, Array<Pair<Int, Int>>>> = arrayOf(
        10 to arrayOf(1 to 16),
        16 to arrayOf(1 to 28),
        26 to arrayOf(1 to 44),
        18 to arrayOf(2 to 32),
        24 to arrayOf(2 to 43),
        16 to arrayOf(4 to 27),
        18 to arrayOf(4 to 31),
        22 to arrayOf(2 to 38, 2 to 39),
        22 to arrayOf(3 to 36, 2 to 37),
        26 to arrayOf(4 to 43, 1 to 44),
    )
    private val alignments: Array<IntArray> = arrayOf(
        intArrayOf(),
        intArrayOf(6, 18),
        intArrayOf(6, 22),
        intArrayOf(6, 26),
        intArrayOf(6, 30),
        intArrayOf(6, 34),
        intArrayOf(6, 22, 38),
        intArrayOf(6, 24, 42),
        intArrayOf(6, 26, 46),
        intArrayOf(6, 28, 50),
    )

    private val expTable = IntArray(512)
    private val logTable = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            expTable[i] = x
            logTable[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) expTable[i] = expTable[i - 255]
    }

    private fun gmul(a: Int, b: Int): Int =
        if (a == 0 || b == 0) 0 else expTable[logTable[a] + logTable[b]]

    /** Generator polynomial (highest-degree first, leading 1). */
    private fun rsGenerator(degree: Int): IntArray {
        var poly = intArrayOf(1) // lowest-degree first while building
        for (i in 0 until degree) {
            val a = expTable[i]
            val next = IntArray(poly.size + 1)
            for (k in next.indices) {
                var v = 0
                if (k < poly.size) v = v xor gmul(a, poly[k])
                if (k > 0) v = v xor poly[k - 1]
                next[k] = v
            }
            poly = next
        }
        return poly.reversedArray()
    }

    private fun rsEncode(data: IntArray, generator: IntArray): IntArray {
        val rem = IntArray(generator.size - 1)
        for (b in data) {
            val factor = b xor rem[0]
            rem.copyInto(rem, 0, 1, rem.size)
            rem[rem.size - 1] = 0
            if (factor != 0) {
                for (j in rem.indices) rem[j] = rem[j] xor gmul(generator[j + 1], factor)
            }
        }
        return rem
    }

    private fun dataCodewords(version: Int): Int =
        ecBlocks[version - 1].second.sumOf { (count, per) -> count * per }

    private fun byteCapacity(version: Int): Int {
        val countBits = if (version < 10) 8 else 16
        return (dataCodewords(version) * 8 - 4 - countBits) / 8
    }

    private fun buildStream(bytes: ByteArray, version: Int): IntArray {
        val bits = ArrayList<Int>()
        fun put(value: Int, count: Int) {
            for (i in count - 1 downTo 0) bits.add((value ushr i) and 1)
        }
        put(0b0100, 4)
        put(bytes.size, if (version < 10) 8 else 16)
        for (b in bytes) put(b.toInt() and 0xFF, 8)
        val capacity = dataCodewords(version) * 8
        put(0, minOf(4, capacity - bits.size))
        while (bits.size % 8 != 0) bits.add(0)
        var padFlip = false
        while (bits.size < capacity) {
            put(if (padFlip) 0x11 else 0xEC, 8)
            padFlip = !padFlip
        }
        val out = IntArray(bits.size / 8)
        for (i in out.indices) {
            var v = 0
            for (j in 0 until 8) v = (v shl 1) or bits[i * 8 + j]
            out[i] = v
        }
        return out
    }

    private fun interleave(data: IntArray, version: Int): IntArray {
        val (ecLen, groups) = ecBlocks[version - 1]
        val blocks = ArrayList<IntArray>()
        var offset = 0
        for ((count, per) in groups) {
            repeat(count) {
                blocks.add(data.copyOfRange(offset, offset + per))
                offset += per
            }
        }
        val generator = rsGenerator(ecLen)
        val ecs = blocks.map { rsEncode(it, generator) }
        val result = ArrayList<Int>()
        val maxData = blocks.maxOf { it.size }
        for (i in 0 until maxData) {
            for (b in blocks) if (i < b.size) result.add(b[i])
        }
        for (i in 0 until ecLen) {
            for (e in ecs) result.add(e[i])
        }
        return result.toIntArray()
    }

    private fun formatBits(mask: Int): Int {
        val data5 = (0b00 shl 3) or mask // level M
        var d = data5 shl 10
        val g = 0b10100110111
        for (i in 14 downTo 10) {
            if ((d ushr i) and 1 != 0) d = d xor (g shl (i - 10))
        }
        return ((data5 shl 10) or d) xor 0b101010000010010
    }

    private fun versionBits(version: Int): Int {
        var d = version shl 12
        val g = 0b1111100100101
        for (i in 17 downTo 12) {
            if ((d ushr i) and 1 != 0) d = d xor (g shl (i - 12))
        }
        return (version shl 12) or d
    }

    private fun maskCondition(mask: Int, r: Int, c: Int): Boolean = when (mask) {
        0 -> (r + c) % 2 == 0
        1 -> r % 2 == 0
        2 -> c % 3 == 0
        3 -> (r + c) % 3 == 0
        4 -> (r / 2 + c / 3) % 2 == 0
        5 -> (r * c) % 2 + (r * c) % 3 == 0
        6 -> ((r * c) % 2 + (r * c) % 3) % 2 == 0
        else -> ((r + c) % 2 + (r * c) % 3) % 2 == 0
    }

    /**
     * Function-module map for [version] (size = 17+4v): 1 = dark module,
     * 0 = light module, -1 = data cell.
     */
    private fun baseMatrix(version: Int): Array<IntArray> {
        val size = 17 + 4 * version
        val m = Array(size) { IntArray(size) { -1 } }
        fun finder(top: Int, left: Int) {
            for (dy in -1..7) {
                for (dx in -1..7) {
                    val y = top + dy
                    val x = left + dx
                    if (x in 0 until size && y in 0 until size) {
                        m[y][x] = if ((dx in 0..6 && (dy == 0 || dy == 6)) ||
                            (dy in 0..6 && (dx == 0 || dx == 6)) ||
                            (dx in 2..4 && dy in 2..4)
                        ) 1 else 0
                    }
                }
            }
        }
        finder(0, 0)
        finder(0, size - 7)
        finder(size - 7, 0)
        for (i in 8 until size - 8) {
            if (m[6][i] == -1) m[6][i] = if (i % 2 == 0) 1 else 0
            if (m[i][6] == -1) m[i][6] = if (i % 2 == 0) 1 else 0
        }
        val centers = alignments[version - 1]
        for (cy in centers) {
            for (cx in centers) {
                if ((cx == 6 && cy == 6) || (cx == 6 && cy == size - 7) || (cx == size - 7 && cy == 6)) continue
                for (dy in -2..2) {
                    for (dx in -2..2) {
                        m[cy + dy][cx + dx] = if (maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1) 1 else 0
                    }
                }
            }
        }
        for (i in 0..8) {
            if (m[8][i] == -1) m[8][i] = 0
            if (m[i][8] == -1) m[i][8] = 0
        }
        for (i in 0 until 8) {
            if (m[8][size - 1 - i] == -1) m[8][size - 1 - i] = 0
            if (m[size - 1 - i][8] == -1) m[size - 1 - i][8] = 0
        }
        m[size - 8][8] = 1 // dark module
        if (version >= 7) {
            val vb = versionBits(version)
            for (i in 0 until 18) {
                val bit = if ((vb ushr i) and 1 != 0) 1 else 0
                m[i / 3][size - 11 + i % 3] = bit
                m[size - 11 + i % 3][i / 3] = bit
            }
        }
        return m
    }

    private fun placeData(m: Array<IntArray>, stream: IntArray) {
        val size = m.size
        val bits = ArrayList<Int>(stream.size * 8)
        for (b in stream) for (i in 7 downTo 0) bits.add((b ushr i) and 1)
        var idx = 0
        var upward = true
        var col = size - 1
        while (col > 0) {
            if (col == 6) col--
            val rows: IntProgression = if (upward) size - 1 downTo 0 else 0 until size
            for (r in rows) {
                for (dc in 0 downTo -1) {
                    val c = col + dc
                    if (m[r][c] == -1) {
                        m[r][c] = if (idx < bits.size) bits[idx] else 0
                        idx++
                    }
                }
            }
            upward = !upward
            col -= 2
        }
    }

    private fun applyMaskAndFormat(
        placed: Array<IntArray>,
        funcMap: Array<IntArray>,
        mask: Int,
    ): Array<BooleanArray> {
        val size = placed.size
        val out = Array(size) { r ->
            BooleanArray(size) { c ->
                val v = placed[r][c]
                val base = if (v == -1) false else v == 1
                if (funcMap[r][c] == -1 && maskCondition(mask, r, c)) !base else base
            }
        }
        val fb = IntArray(15) { i -> (formatBits(mask) ushr i) and 1 }
        val pos1 = listOf(
            8 to 0, 8 to 1, 8 to 2, 8 to 3, 8 to 4, 8 to 5, 8 to 7, 8 to 8,
            7 to 8, 5 to 8, 4 to 8, 3 to 8, 2 to 8, 1 to 8, 0 to 8,
        )
        for (i in pos1.indices) {
            val (r, c) = pos1[i]
            out[r][c] = fb[14 - i] == 1
        }
        for (i in 0 until 7) out[size - 1 - i][8] = fb[14 - i] == 1
        for (i in 0 until 8) out[8][size - 8 + i] = fb[7 - i] == 1
        out[size - 8][8] = true
        return out
    }

    private fun penalty(m: Array<BooleanArray>): Int {
        val size = m.size
        var score = 0
        for (horiz in listOf(true, false)) {
            for (i in 0 until size) {
                var run = 1
                var prev: Boolean? = null
                for (j in 0 until size) {
                    val v = if (horiz) m[i][j] else m[j][i]
                    if (v == prev) {
                        run++
                    } else {
                        if (prev != null && run >= 5) score += 3 + (run - 5)
                        prev = v
                        run = 1
                    }
                }
                if (run >= 5) score += 3 + (run - 5)
            }
        }
        for (r in 0 until size - 1) {
            for (c in 0 until size - 1) {
                if (m[r][c] == m[r][c + 1] && m[r][c] == m[r + 1][c] && m[r][c] == m[r + 1][c + 1]) score += 3
            }
        }
        val pat1 = booleanArrayOf(true, false, true, true, true, false, true, false, false, false, false)
        val pat2 = booleanArrayOf(false, false, false, false, true, false, true, true, true, false, true)
        for (horiz in listOf(true, false)) {
            for (i in 0 until size) {
                val line = BooleanArray(size) { j -> if (horiz) m[i][j] else m[j][i] }
                for (j in 0..size - 11) {
                    var eq1 = true
                    var eq2 = true
                    for (k in 0 until 11) {
                        if (line[j + k] != pat1[k]) eq1 = false
                        if (line[j + k] != pat2[k]) eq2 = false
                    }
                    if (eq1 || eq2) score += 40
                }
            }
        }
        var dark = 0
        for (row in m) for (v in row) if (v) dark++
        val pct = dark * 100.0 / (size * size)
        score += (kotlin.math.abs(pct - 50.0) / 5.0).toInt() * 10
        return score
    }

    /**
     * Encodes [text] (UTF-8 byte mode) as a module matrix, or null when the
     * payload exceeds version 10-M. Matrix cells are true = dark module.
     */
    fun encode(text: String): Array<BooleanArray>? {
        val bytes = text.toByteArray(Charsets.UTF_8)
        var version = -1
        for (v in 1..10) {
            if (bytes.size <= byteCapacity(v)) {
                version = v
                break
            }
        }
        if (version < 0) return null
        val stream = interleave(buildStream(bytes, version), version)
        val funcMap = baseMatrix(version)
        val placedArr = Array(funcMap.size) { r -> funcMap[r].clone() }
        placeData(placedArr, stream)
        var best: Array<BooleanArray>? = null
        var bestPenalty = Int.MAX_VALUE
        for (mask in 0..7) {
            val candidate = applyMaskAndFormat(placedArr, funcMap, mask)
            val p = penalty(candidate)
            if (p < bestPenalty) {
                bestPenalty = p
                best = candidate
            }
        }
        return best
    }

    /**
     * Renders [text] as a high-contrast QR [Bitmap] (black on white, 4-module
     * quiet zone), or null when [text] does not fit version 10-M.
     */
    fun bitmap(text: String, modulePx: Int = 12): Bitmap? {
        val matrix = encode(text) ?: return null
        val quiet = 4
        val total = matrix.size + 2 * quiet
        val side = total * modulePx
        val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        for (y in 0 until side) {
            val my = y / modulePx - quiet
            for (x in 0 until side) {
                val mx = x / modulePx - quiet
                val dark = my in matrix.indices && mx in matrix.indices && matrix[my][mx]
                bmp.setPixel(x, y, if (dark) Color.BLACK else Color.WHITE)
            }
        }
        return bmp
    }
}
