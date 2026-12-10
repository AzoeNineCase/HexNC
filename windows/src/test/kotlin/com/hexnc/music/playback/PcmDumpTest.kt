package com.hexnc.music.playback

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/**
 * The capture is a debugging aid, so the only thing worth testing is that the WAV it writes is one:
 * a player or Audacity must be able to open it, and the header must describe the bytes that follow.
 */
class PcmDumpTest {

    private val directory: File = Files.createTempDirectory("hexnc-pcm").toFile()

    @After
    fun tearDown() {
        PcmDump.enabled = false
        PcmDump.end()
        PcmDump.configure(null)
        directory.deleteRecursively()
    }

    @Test
    fun `writes a wav header that matches the captured bytes`() {
        PcmDump.configure(directory)
        PcmDump.enabled = true
        PcmDump.begin(sampleRate = 48_000, bitsPerSample = 24, channels = 2)
        PcmDump.write(ByteArray(100) { it.toByte() }, 100)
        PcmDump.end()

        val file = directory.listFiles().orEmpty().single()
        val bytes = file.readBytes()
        assertEquals(144, bytes.size)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
        assertEquals(136, le32(bytes, 4)) // 36 + 100 bytes of samples
        assertEquals(100, le32(bytes, 40))
        assertEquals(1, le16(bytes, 20)) // PCM
        assertEquals(2, le16(bytes, 22))
        assertEquals(48_000, le32(bytes, 24))
        assertEquals(288_000, le32(bytes, 28)) // 48 000 * 2 channels * 3 bytes
        assertEquals(6, le16(bytes, 32))
        assertEquals(24, le16(bytes, 34))
    }

    @Test
    fun `does not write anything while the switch is off`() {
        PcmDump.configure(directory)
        PcmDump.enabled = false
        PcmDump.begin(sampleRate = 44_100, bitsPerSample = 16, channels = 2)
        PcmDump.write(ByteArray(64), 64)
        PcmDump.end()
        assertTrue(directory.listFiles().isNullOrEmpty())
    }

    @Test
    fun `starts a new file per track and closes the previous one`() {
        PcmDump.configure(directory)
        PcmDump.enabled = true
        PcmDump.begin(sampleRate = 44_100, bitsPerSample = 16, channels = 2)
        PcmDump.write(ByteArray(32), 32)
        Thread.sleep(1_100L) // the file name carries a second-resolution stamp
        PcmDump.begin(sampleRate = 44_100, bitsPerSample = 16, channels = 2)
        PcmDump.write(ByteArray(16), 16)
        PcmDump.end()

        val files = directory.listFiles().orEmpty()
        assertEquals(2, files.size)
        assertEquals(setOf(60, 76), files.map { it.length().toInt() }.toSet()) // 44-byte header each
    }

    private fun le16(bytes: ByteArray, offset: Int): Int =
        ByteBuffer.wrap(bytes, offset, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF

    private fun le32(bytes: ByteArray, offset: Int): Int =
        ByteBuffer.wrap(bytes, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int
}