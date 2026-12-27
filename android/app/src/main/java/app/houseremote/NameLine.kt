package app.houseremote

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.lerp

/** The parts of the grey line, of the colour on it and of the lit line that each of their ends fades out over. */
private const val GREY_ENDS = .12f
private const val COLOR_ENDS = .375f
private const val LIT_ENDS = .16f

/** How far from the ends of the grey line the colour on it begins, as a part of the line. */
private const val COLOR_FROM = .18f

/** How strong the light round the lit line is, and the one behind the name. */
private const val LINE_LIGHT = .06f
private const val NAME_LIGHT = .105f

/** What is left of both lights for a TV that is not connected. */
private const val MUTED_LIGHT = .4f

/** How wide and how high the light behind the name is when it begins to rise. */
private const val LEAST_WIDE = .3f
private const val LEAST_HIGH = .25f

/**
 * The line under the top row: [grey], with its TV's [color] under the name. While the name is [held], from 0 to 1, the
 * line lights up from the middle outwards and light rises from it behind the name. Both are gone again on a [card],
 * where the line is a little further down because the name is bigger. [strength] is how much there is of it all.
 */
@Composable
fun Modifier.nameLine(
    grey: Color,
    color: TvColor,
    isConnected: Boolean,
    held: () -> Float,
    card: () -> Float,
    strength: () -> Float,
): Modifier {
    val rest by
        animateColorAsState(if (isConnected) color.underName else color.underNameOff, tween(300), label = "line")
    val lit by animateColorAsState(if (isConnected) color.plain else color.muted, tween(300), label = "lit line")
    val glow = if (isConnected) 1f else MUTED_LIGHT
    return drawBehind {
        val part = held() * (1 - card())
        val top = size.height + lerp(Sizes.toLine, CardParts.toLine, card()).toPx()
        val line = Rect(0f, top, size.width, top + Sizes.line.toPx())
        fadingLine(line, grey, GREY_ENDS, strength())
        val aside = line.width * COLOR_FROM
        fadingLine(Rect(aside, line.top, line.right - aside, line.bottom), rest, COLOR_ENDS, strength())
        if (part == 0f) return@drawBehind

        val middle = line.center
        val high = Sizes.nameLight.toPx()
        clipRect(top = top - high, bottom = top) {
            val radius = Size(middle.x * lerp(LEAST_WIDE, 1f, part), high * lerp(LEAST_HIGH, 1f, part))
            light(color.glow, Offset(middle.x, top), radius, NAME_LIGHT * glow * part * strength())
        }
        // The rest is there almost at once, but not in a single step.
        val alpha = (part * 5).coerceAtMost(1f) * strength()
        light(color.glow, middle, Size(middle.x * part, Sizes.lineLight.toPx()), LINE_LIGHT * glow * alpha)
        val halfHigh = lerp(Sizes.line, Sizes.litLine, part).toPx() / 2
        val bright = Rect(middle.x * (1 - part), middle.y - halfHigh, middle.x * (1 + part), middle.y + halfHigh)
        fadingLine(bright, lit, LIT_ENDS, alpha)
    }
}

private fun DrawScope.fadingLine(place: Rect, color: Color, ends: Float, alpha: Float) {
    val none = color.copy(alpha = 0f)
    val fading =
        Brush.horizontalGradient(
            0f to none,
            ends to color,
            1 - ends to color,
            1f to none,
            startX = place.left,
            endX = place.right,
        )
    drawRect(fading, place.topLeft, place.size, alpha)
}

/** An ellipse of light, strongest in its [middle]. */
private fun DrawScope.light(color: Color, middle: Offset, radius: Size, alpha: Float) {
    val fading = Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), middle, radius.width)
    scale(1f, radius.height / radius.width, middle) { drawCircle(fading, radius.width, middle, alpha) }
}
