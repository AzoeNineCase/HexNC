package com.hexnc.music.ui.design

import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The palette is the one part of the redesign with a hard correctness bar: text on top of a
 * cover-derived colour has to stay readable, which means the OKLCH round trip must be accurate and the
 * contrast guard must actually hold.
 */
class PaletteTest {

    @Test
    fun `contrast ratio matches the wcag reference values`() {
        assertEquals(21.0, Palette.contrastRatio(0xFFFFFFFF.toInt(), 0xFF000000.toInt()), 0.01)
        assertEquals(1.0, Palette.contrastRatio(0xFF3366CC.toInt(), 0xFF3366CC.toInt()), 0.001)
        val whiteOnBlue = Palette.contrastRatio(0xFFFFFFFF.toInt(), 0xFF0000FF.toInt())
        assertEquals(8.59, whiteOnBlue, 0.05)
    }

    @Test
    fun `srgb survives a trip through oklch`() {
        val samples = listOf(0xFF6D5DFC, 0xFF10B981, 0xFFF0508E, 0xFF0F9B8E, 0xFF8B5CF6, 0xFF7C8290)
        for (sample in samples) {
            val argb = sample.toInt()
            val lch = Palette.srgbToOklch(argb)
            val back = Palette.oklchToSrgb(lch[0], lch[1], lch[2])
            assertTrue("$sample came back as ${back.toUInt().toString(16)}", Palette.nearlyEqual(argb, back))
        }
    }

    @Test
    fun `lightness is clamped into the band each theme needs`() {
        assertEquals(0.55, Palette.clampLightness(0.2, dark = true), 1e-9)
        assertEquals(0.85, Palette.clampLightness(0.95, dark = true), 1e-9)
        assertEquals(0.35, Palette.clampLightness(0.2, dark = false), 1e-9)
        assertEquals(0.55, Palette.clampLightness(0.95, dark = false), 1e-9)
    }

    @Test
    fun `a dark cover still yields an accent with readable text on it`() {
        val dark = intArrayOf(0xFF101010.toInt(), 0xFF1A1A1A.toInt(), 0xFF222222.toInt())
        val fallback = 0xFF6D5DFC.toInt()
        val palette = Palette.fromCover(dark, dark = true, fallback = androidx.compose.ui.graphics.Color(fallback))
        assertFalse(palette.fromCover) // no usable hue: the theme accent is used instead
        assertEquals(androidx.compose.ui.graphics.Color(fallback), palette.primary)
    }

    @Test
    fun `a saturated cover yields an accent that keeps white text above 45 to 1`() {
        val pixels = IntArray(256) { 0xFF1E90FF.toInt() }
        val palette = Palette.fromCover(
            pixels,
            dark = true,
            fallback = androidx.compose.ui.graphics.Color(0xFF6D5DFC.toInt()),
        )
        assertTrue(palette.fromCover)
        val argb = palette.primary.toArgb()
        val onPrimary = palette.onPrimary.toArgb()
        assertTrue("onPrimary ${onPrimary.toUInt().toString(16)}", Palette.contrastRatio(onPrimary, argb) >= 4.5)
        assertTrue(Palette.contrastRatio(argb, 0xFF0E111B.toInt()) >= 3.0)
    }

    @Test
    fun `the dominant bucket ignores grey and near-black noise`() {
        val grey = IntArray(400) { 0xFF808080.toInt() }
        val accent = IntArray(60) { 0xFFE01B4C.toInt() }
        val palette = Palette.fromCover(
            grey + accent,
            dark = false,
            fallback = androidx.compose.ui.graphics.Color(0xFF6D5DFC.toInt()),
        )
        assertTrue(palette.fromCover)
        val lch = Palette.srgbToOklch(palette.primary.toArgb())
        // The grey dominates the image, but only the red pixels carry enough chroma to be picked.
        assertTrue("chroma was ${lch[1]}", lch[1] > 0.05)
    }
}