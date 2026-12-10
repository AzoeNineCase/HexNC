package com.hexnc.music.playback

import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Optional recorder of the PCM actually handed to the audio device.
 *
 * This exists to debug "why does this file sound wrong" without guessing: the WAV it writes is after
 * every conversion the player applies (decoding, the DSD low-pass, resampling and dithering), so a
 * spectrum view shows exactly what reached the speakers. It is off unless the hidden developer switch
 * in Settings is on, and it never throws into the playback path — a full disk must not stop the music.
 */
internal object PcmDump {

    /** Toggled from the developer section of Settings; read on every track start. */
    @Volatile
    var enabled: Boolean = false

    private var directory: File? = null
    private var file: RandomAccessFile? = null
    private var dataBytes: Long = 0L

    /** Points the recorder at the folder to write into; null disables recording entirely. */
    fun configure(dir: File?) {
        directory = dir
    }

    /**
     * Starts a new capture for one track.
     *
     * Called once per track with the format the device really accepted, so a 16-bit fallback is
     * visible in the file name instead of being invisible as it was when playback sounded flat.
     */
    @Synchronized
    fun begin(sampleRate: Int, bitsPerSample: Int, channels: Int) {
        close()
        if (!enabled) return
        val dir = directory ?: return
        if (!dir.exists() && !dir.mkdirs()) return
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val name = "pcm-$stamp-${sampleRate}hz-${bitsPerSample}b-${channels}ch.wav"
        val handle = runCatching { RandomAccessFile(File(dir, name), "rw") }.getOrNull() ?: return
        runCatching {
            handle.setLength(0L)
            handle.write(header(sampleRate, bitsPerSample, channels, dataBytes = 0L))
        }.onFailure {
            runCatching { handle.close() }
            return
        }
        file = handle
        dataBytes = 0L
    }

    /** Appends one block of device bytes; a no-op when no capture is running. */
    @Synchronized
    fun write(buffer: ByteArray, length: Int) {
        val handle = file ?: return
        if (length <= 0) return
        runCatching { handle.write(buffer, 0, length) }.onSuccess { dataBytes += length }
    }

    /** Patches the RIFF sizes and closes the capture. */
    @Synchronized
    fun end() {
        close()
    }

    private fun close() {
        val handle = file ?: return
        file = null
        runCatching {
            handle.seek(4L)
            handle.write(le32(36L + dataBytes))
            handle.seek(40L)
            handle.write(le32(dataBytes))
        }
        runCatching { handle.close() }
        dataBytes = 0L
    }

    /** A 44-byte canonical PCM WAV header; the two length fields are patched when the capture ends. */
    private fun header(sampleRate: Int, bitsPerSample: Int, channels: Int, dataBytes: Long): ByteArray {
        val blockAlign = (channels * bitsPerSample / 8).coerceAtLeast(1)
        val byteRate = sampleRate * blockAlign
        val out = ByteArray(44)
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        le32(36L + dataBytes).copyInto(out, 4)
        "WAVE".toByteArray(Charsets.US_ASCII).copyInto(out, 8)
        "fmt ".toByteArray(Charsets.US_ASCII).copyInto(out, 12)
        le32(16L).copyInto(out, 16)
        le16(1).copyInto(out, 20) // PCM
        le16(channels).copyInto(out, 22)
        le32(sampleRate.toLong()).copyInto(out, 24)
        le32(byteRate.toLong()).copyInto(out, 28)
        le16(blockAlign).copyInto(out, 32)
        le16(bitsPerSample).copyInto(out, 34)
        "data".toByteArray(Charsets.US_ASCII).copyInto(out, 36)
        le32(dataBytes).copyInto(out, 40)
        return out
    }

    private fun le16(value: Int): ByteArray =
        byteArrayOf((value and 0xFF).toByte(), ((value ushr 8) and 0xFF).toByte())

    private fun le32(value: Long): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 24) and 0xFF).toByte(),
    )
}