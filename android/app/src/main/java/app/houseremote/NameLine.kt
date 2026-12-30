package app.houseremote

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.lerp

/**
 * The parts of the grey line, of the colour on it, of the lit line and of the grey line while something is playing that
 * each of their ends fades out over.
 */
private const val GREY_ENDS = .12f
private const val COLOR_ENDS = .375f
private const val LIT_ENDS = .16f
private const val SEEK_ENDS = .07f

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
 *
 * While something is playing, the line is shorter and [seek] is on it in place of the colour. That is gone before the
 * light of a held name reaches it.
 */
@Composable
fun Modifier.nameLine(
    grey: ColorProducer,
    color: TvColor,
    isConnected: Boolean,
    held: () -> Float,
    card: () -> Float,
    seek: SeekLook,
    strength: () -> Float,
): Modifier {
    val rest by
        animateColorAsState(if (isConnected) color.underName else color.underNameOff, tween(COLORS_MS), label = "line")
    val lit by
        animateColorAsState(if (isConnected) color.underHeld else color.nameOff, tween(COLORS_MS), label = "lit line")
    val glow by animateFloatAsState(if (isConnected) 1f else MUTED_LIGHT, tween(COLORS_MS), label = "glow")
    val screen = LocalLook.current.screen
    // Everything that moves or changes colour is left to the drawing, so that neither makes new gradients.
    return drawWithCache {
        val greyLine = fadingLine(GREY_ENDS)
        val colorLine = fadingLine(COLOR_ENDS, COLOR_FROM)
        val litLine = fadingLine(LIT_ENDS)
        val greySeek = fadingLine(SEEK_ENDS)
        val short = 1 - 2 * Sizes.besideSeek.toPx() / size.width
        val light =
            Brush.radialGradient(listOf(color.nameGlow, color.nameGlow.copy(alpha = 0f)), Offset.Zero, size.width / 2)
        val position = position(seek, light, screen)
        val greyTint = Tint()
        val colorTint = Tint()
        val litTint = Tint()
        onDrawBehind {
            val part = held() * (1 - card())
            val top = size.height + lerp(Sizes.toLine, CardParts.toLine, card()).toPx()
            val line = Size(size.width, Sizes.line.toPx())
            val middle = top + line.height / 2
            val narrow = seek.narrow(held(), card())
            val there = seek.there(held(), card())
            val left = strength() * seek.strength
            val inGrey = greyTint.of(grey())
            scale(lerp(1f, short, narrow), 1f) {
                drawRect(greyLine, Offset(0f, top), line, left * (1 - narrow), colorFilter = inGrey)
                if (narrow > 0f) drawRect(greySeek, Offset(0f, top), line, left * narrow, colorFilter = inGrey)
            }
            drawRect(colorLine, Offset(0f, top), line, left * (1 - there), colorFilter = colorTint.of(rest))
            if (there > 0f) position(middle, there, left)
            if (part == 0f) return@onDrawBehind

            val high = Sizes.nameLight.toPx()
            clipRect(top = top - high, bottom = top) {
                val wide = lerp(LEAST_WIDE, 1f, part)
                light(
                    light,
                    Offset(size.width / 2, top),
                    size.width / 2 * wide,
                    high * lerp(LEAST_HIGH, 1f, part),
                    NAME_LIGHT * glow * part * strength(),
                )
            }
            // The rest is there almost at once, but not in a single step.
            val alpha = (part * 5).coerceAtMost(1f) * strength()
            val lineLight = Sizes.lineLight.toPx()
            light(light, Offset(size.width / 2, middle), size.width / 2 * part, lineLight, LINE_LIGHT * glow * alpha)
            val thick = lerp(Sizes.line, Sizes.litLine, part).toPx()
            val place = Offset(0f, middle - thick / 2)
            scale(part, 1f) {
                drawRect(litLine, place, Size(size.width, thick), alpha, colorFilter = litTint.of(lit))
            }
        }
    }
}

/**
 * From [aside] on, a part of the whole width, to as far from the other end. Each of its [ends] fades out. It gets its
 * colour when it is drawn, so that another one makes no new gradient.
 */
private fun CacheDrawScope.fadingLine(ends: Float, aside: Float = 0f) =
    Brush.horizontalGradient(
        0f to Color.Transparent,
        ends to Color.Black,
        1 - ends to Color.Black,
        1f to Color.Transparent,
        startX = size.width * aside,
        endX = size.width * (1 - aside),
    )

/** An ellipse of [light], which was made for half the width, with its [middle] there. It reaches [wide] and [high]. */
fun DrawScope.light(light: Brush, middle: Offset, wide: Float, high: Float, alpha: Float) {
    val radius = size.width / 2
    withTransform({
        translate(middle.x, middle.y)
        scale(wide / radius, high / radius, Offset.Zero)
    }) {
        drawCircle(light, radius, Offset.Zero, alpha)
    }
}
