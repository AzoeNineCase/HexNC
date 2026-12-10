package com.hexnc.music.ui.design

import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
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

        val image = read(key) ?: return@withContext null
        val scaled = downscale(image)
        val pixels = IntArray(scaled.width * scaled.height)
        scaled.getRGB(0, 0, scaled.width, scaled.height, pixels, 0, scaled.width)

        if (cache.size >= CACHE_LIMIT) cache.clear()
        cache[key] = pixels
        pixels
    }

    private fun read(key: String): BufferedImage? = runCatching {
        when {
            !key.startsWith("http", ignoreCase = true) -> ImageIO.read(File(key))
            else -> openUrl(key)
        }
    }.getOrNull()

    private fun openUrl(url: String): BufferedImage? {
        val connection = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 4_000
            readTimeout = 6_000
            instanceFollowRedirects = true
        }
        return try {
            connection.inputStream.use { ImageIO.read(it) }
        } finally {
            connection.disconnect()
        }
    }

    private fun downscale(source: BufferedImage): BufferedImage {
        val side = minOf(source.width, source.height).coerceAtLeast(1)
        val offsetX = (source.width - side) / 2
        val offsetY = (source.height - side) / 2
        val square = source.getSubimage(offsetX, offsetY, side, side)
        val target = BufferedImage(SAMPLE_SIDE, SAMPLE_SIDE, BufferedImage.TYPE_INT_ARGB)
        val graphics = target.createGraphics()
        try {
            graphics.setRenderingHint(
                RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BILINEAR,
            )
            graphics.drawImage(square, 0, 0, SAMPLE_SIDE, SAMPLE_SIDE, null)
        } finally {
            graphics.dispose()
        }
        return target
    }
}