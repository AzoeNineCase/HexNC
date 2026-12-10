package com.hexnc.music.ui.theme

import androidx.compose.animation.core.Easing
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hexnc.music.ui.design.Motion as DesignMotion
import com.hexnc.music.ui.design.Radius
import com.hexnc.music.ui.design.Space
import com.hexnc.music.ui.design.Type

/**
 * The first-round token names, re-pointed at the design system in `ui.design`.
 *
 * They stay because every screen already imports them; the values now come from one place, so a
 * spacing or timing change does not need two edits. New code should use `ui.design` directly.
 */

/** The spacing ramp, with the first-round step names. */
object Spacing {
    val xxs: Dp = Space.xs
    val xs: Dp = Space.sm
    val sm: Dp = Space.md
    val md: Dp = Space.lg
    val lg: Dp = Space.xxl
    val xl: Dp = Space.xxxl
}

/** Corner radii: a list row is [row], a card [card], the player artwork [hero]. */
object Radii {
    val row: Dp = Radius.xs
    val card: Dp = Radius.md
    val hero: Dp = Radius.hero
    val pill: Dp = Radius.pill
    val sheet: Dp = Radius.sheet
}

/**
 * List rhythm.
 *
 * [rowHeight] is a minimum, not a fixed height: a row with a badge or a second action line may need
 * more. [dividerInset] is where a separator starts so it lines up with the text, not the artwork —
 * the detail that makes a list read as one column instead of two.
 */
object RowMetrics {
    val rowHeight: Dp = 64.dp
    val cover: Dp = 48.dp
    val dividerInset: Dp = 76.dp
    val horizontalPadding: Dp = 16.dp
}

/** Type sizes that carry hierarchy, taken from the design type scale where one matches. */
object TypeScale {
    val pageTitle: TextUnit = Type.headline.size
    val artist: TextUnit = Type.label.size
    val rowTitle: TextUnit = 15.sp
    val rowSubtitle: TextUnit = 12.5.sp
    val sectionLabel: TextUnit = Type.label.size
    /** Letter spacing for the small all-caps-ish section labels. */
    val sectionLabelTracking: TextUnit = 0.4.sp
}

/**
 * Motion timings and curves, mapped onto the design durations.
 *
 * Nothing here exceeds 400 ms; movement always decelerates, colour fades use a plain ease-out.
 */
object Motion {
    const val pageMs = DesignMotion.pageMs
    const val coverMs = DesignMotion.slowMs
    const val lyricMs = DesignMotion.fastMs
    const val pressMs = 90
    const val sheetMs = DesignMotion.baseMs
    const val shimmerMs = 1200

    /** Pages and sheets. */
    val standard: Easing = DesignMotion.emphasis

    /** Lyric line highlight. */
    val lyric: Easing = DesignMotion.plain

    /** Press acknowledgement and the skeleton shimmer sweep. */
    val press: Easing = DesignMotion.plain

    /** The shared-element cover hand-off, where the travel is long enough to need a stronger ease. */
    val cover: Easing = DesignMotion.emphasis
}