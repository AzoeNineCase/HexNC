package com.hexnc.music.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscModeTest {

    @Test
    fun `one turn takes the full period`() {
        assertEquals(0f, discAngle(0L, 12f), 0.001f)
        assertEquals(180f, discAngle(6_000L, 12f), 0.001f)
        assertEquals(270f, discAngle(9_000L, 12f), 0.001f)
        assertEquals(0f, discAngle(12_000L, 12f), 0.001f)
    }

    @Test
    fun `angle wraps instead of growing without bound`() {
        val afterManyTurns = discAngle(12_000L * 1_000L + 4_000L, 12f)
        assertTrue(afterManyTurns in 0f..<360f)
        assertEquals(discAngle(4_000L, 12f), afterManyTurns, 0.001f)
    }

    @Test
    fun `a slower disc turns more slowly`() {
        val fast = discAngle(3_000L, 6f)
        val slow = discAngle(3_000L, 24f)
        assertTrue("expected $fast > $slow", fast > slow)
        assertEquals(180f, fast, 0.001f)
        assertEquals(45f, slow, 0.001f)
    }

    @Test
    fun `nonsense inputs are clamped rather than thrown`() {
        assertEquals(0f, discAngle(5_000L, 0f), 0.001f)
        assertEquals(0f, discAngle(5_000L, -12f), 0.001f)
        assertEquals(0f, discAngle(-5_000L, 12f), 0.001f)
    }

    @Test
    fun `long press cycles spinning, static, square and back`() {
        assertEquals(DiscMode.Static, DiscMode.Spinning.next())
        assertEquals(DiscMode.Square, DiscMode.Static.next())
        assertEquals(DiscMode.Spinning, DiscMode.Square.next())
    }
}