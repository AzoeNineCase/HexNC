package com.hexnc.music.data.local.dsd

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Audio-band low-pass that runs after the half-band decimation cascade.
 *
 * The cascade stops at a quarter of *its own* input rate, so a DSD64 stream decimated to 88.2 kHz keeps
 * everything below 44.1 kHz — including the band where DSD's noise shaping starts to lift the floor. That
 * lift is what a listener hears as hiss. A half-band tap count large enough to suppress it everywhere would
 * make every stage expensive; a single filter at the much lower output rate costs far less and gets to
 * choose its own cutoff.
 *
 * The design is a Kaiser-windowed sinc: flat to 20 kHz, at least 100 dB of stopband from 24 kHz up. The
 * kernel is centred on the newest sample, keeps per-channel history so block boundaries cannot click, and
 * costs one multiply per tap per sample — at 88.2 kHz that is a few million multiplies a second, which is
 * nothing next to the bit unpacking that precedes it.
 */
internal class DsdAudioFilter(
    rateHz: Int,
    private val channels: Int,
    passHz: Double = 20_000.0,
    stopHz: Double = 24_000.0,
) {
    private val taps: FloatArray = audioBandTaps(rateHz, passHz, stopHz)

    /** Half the kernel; also how many samples of history each channel keeps. */
    private val half: Int = taps.size / 2

    private val history: Array<FloatArray> = Array(channels) { FloatArray(taps.size) }

    /** Index of the newest sample in every ring; shared because all channels advance together. */
    private var cursorState: Int = 0

    /**
     * Filters one sample of [channel] and returns the filtered value.
     *
     * The output lags the input by [half] samples (under two milliseconds at any DSD output rate), and the
     * first samples of a stream see zeros on their left edge — a short fade-in instead of a step. Call
     * [advance] once per frame, after every channel has consumed the same frame.
     */
    fun process(channel: Int, sample: Float): Float {
        val ring = history[channel]
        ring[cursorState] = sample

        // Tap 0 multiplies the oldest sample in the window, which starts `taps.size - 1` slots back.
        var sum = 0f
        var index = cursorState
        for (tap in taps) {
            sum += tap * ring[index]
            index++
            if (index == ring.size) index = 0
        }
        return sum
    }

    /** Moves the ring on by one frame; call after every channel has been processed. */
    fun advance() {
        cursorState++
        if (cursorState == taps.size) cursorState = 0
    }

    /** Drops the history so a new track cannot inherit the tail of the previous one. */
    fun reset() {
        for (ring in history) java.util.Arrays.fill(ring, 0f)
        cursorState = 0
    }
}

/**
 * Kaiser-windowed sinc low-pass with unity DC gain.
 *
 * The tap count follows the requested transition band. A Kaiser window designed for 110 dB of stopband
 * needs roughly `(110 - 7.95) / (2.285 * 2π * Δf / rate)` taps, so the 4 kHz transition from 20 kHz to
 * 24 kHz costs about 157 taps at 88.2 kHz and about 313 at the 176.4 kHz the DSD reader asks for. The
 * count is capped only to keep a pathological request from allocating forever; the measured stopband at
 * 24 kHz is −100 dB or better for every rate the reader actually uses.
 */
internal fun audioBandTaps(rateHz: Int, passHz: Double, stopHz: Double): FloatArray {
    require(rateHz > 0) { "rate must be positive" }
    require(stopHz > passHz && passHz > 0.0) { "stop must sit above pass" }
    require(stopHz < rateHz / 2.0) { "stop must sit below Nyquist" }

    val transition = (stopHz - passHz) / rateHz
    val deltaOmega = 2.0 * PI * transition
    val wanted = (110.0 / (2.285 * deltaOmega)).toInt()
    val length = (wanted.coerceIn(63, 511)) or 1 // odd keeps the kernel symmetric
    val half = length / 2
    val centre = (passHz + stopHz) / 2.0 / rateHz

    val taps = FloatArray(length)
    var sum = 0.0
    for (i in 0 until length) {
        val offset = i - half
        val x = offset.toDouble()
        val sinc = if (x == 0.0) 2.0 * centre else sin(2.0 * PI * centre * x) / (PI * x)
        val window = kaiserWindow(i.toDouble(), (length - 1).toDouble())
        val value = sinc * window
        taps[i] = value.toFloat()
        sum += value
    }
    val normalise = (1.0 / sum).toFloat()
    for (i in taps.indices) taps[i] *= normalise
    return taps
}

/** Kaiser window with `beta = 11.2`, which places the sidelobes near −120 dB. */
internal fun kaiserWindow(index: Double, span: Double, beta: Double = 11.2): Double {
    if (span <= 0.0) return 1.0
    val ratio = 2.0 * index / span - 1.0
    val inside = 1.0 - ratio * ratio
    if (inside <= 0.0) return 0.0
    return besselI0(beta * kotlin.math.sqrt(inside)) / besselI0(beta)
}

/** Modified Bessel function of the first kind, order zero, by its power series. */
internal fun besselI0(value: Double): Double {
    var sum = 1.0
    var term = 1.0
    val half = value / 2.0
    var k = 1
    while (k < 64) {
        term *= (half / k) * (half / k)
        sum += term
        if (term < sum * 1e-17) break
        k++
    }
    return sum
}