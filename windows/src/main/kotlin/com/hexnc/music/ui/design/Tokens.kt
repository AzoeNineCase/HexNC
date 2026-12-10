package com.hexnc.music.ui.design

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The design system the second-round GUI work is specified against.
 *
 * Screens are not supposed to invent numbers: spacing comes from [Space], corners from [Radius],
 * type from [Type], timings from [Motion] and opacity from [Alpha]. The old `ui.theme` tokens are
 * kept as thin aliases of these so existing call sites did not have to change in one commit.
 */

/** The 2 dp spacing ramp. Every gap and padding is one of these steps. */
object Space {
    val xxs: Dp = 2.dp
    val xs: Dp = 4.dp
    val sm: Dp = 8.dp
    val md: Dp = 12.dp
    val lg: Dp = 16.dp
    val xl: Dp = 20.dp
    val xxl: Dp = 24.dp
    val xxxl: Dp = 32.dp
    val huge: Dp = 40.dp
    val giant: Dp = 56.dp
}

/** Corner radii: a list cover is [xs], a card [md], a hero image [hero], a sheet [sheet]. */
object Radius {
    val xs: Dp = 8.dp
    val sm: Dp = 12.dp
    val md: Dp = 16.dp
    val lg: Dp = 24.dp
    val hero: Dp = 28.dp
    val sheet: Dp = 28.dp
    val pill: Dp = 999.dp
}

/**
 * Elevation without shadows: a translucent white wash, weakest at [level1].
 *
 * The app's surfaces are dark, so a white overlay reads as "raised" the way a shadow would, and it
 * costs nothing to draw. Light surfaces use [Alpha.hairline] borders instead, because a white wash on
 * white is invisible.
 */
object Elevation {
    val level0: Color = Color.Transparent
    val level1: Color = Color.White.copy(alpha = 0.04f)
    val level2: Color = Color.White.copy(alpha = 0.07f)
    val level3: Color = Color.White.copy(alpha = 0.10f)
}

/** Type scale: size, line height and weight travel together so a style cannot be half-applied. */
object Type {
    val display = TextStyleSpec(40.sp, 48.sp, FontWeight.SemiBold)
    val title = TextStyleSpec(28.sp, 36.sp, FontWeight.SemiBold)
    val headline = TextStyleSpec(22.sp, 30.sp, FontWeight.SemiBold)
    val body = TextStyleSpec(16.sp, 24.sp, FontWeight.Normal)
    val label = TextStyleSpec(13.sp, 18.sp, FontWeight.Medium)
    val caption = TextStyleSpec(11.sp, 16.sp, FontWeight.Normal)
}

/** Size, line height and weight of one step in [Type]. */
data class TextStyleSpec(
    val size: androidx.compose.ui.unit.TextUnit,
    val lineHeight: androidx.compose.ui.unit.TextUnit,
    val weight: FontWeight,
)

/** Opacity steps. Anything dimmer than [disabled] is decoration, not text. */
object Alpha {
    const val primary = 1.0f
    const val secondary = 0.68f
    const val disabled = 0.38f
    const val hairline = 0.08f
}

/**
 * Motion: four durations and the one curve that carries emphasis.
 *
 * [emphasis] is the plan's `CubicBezier(0.2, 0, 0, 1)`: it leaves fast and settles long, which is what
 * makes a page transition feel responsive instead of floaty.
 */
object Motion {
    const val fastMs = 120
    const val baseMs = 220
    const val slowMs = 320
    const val pageMs = 400

    /** Page transitions, shared elements and colour changes that follow a track switch. */
    val emphasis: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** Press acknowledgement and colour fades: no travel, so a plain ease-out is enough. */
    val plain: Easing = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)
}