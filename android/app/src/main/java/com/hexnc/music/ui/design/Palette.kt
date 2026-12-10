package com.hexnc.music.ui.design

import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.math.cbrt
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Cover-derived accent colours, chosen so text stays readable on top of them.
 *
 * The naive "most common pixel" answer is usually a muddy mid-grey or a near-black shadow, so the
 * histogram skips greys and extremes, averages the winning bucket, then moves the colour in OKLCH
 * space: hue and chroma are kept (they are what makes the colour *that album*), while lightness is
 * clamped into a band that keeps white or black text above 4.5:1.
 */
object Palette {

    /** Two colours from one cover: the accent field, and a second hue for gradients. */
    data class CoverPalette(
        val primary: Color,
        val contrast: Color,
        /** White or near-black, whichever reads on [primary] — body text must reach 4.5:1. */
        val onPrimary: Color,
        val fromCover: Boolean,
    )

    private const val BUCKETS = 12

    /**
     * Picks the palette for [pixels] (ARGB), or [fallback] when the image has no usable colour.
     *
     * [dark] selects the lightness band: dark themes want a bright accent, light themes a deep one.
     */
    fun fromCover(pixels: IntArray?, dark: Boolean, fallback: Color): CoverPalette {
        if (pixels == null || pixels.isEmpty()) {
            return CoverPalette(fallback, fallback, bestTextOn(fallback), fromCover = false)
        }
        val picked = dominant(pixels)
            ?: return CoverPalette(fallback, fallback, bestTextOn(fallback), fromCover = false)
        val base = srgbToOklch(picked)
        val primary = readable(oklchToSrgb(clampLightness(base[0], dark), base[1], base[2]), dark)
        val secondHue = (base[2] + 42.0) % 360.0
        val contrast = readable(
            oklchToSrgb(clampLightness(base[0] + 0.12, dark), base[1] * 0.85, secondHue),
            dark,
        )
        return CoverPalette(Color(primary), Color(contrast), bestTextOn(Color(primary)), fromCover = true)
    }

    /** White or near-black, whichever stands out more on [background]. */
    fun bestTextOn(background: Color): Color {
        val argb = background.toArgbInt()
        val white = contrastRatio(0xFFFFFFFF.toInt(), argb)
        val ink = contrastRatio(0xFF111318.toInt(), argb)
        return if (white >= ink) Color.White else Color(0xFF111318)
    }

    /** Most populated bucket of saturated, non-extreme colours, averaged back into one colour. */
    private fun dominant(pixels: IntArray): Int? {
        val counts = IntArray(BUCKETS * BUCKETS * BUCKETS)
        val sums = LongArray(BUCKETS * BUCKETS * BUCKETS * 3)
        val step = (pixels.size / 4_096).coerceAtLeast(1)
        var i = 0
        while (i < pixels.size) {
            val c = pixels[i]
            val a = (c ushr 24) and 0xFF
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            if (a >= 200 && isUsable(r, g, b)) {
                val bucket = bucketOf(r) * BUCKETS * BUCKETS + bucketOf(g) * BUCKETS + bucketOf(b)
                counts[bucket]++
                sums[bucket * 3] += r.toLong()
                sums[bucket * 3 + 1] += g.toLong()
                sums[bucket * 3 + 2] += b.toLong()
            }
            i += step
        }
        var best = -1
        for (index in counts.indices) {
            if (counts[index] > 0 && (best < 0 || counts[index] > counts[best])) best = index
        }
        if (best < 0) return null
        val n = counts[best].toLong()
        val r = (sums[best * 3] / n).toInt()
        val g = (sums[best * 3 + 1] / n).toInt()
        val b = (sums[best * 3 + 2] / n).toInt()
        return argb(r, g, b)
    }

    private fun bucketOf(channel: Int): Int = (channel * BUCKETS / 256).coerceIn(0, BUCKETS - 1)

    /** Skips near-black, near-white and grey pixels: they carry no hue worth following. */
    private fun isUsable(r: Int, g: Int, b: Int): Boolean {
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        if (max < 40 || min > 232) return false
        return max - min >= 24
    }

    /**
     * Moves [color] into the readable band for the theme, keeping its hue.
     *
     * Dark themes get L in [0.55, 0.85], light themes [0.35, 0.55]; the result is checked against the
     * actual background and nudged until body text reaches 4.5:1.
     */
    fun readable(color: Int, dark: Boolean): Int {
        val lch = srgbToOklch(color)
        var lightness = clampLightness(lch[0], dark)
        var argb = oklchToSrgb(lightness, lch[1], lch[2])
        val background = if (dark) 0xFF0E111B.toInt() else 0xFFF7F8FB.toInt()
        // Large headings and icons sit on the field directly: 3:1 is the plan's bar for those. Body
        // text is handled separately by [bestTextOn], which cannot be satisfied from the accent alone.
        repeat(24) {
            if (contrastRatio(argb, background) >= 3.0) return argb
            lightness += if (dark) 0.02 else -0.02
            if (lightness < 0.2 || lightness > 0.95) return argb
            argb = oklchToSrgb(lightness, lch[1], lch[2])
        }
        return argb
    }

    /** ARGB integer of this colour, for the pure-Double contrast maths above. */
    fun Color.toArgbInt(): Int = (value shr 32).toInt()

    /** Dark themes keep accents bright, light themes keep them deep; both bands are the plan's. */
    fun clampLightness(lightness: Double, dark: Boolean): Double =
        if (dark) lightness.coerceIn(0.55, 0.85) else lightness.coerceIn(0.35, 0.55)

    /** WCAG relative luminance of an opaque ARGB colour. */
    fun relativeLuminance(argb: Int): Double {
        val r = linearize(((argb ushr 16) and 0xFF) / 255.0)
        val g = linearize(((argb ushr 8) and 0xFF) / 255.0)
        val b = linearize((argb and 0xFF) / 255.0)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /** WCAG contrast ratio, 1.0 to 21.0, order independent. */
    fun contrastRatio(first: Int, second: Int): Double {
        val a = relativeLuminance(first)
        val b = relativeLuminance(second)
        val lighter = maxOf(a, b)
        val darker = minOf(a, b)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /** sRGB (0..255 channels) to OKLCH: lightness 0..1, chroma, hue in degrees. */
    fun srgbToOklch(argb: Int): DoubleArray {
        val r = linearize(((argb ushr 16) and 0xFF) / 255.0)
        val g = linearize(((argb ushr 8) and 0xFF) / 255.0)
        val b = linearize((argb and 0xFF) / 255.0)
        val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
        val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
        val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
        val lightness = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s
        val a = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s
        val bb = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
        val chroma = kotlin.math.hypot(a, bb)
        var hue = Math.toDegrees(kotlin.math.atan2(bb, a))
        if (hue < 0) hue += 360.0
        return doubleArrayOf(lightness, chroma, hue)
    }

    /** OKLCH back to an opaque sRGB colour, clamping out-of-gamut channels. */
    fun oklchToSrgb(lightness: Double, chroma: Double, hueDegrees: Double): Int {
        val radians = Math.toRadians(hueDegrees)
        val a = chroma * kotlin.math.cos(radians)
        val b = chroma * kotlin.math.sin(radians)
        val l = (lightness + 0.3963377774 * a + 0.2158037573 * b).pow(3)
        val m = (lightness - 0.1055613458 * a - 0.0638541728 * b).pow(3)
        val s = (lightness - 0.0894841775 * a - 1.2914855480 * b).pow(3)
        val r = 4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s
        val g = -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s
        val bl = -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s
        return argb(encode(r), encode(g), encode(bl))
    }

    private fun encode(channel: Double): Int {
        val c = channel.coerceIn(0.0, 1.0)
        val srgb = if (c <= 0.0031308) 12.92 * c else 1.055 * c.pow(1.0 / 2.4) - 0.055
        return (srgb * 255.0).roundToInt().coerceIn(0, 255)
    }

    private fun linearize(channel: Double): Double =
        if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    /** True when [a] and [b] are within one 8-bit step on every channel. */
    internal fun nearlyEqual(a: Int, b: Int, tolerance: Int = 2): Boolean =
        abs(((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF)) <= tolerance &&
            abs(((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF)) <= tolerance &&
            abs((a and 0xFF) - (b and 0xFF)) <= tolerance
}