package com.hexnc.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.hexnc.music.ui.design.Radius
import kotlinx.coroutines.isActive

/** How the artwork on the player is drawn. Long-pressing the artwork cycles through these. */
enum class DiscMode {
    /** Vinyl that turns while music plays. */
    Spinning,

    /** The same vinyl, stopped: useful when the user wants the look without the motion. */
    Static,

    /** The plain square cover. */
    Square,
    ;

    fun next(): DiscMode = when (this) {
        Spinning -> Static
        Static -> Square
        Square -> Spinning
    }
}

/**
 * True when the platform asks for reduced motion; the disc then never spins, whatever the mode says.
 *
 * Defaults to false; the shell provides the real value so desktop and Android share the component.
 */
val LocalReduceMotion = staticCompositionLocalOf { false }

/**
 * Degrees the disc has turned after [elapsedMs] of playback.
 *
 * A disc turning once per [secondsPerTurn] passes through 0, 90, 180 and 270 degrees on the way, and
 * the value wraps at 360 so [graphicsLayer] never accumulates floating point drift over an hour.
 */
fun discAngle(elapsedMs: Long, secondsPerTurn: Float): Float {
    if (secondsPerTurn <= 0f) return 0f
    val perTurnMs = (secondsPerTurn * 1_000f).toLong().coerceAtLeast(1L)
    val clamped = elapsedMs.coerceAtLeast(0L)
    return ((clamped % perTurnMs).toFloat() / perTurnMs.toFloat()) * 360f
}

/**
 * Cover artwork as a record: the art fills nearly the whole face and a thin band of vinyl shows at
 * the rim.
 *
 * Rotation is driven by [withFrameNanos] and read inside [graphicsLayer], so a turn costs one draw
 * invalidation per frame and never recomposes the player. Pausing keeps the current angle, which is
 * what a real record does when you lift the needle.
 */
@Composable
fun SpinningDisc(
    coverUrl: String?,
    coverOverridePath: String?,
    size: Dp,
    rotating: Boolean,
    modifier: Modifier = Modifier,
    secondsPerTurn: Float = 12f,
    mode: DiscMode = DiscMode.Spinning,
    onModeChange: ((DiscMode) -> Unit)? = null,
) {
    if (mode == DiscMode.Square) {
        CoverArt(
            coverUrl = coverUrl,
            overridePath = coverOverridePath,
            modifier = modifier,
            size = size,
            corner = Radius.md,
        )
        return
    }

    val reduceMotion = LocalReduceMotion.current
    var angle by remember { mutableFloatStateOf(0f) }
    // Elapsed time survives a pause: lifting the needle and dropping it again does not rewind.
    val elapsed = remember { mutableLongStateOf(0L) }
    val lastFrame = remember { mutableLongStateOf(0L) }

    LaunchedEffect(rotating, mode, reduceMotion) {
        if (!rotating || mode != DiscMode.Spinning || reduceMotion) {
            lastFrame.longValue = 0L
            return@LaunchedEffect
        }
        while (isActive) {
            withFrameNanos { now ->
                val previous = lastFrame.longValue
                if (previous != 0L) {
                    elapsed.longValue += (now - previous) / 1_000_000L
                }
                lastFrame.longValue = now
                angle = discAngle(elapsed.longValue, secondsPerTurn)
            }
        }
    }

    val gesture = if (onModeChange == null) {
        Modifier
    } else {
        Modifier.pointerInput(mode) {
            detectTapGestures(onLongPress = { onModeChange(mode.next()) })
        }
    }

    Box(
        modifier = modifier
            .size(size)
            .then(gesture),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        listOf(
                            discHighlight,
                            discBody,
                        ),
                    ),
                )
                .graphicsLayer { rotationZ = angle },
        ) {
            // The art reaches almost to the rim, so the grooves may only live in that thin band.
            VinylGrooves(Modifier.fillMaxSize())
            CoverArt(
                coverUrl = coverUrl,
                overridePath = coverOverridePath,
                modifier = Modifier.align(Alignment.Center),
                size = size * COVER_RATIO,
                shape = true,
            )
            // A hairline where the art meets the vinyl: without it a bright cover looks pasted on.
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                drawCircle(
                    color = Color.White.copy(alpha = 0.12f),
                    radius = this.size.minDimension / 2f * COVER_RATIO,
                    center = Offset(this.size.width / 2f, this.size.height / 2f),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(midHole)
                    .clip(CircleShape)
                    .background(discHole),
            )
        }
    }
}

/** Two faint rings in the narrow band between the artwork and the rim. */
@Composable
private fun VinylGrooves(modifier: Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
        val radius = this.size.minDimension / 2f
        val widths = listOf(0.915f, 0.962f)
        for ((index, factor) in widths.withIndex()) {
            drawCircle(
                color = Color.White.copy(alpha = 0.07f + index * 0.02f),
                radius = radius * factor,
                center = Offset(this.size.width / 2f, this.size.height / 2f),
                style = Stroke(width = 1.dp.toPx()),
            )
        }
    }
}

/**
 * The artwork runs almost out to the rim, so only a thin edge of vinyl stays visible — the look of a
 * record whose label has grown to cover the whole face.
 */
private const val COVER_RATIO = 0.88f

private val discBody = Color(0xFF121316)
private val discHighlight = Color(0xFF2A2D34)
private val discHole = Color(0xFF0B0D10)

private val midHole = 10.dp