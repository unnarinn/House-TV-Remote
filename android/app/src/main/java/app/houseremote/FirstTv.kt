package app.houseremote

import android.animation.ValueAnimator
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.DrawResult
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.lerp

/**
 * What makes the selector look like a TV that is on, before the first one is added: a foot, the light of the screen and
 * a thin light that goes round it. [first] is how much of it there is, from 0 to 1. [button] is the selector itself.
 */
@Composable
fun FirstTv(color: TvColor, first: () -> Float, modifier: Modifier, button: @Composable () -> Unit) =
    Box(modifier, propagateMinConstraints = true) {
        if (first() > 0f) Lit(color, first)
        button()
        if (first() > 0f && ValueAnimator.areAnimatorsEnabled())
            RoundLight(
                RoundedCornerShape(firstTvCorner(first())),
                color.plain,
                Modifier.matchParentSize().graphicsLayer { alpha = first() },
                Sizes.line,
                FirstTvParts.lightDot,
            )
    }

/** From fully round, at the height of the selector, to the corners of a TV. */
fun firstTvCorner(first: Float) = lerp(Sizes.top / 2, FirstTvParts.corner, first)

/** The foot, and the light on the screen and under it. The one under it slowly gets stronger and weaker. */
@Composable
private fun BoxScope.Lit(color: TvColor, first: () -> Float) {
    val floor = if (ValueAnimator.areAnimatorsEnabled()) breathing() else null
    val shape = RoundedCornerShape(firstTvCorner(first()))
    Spacer(
        Modifier.matchParentSize().drawWithCache {
            val edge = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
            litTv(edge, color, first) { floor?.value ?: 1f }
        },
    )
}

@Composable
private fun breathing() =
    rememberInfiniteTransition(label = "floor")
        .animateFloat(
            FirstTvParts.LEAST_FLOOR,
            1f,
            infiniteRepeatable(tween(4_500, easing = EaseInOut), RepeatMode.Reverse),
            label = "strength",
        )

private fun CacheDrawScope.litTv(edge: Path, color: TvColor, first: () -> Float, floor: () -> Float): DrawResult {
    val middle = Offset(size.width / 2, size.height * FirstTvParts.LIT_MIDDLE)
    val lit = Size(size.width * FirstTvParts.LIT_WIDTH, size.height * FirstTvParts.LIT_HEIGHT)
    fun glow(strength: Float) = color.glow.copy(alpha = strength)
    val onScreen = Brush.radialGradient(listOf(glow(FirstTvParts.LIT), glow(FirstTvParts.LIT_EDGE)), middle, lit.width)

    val foot = Size(FirstTvParts.footWidth.toPx(), FirstTvParts.foot.toPx())
    val footAt = Offset((size.width - foot.width) / 2, size.height + FirstTvParts.toFoot.toPx())

    val wide = FirstTvParts.floorWidth.toPx() / 2
    val high = FirstTvParts.floorHeight.toPx() / 2
    val under = Offset(size.width / 2, size.height + FirstTvParts.toFloor.toPx())
    val onFloor = Brush.radialGradient(listOf(glow(FirstTvParts.FLOOR), glow(0f)), under, wide)
    val room = Rect(under.x - wide, size.height, under.x + wide, under.y + high)
    // Without it, the light would begin with a hard edge right under the TV.
    val fromNothing = Brush.verticalGradient(listOf(Color.Transparent, Color.Black), size.height, under.y)
    val layer = Paint()

    return onDrawBehind {
        clipPath(edge) {
            scale(1f, lit.height / lit.width, middle) { drawCircle(onScreen, size.width, middle, alpha = first()) }
        }
        drawIntoCanvas { canvas ->
            canvas.saveLayer(room, layer)
            scale(1f, high / wide, under) { drawCircle(onFloor, wide, under, alpha = first() * floor()) }
            drawRect(fromNothing, room.topLeft, room.size, blendMode = BlendMode.DstIn)
            canvas.restore()
        }
        drawRoundRect(color.line, footAt, foot, CornerRadius(foot.height / 2), alpha = first())
    }
}
