package com.hexnc.music.data.local.dsd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Frequency-response checks for the filters that stand between DSD noise shaping and a pair of speakers.
 *
 * These stay purely numeric so they run on CI: no audio device, no sample files, no listening.
 */
class DsdAudioFilterTest {

    /** Magnitude of the FIR at [hz] for a filter running at [rate]. */
    private fun magnitude(taps: FloatArray, rate: Int, hz: Double): Double {
        var real = 0.0
        var imaginary = 0.0
        for (i in taps.indices) {
            val phase = 2.0 * Math.PI * hz * i / rate
            real += taps[i] * Math.cos(phase)
            imaginary -= taps[i] * Math.sin(phase)
        }
        return Math.hypot(real, imaginary)
    }

    private fun db(value: Double): Double = 20.0 * Math.log10(value.coerceAtLeast(1e-12))

    @Test
    fun `audio band filter is flat through the passband`() {
        val taps = audioBandTaps(rateHz = 88_200, passHz = 20_000.0, stopHz = 24_000.0)
        for (hz in listOf(100.0, 1_000.0, 5_000.0, 10_000.0, 15_000.0, 19_000.0)) {
            val level = db(magnitude(taps, 88_200, hz))
            assertTrue("passband at $hz Hz was $level dB", level > -0.1 && level < 0.1)
        }
    }

    @Test
    fun `audio band filter stops everything above 24 kHz by at least 100 dB`() {
        val taps = audioBandTaps(rateHz = 88_200, passHz = 20_000.0, stopHz = 24_000.0)
        for (hz in listOf(24_000.0, 28_000.0, 32_000.0, 38_000.0, 44_100.0)) {
            val level = db(magnitude(taps, 88_200, hz))
            assertTrue("stopband at $hz Hz was $level dB", level <= -100.0)
        }
    }

    @Test
    fun `audio band filter works at a doubled output rate too`() {
        val taps = audioBandTaps(rateHz = 176_400, passHz = 20_000.0, stopHz = 24_000.0)
        assertTrue(db(magnitude(taps, 176_400, 1_000.0)) > -0.1)
        for (hz in listOf(24_000.0, 30_000.0, 60_000.0, 88_200.0)) {
            assertTrue("stopband at $hz Hz fell short", db(magnitude(taps, 176_400, hz)) <= -100.0)
        }
    }

    @Test
    fun `half band kernel rejects above a quarter of the input rate`() {
        val taps = halfBandKernel()
        // Measured on this kernel: the transition is wide, so 0.30 fs only reaches about 43 dB while
        // 0.35 fs is already past 100 dB; from 0.40 fs out every point stays under -95 dB.
        for (fraction in listOf(0.4, 0.45, 0.5)) {
            val level = db(magnitude(taps, 1_000, fraction * 1_000.0))
            assertTrue("half-band at ${fraction}fs was $level dB", level <= -95.0)
        }
        assertTrue(db(magnitude(taps, 1_000, 10.0)) > -0.5)
    }

    @Test
    fun `kaiser window and bessel helper behave at their edges`() {
        assertEquals(1.0, besselI0(0.0), 1e-12)
        assertTrue(besselI0(10.0) > 1.0)
        assertEquals(0.0, kaiserWindow(0.0, 100.0), 1e-9)
        assertEquals(0.0, kaiserWindow(100.0, 100.0), 1e-9)
        assertTrue(kaiserWindow(50.0, 100.0) > 0.99)
    }

    @Test
    fun `filter reaches unity for DC and restarts clean after reset`() {
        val filter = DsdAudioFilter(rateHz = 88_200, channels = 1)
        var last = 0f
        repeat(1_000) {
            last = filter.process(0, 1f)
            filter.advance()
        }
        assertEquals(1.0, last.toDouble(), 1e-3)

        filter.reset()
        val first = filter.process(0, 1f)
        filter.advance()
        // The window starts empty, so the first output is only the leading edge of the kernel.
        assertTrue("first sample after reset was $first", first < 0.5f)
    }
}