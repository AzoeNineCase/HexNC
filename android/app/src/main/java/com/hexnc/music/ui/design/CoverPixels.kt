package com.hexnc.music.ui.design

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads artwork down to a handful of pixels so [Palette] can pick a colour out of it.
 *
 * The player needs one accent per track, and asking for a full-size decode would cost tens of
 * milliseconds per skip. Everything is scaled to [SAMPLE_SIDE] on the way in and the resulting colour
 * list is cached by model, so skipping back and forth through a queue does no decoding at all after
 * the first visit. Any failure — missing file, offline, unreadable image — returns null and the caller
 * falls back to the theme accent, which is why nothing here throws.
 *
 * The Android twin of the desktop reader: `BitmapFactory` replaces ImageIO, but the contract is the
 * same — a 48 px centre cropped sample, a bounded cache keyed by the same model string, and a null
 * that always means "keep the theme accent".
 */
object CoverPixels {

    /** Side of the square the artwork is scaled to before sampling; 48 px is plenty for a histogram. */
    private const val SAMPLE_SIDE = 48

    /** Bounded so a long session cannot keep every cover ever seen alive. */
    private const val CACHE_LIMIT = 64

    private val cache = ConcurrentHashMap<String, IntArray>()

    /**
     * Pixels of the artwork behind [coverUrl] or [overridePath], or null when neither is readable.
     *
     * Blocking work runs on [Dispatchers.IO]; call it from a `LaunchedEffect` and keep the previous
     * colour on screen until it returns.
     */
    suspend fun load(coverUrl: String?, overridePath: String?): IntArray? = withContext(Dispatchers.IO) {
        val key = overridePath?.takeIf { it.isNotBlank() } ?: coverUrl?.takeIf { it.isNotBlank() }
            ?: return@withContext null
        cache[key]?.let { return@withContext it }

        val pixels = runCatching {
            val image = read(key) ?: return@runCatching null
            val scaled = downscale(image)
            val sampled = IntArray(scaled.width * scaled.height)
            scaled.getPixels(sampled, 0, scaled.width, 0, 0, scaled.width, scaled.height)
            // Both may be the same instance when the source is already a 48 px square.
            if (scaled !== image) scaled.recycle()
            image.recycle()
            sampled
        }.getOrNull() ?: return@withContext null

        if (cache.size >= CACHE_LIMIT) cache.clear()
        cache[key] = pixels
        pixels
    }

    private fun read(key: String): Bitmap? = runCatching {
        when {
            !key.startsWith("http", ignoreCase = true) -> BitmapFactory.decodeFile(key)
            else -> openUrl(key)
        }
    }.getOrNull()

    private fun openUrl(url: String): Bitmap? {
        val connection = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 4_000
            readTimeout = 6_000
            instanceFollowRedirects = true
        }
        return try {
            connection.inputStream.use { BitmapFactory.decodeStream(it) }
        } finally {
            connection.disconnect()
        }
    }

    /** Centre-crops to a square, then scales it down; the crop keeps the cover's focal middle. */
    private fun downscale(source: Bitmap): Bitmap {
        val side = minOf(source.width, source.height).coerceAtLeast(1)
        val offsetX = (source.width - side) / 2
        val offsetY = (source.height - side) / 2
        val square = Bitmap.createBitmap(source, offsetX, offsetY, side, side)
        val scaled = Bitmap.createScaledBitmap(square, SAMPLE_SIDE, SAMPLE_SIDE, true)
        if (square !== source && square !== scaled) square.recycle()
        return scaled
    }
}