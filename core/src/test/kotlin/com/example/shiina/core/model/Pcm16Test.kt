package com.example.shiina.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * JVM tests for the shared PCM/WAV helpers (M22): the app-side
 * `voice/Pcm16.kt` duplicate was deleted and its pure halves now live in
 * `:core`, so every branch here runs without Android — byte/sample
 * conversion, resampling, level, WAV writing and chunk-tolerant parsing.
 */
class Pcm16Test {

    @Test
    fun toBytesAndToSamplesRoundTripLittleEndian() {
        val samples = shortArrayOf(0, 1, -1, 32767, -32768, 1234, -1234)
        val bytes = Pcm16.toBytes(samples)
        assertEquals(samples.size * 2, bytes.size)
        assertTrue(samples.contentEquals(Pcm16.toSamples(bytes)))
    }

    @Test
    fun toBytesAndToSamplesHonourACount() {
        val samples = shortArrayOf(11, 22, 33)
        val bytes = Pcm16.toBytes(samples, 2)
        assertEquals(4, bytes.size)
        assertEquals(2, Pcm16.toSamples(bytes).size)
        assertEquals(11.toShort(), Pcm16.toSamples(bytes)[0])
    }

    @Test
    fun resampleKeepsIdentityAndSizes() {
        val samples = shortArrayOf(0, 100, 200, 300)
        assertTrue(samples === Pcm16.resample(samples, 16_000, 16_000))
        assertTrue(Pcm16.resample(ShortArray(0), 16_000, 24_000).isEmpty())
        // 4 samples at 8 kHz become 6 at 12 kHz.
        assertEquals(6, Pcm16.resample(samples, 8_000, 12_000).size)
        // A single sample never divides by zero and still yields at least one sample.
        assertEquals(1, Pcm16.resample(shortArrayOf(7), 16_000, 8_000).size)
    }

    @Test
    fun levelIsRmsScaledToTheCallersFullScale() {
        assertEquals(0f, Pcm16.level(shortArrayOf(0, 0, 0)), 0.0001f)
        // Full-scale square wave: RMS == full scale.
        assertEquals(1f, Pcm16.level(shortArrayOf(32767, -32768, 32767, -32768)), 0.001f)
        // 16-bit full scale is 32768, not 32767: half scale reads about 0.5.
        assertEquals(0.5f, Pcm16.level(shortArrayOf(16384, 16384)), 0.001f)
        assertEquals(0f, Pcm16.level(shortArrayOf(1, 2, 3), 0), 0.0001f)
        // A smaller caller-chosen scale is applied verbatim (the level-meter case).
        assertEquals(1f, Pcm16.level(shortArrayOf(8_000), 1, 8_000.0), 0.001f)
        assertEquals(1f, Pcm16.level(shortArrayOf(-9_999), 1, 8_000.0), 0.001f)
    }

    @Test
    fun levelOverBytesMatchesLevelOverSamples() {
        val samples = shortArrayOf(1_000, -2_000, 3_000, -4_000)
        val bytes = Pcm16.toBytes(samples)
        assertEquals(Pcm16.level(samples), Pcm16.level(bytes, bytes.size), 0.0001f)
        assertEquals(0f, Pcm16.level(bytes, 0), 0.0001f)
    }

    @Test
    fun wavHeaderIsAStandard44BytePcmHeader() {
        val header = Pcm16.wavHeader(1_000, 24_000, channels = 1)
        assertEquals(44, header.size)
        assertEquals("RIFF", String(header, 0, 4, Charsets.ISO_8859_1))
        assertEquals("WAVE", String(header, 8, 4, Charsets.ISO_8859_1))
        assertEquals("fmt ", String(header, 12, 4, Charsets.ISO_8859_1))
        assertEquals("data", String(header, 36, 4, Charsets.ISO_8859_1))
        assertEquals(1_000, le32(header, 40))
        assertEquals(36 + 1_000, le32(header, 4))
        assertEquals(24_000, le32(header, 24))
        assertEquals(1, le16(header, 22))
        assertEquals(16, le16(header, 34))
    }

    @Test
    fun wavWrapsPcmBehindTheHeader() {
        val pcm = Pcm16.toBytes(shortArrayOf(1, 2, 3))
        val wav = Pcm16.wav(pcm, 16_000)
        assertEquals(44 + pcm.size, wav.size)
        assertTrue(Pcm16.parseWav(wav)!!.samples.contentEquals(shortArrayOf(1, 2, 3)))
        // Stereo: block align and sample rate travel together.
        val stereo = Pcm16.wav(Pcm16.toBytes(shortArrayOf(4, 8, 12, 16)), 8_000, channels = 2)
        assertEquals(4, le16(stereo, 32))
        assertEquals(32_000, le32(stereo, 28))
    }

    @Test
    fun parseWavReadsRateAndDownmixesChannels() {
        val decoded = Pcm16.parseWav(Pcm16.wav(Pcm16.toBytes(shortArrayOf(100, 200)), 8_000))!!
        assertEquals(8_000, decoded.sampleRate)
        assertTrue(decoded.samples.contentEquals(shortArrayOf(100, 200)))

        // Stereo frames average down to one mono sample per frame.
        val stereo = Pcm16.parseWav(Pcm16.wav(Pcm16.toBytes(shortArrayOf(100, 300, 10, 30)), 16_000, channels = 2))!!
        assertEquals(16_000, stereo.sampleRate)
        assertTrue(stereo.samples.contentEquals(shortArrayOf(200, 20)))
    }

    @Test
    fun parseWavSkipsUnknownChunksBeforeData() {
        val wav = withJunkChunk(Pcm16.toBytes(shortArrayOf(7, 9)), 16_000)
        val decoded = Pcm16.parseWav(wav)!!
        assertEquals(16_000, decoded.sampleRate)
        assertTrue(decoded.samples.contentEquals(shortArrayOf(7, 9)))
    }

    @Test
    fun fromFloatsScalesAndClamps() {
        // M22: the one float-to-PCM16 conversion (VAD/STT paths share it).
        val out = Pcm16.fromFloats(floatArrayOf(0f, 1f, -1f, 0.5f, 2f, -2f))
        assertEquals(0.toShort(), out[0])
        assertEquals(32767.toShort(), out[1])
        assertEquals((-32767).toShort(), out[2])
        assertEquals((0.5f * 32767f).toInt().toShort(), out[3])
        assertEquals(32767.toShort(), out[4])
        assertEquals((-32767).toShort(), out[5])
        assertTrue(Pcm16.fromFloats(FloatArray(0)).isEmpty())
    }

    @Test
    fun parseWavRejectsWhatIsNotA16BitRiffWave() {
        assertNull(Pcm16.parseWav(ByteArray(0)))
        assertNull(Pcm16.parseWav("not a wave file at all".toByteArray()))
        assertNull(Pcm16.parseWav(ByteArray(100)))
        // RIFF/WAVE with no fmt and no data chunk.
        val headerOnly = ByteArrayOutputStream().apply {
            write("RIFF".toByteArray(Charsets.ISO_8859_1)); write(le32Bytes(4)); write("WAVE".toByteArray(Charsets.ISO_8859_1))
        }.toByteArray()
        assertNull(Pcm16.parseWav(headerOnly))
        // 8-bit PCM is not this helper's format.
        val eightBit = ByteArrayOutputStream().apply {
            write("RIFF".toByteArray(Charsets.ISO_8859_1)); write(le32Bytes(40)); write("WAVE".toByteArray(Charsets.ISO_8859_1))
            write("fmt ".toByteArray(Charsets.ISO_8859_1)); write(le32Bytes(16)); write(le16Bytes(1))
            write(le16Bytes(1)); write(le32Bytes(8_000)); write(le32Bytes(8_000)); write(le16Bytes(1)); write(le16Bytes(8))
            write("data".toByteArray(Charsets.ISO_8859_1)); write(le32Bytes(4)); write(byteArrayOf(1, 2, 3, 4))
        }.toByteArray()
        assertNull(Pcm16.parseWav(eightBit))
    }

    @Test
    fun parseWavToleratesStreamingSizesAndHugeLengths() {
        // A WAV whose data length was never written back (0xFFFFFFFF) reads to the end.
        val pcm = Pcm16.toBytes(shortArrayOf(5, 6, 7))
        val wav = Pcm16.wav(pcm, 16_000).copyOf()
        putLe32(wav, 40, 0xFFFF_FFFF.toInt())
        val decoded = Pcm16.parseWav(wav)!!
        assertTrue(decoded.samples.contentEquals(shortArrayOf(5, 6, 7)))
        // A data length longer than the file reads what is there.
        val short = Pcm16.wav(pcm, 16_000).copyOf()
        putLe32(short, 40, 9_999)
        assertTrue(Pcm16.parseWav(short)!!.samples.contentEquals(shortArrayOf(5, 6, 7)))
    }

    @Test
    fun rawSamplesTakesTheDataChunkVerbatim() {
        val pcm = Pcm16.toBytes(shortArrayOf(1, -2, 3))
        val wav = Pcm16.wav(pcm, 24_000)
        assertTrue(Pcm16.rawSamples(wav).contentEquals(shortArrayOf(1, -2, 3)))
        // No data chunk at all: the bytes after the standard header are read.
        val noChunks = ByteArray(44 + pcm.size)
        pcm.copyInto(noChunks, 44)
        assertTrue(Pcm16.rawSamples(noChunks).contentEquals(shortArrayOf(1, -2, 3)))
        // A truncated/never-finalised length reads to the end of the file.
        putLe32(wav, 40, 0xFFFF_FFFF.toInt())
        assertTrue(Pcm16.rawSamples(wav).contentEquals(shortArrayOf(1, -2, 3)))
        // Nothing before the data start reads nothing, not a broken slice.
        assertTrue(Pcm16.rawSamples(ByteArray(10)).isEmpty())
    }

    @Test
    fun downmixAveragesInterleavedChannels() {
        val samples = shortArrayOf(10, 20, 30, 40)
        assertTrue(samples === Pcm16.downmix(samples, 1))
        assertTrue(Pcm16.downmix(samples, 2).contentEquals(shortArrayOf(15, 35)))
    }

    @Test
    fun upsamplerTurnsTwoSixteenthKilohertzSamplesIntoThreeAndCarriesItsTail() {
        val upsampler = Pcm16.Upsampler16To24()
        val first = upsampler.convert(Pcm16.toBytes(shortArrayOf(0, 300)), 4)
        assertEquals(6, first.size)
        assertTrue(Pcm16.toSamples(first).contentEquals(shortArrayOf(0, 0, 200)))
        // The second call starts from the tail of the first: (2*300 + 600)/3.
        val second = upsampler.convert(Pcm16.toBytes(shortArrayOf(600, 900)), 4)
        assertTrue(Pcm16.toSamples(second).contentEquals(shortArrayOf(400, 600, 800)))
        // An odd chunk leaves one sample behind; the next call picks it up without dropping output.
        val odd = Pcm16.Upsampler16To24()
        assertEquals(6, odd.convert(Pcm16.toBytes(shortArrayOf(0, 300, 600)), 6).size)
        assertEquals(6, odd.convert(Pcm16.toBytes(shortArrayOf(900)), 2).size)
    }

    // ------------------------------------------------------------ helpers

    /** A WAV with a junk chunk between the header fields and `fmt `/`data`. */
    private fun withJunkChunk(pcm: ByteArray, rate: Int): ByteArray = ByteArrayOutputStream().apply {
        write("RIFF".toByteArray(Charsets.ISO_8859_1)); write(le32Bytes(4 + 8 + 3 + (44 - 8) + pcm.size))
        write("WAVE".toByteArray(Charsets.ISO_8859_1))
        write("junk".toByteArray(Charsets.ISO_8859_1)); write(le32Bytes(3)); write(byteArrayOf(1, 2, 3, 0))
        write("fmt ".toByteArray(Charsets.ISO_8859_1)); write(le32Bytes(16)); write(le16Bytes(1))
        write(le16Bytes(1)); write(le32Bytes(rate)); write(le32Bytes(rate * 2)); write(le16Bytes(2)); write(le16Bytes(16))
        write("data".toByteArray(Charsets.ISO_8859_1)); write(le32Bytes(pcm.size)); write(pcm)
    }.toByteArray()

    private fun le32(bytes: ByteArray, at: Int): Int =
        (0..3).fold(0) { acc, k -> acc or ((bytes[at + k].toInt() and 0xFF) shl (8 * k)) }

    private fun le16(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    private fun putLe32(bytes: ByteArray, at: Int, value: Int) {
        for (k in 0..3) bytes[at + k] = (value ushr (8 * k)).toByte()
    }

    private fun le32Bytes(value: Int): ByteArray = ByteArray(4) { k -> (value ushr (8 * k)).toByte() }

    private fun le16Bytes(value: Int): ByteArray = ByteArray(2) { k -> (value ushr (8 * k)).toByte() }
}
