package app.houseremote

import android.view.KeyEvent
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import app.houseremote.protocol.Press
import kotlin.math.PI
import kotlin.math.sin

private const val LEAN = 7f

/** How far away the eye is, in widths of the D-pad. Compose counts in steps of 72 pixels. */
private const val EYE = 2.6f / 72

/**
 * [circle] is the colour of the circle that goes round Select while reconnecting, and nothing otherwise. [eclipse] is
 * what Select does while the TV listens.
 */
@Composable
fun Dial(
    size: Dp,
    greys: FadingGreys,
    circle: Color?,
    eclipse: Eclipse,
    modifier: Modifier = Modifier,
    onKey: (Int, Press) -> Unit,
) {
    val unit = size / DialParts.WIDTH
    // Two fingers can hold an arrow each. The D-pad leans towards the one that was touched last.
    val pressed = remember { mutableStateListOf<Alignment>() }
    val towards =
        when (pressed.lastOrNull()) {
            Alignment.TopCenter -> Offset(0f, -1f)
            Alignment.BottomCenter -> Offset(0f, 1f)
            Alignment.CenterStart -> Offset(-1f, 0f)
            Alignment.CenterEnd -> Offset(1f, 0f)
            else -> Offset.Zero
        }
    val lean by
        animateOffsetAsState(towards, tween(if (pressed.isEmpty()) 300 else 80, easing = Settle), label = "lean")

    Box(
        modifier
            .size(size)
            .graphicsLayer {
                rotationX = -lean.y * LEAN
                rotationY = lean.x * LEAN
                cameraDistance = this.size.width * EYE
            }
            .clip(CircleShape)
            .drawWithCache {
                // Made again for each frame of the fade: both of its colours change, and a tint gives only one.
                val surface = Brush.verticalGradient(greys.dial())
                onDrawBehind {
                    drawRect(surface)
                    drawGlow(eclipse)
                }
            },
    ) {
        @Composable
        fun Arrow(label: String, code: Int, @DrawableRes icon: Int, at: Alignment, shape: Shape) {
            val tall = at == Alignment.CenterStart || at == Alignment.CenterEnd
            Box(
                Modifier.align(at)
                    .then(if (tall) Modifier.size(size / 2, size) else Modifier.size(size, size / 2))
                    .clip(shape)
                    .drawBehind { if (at in pressed) drawRect(greys.pressedArrow()) }
                    .touch(Hold.Repeat, { if (it) pressed += at else pressed -= at }, onKey = { onKey(code, it) }),
            ) {
                // The four touch areas overlap as rectangles, so only the arrow itself is what a screen reader finds.
                Box(
                    Modifier.align(at).padding(unit * DialParts.ARROW_TO_EDGE).spoken(label) { onKey(code, it) },
                ) {
                    Icon(icon, unit * DialParts.ARROW, if (at in pressed) greys.pressedIcon else greys.icon)
                }
            }
        }
        Arrow(stringResource(R.string.key_up), KeyEvent.KEYCODE_DPAD_UP, R.drawable.up, Alignment.TopCenter, UpPart)
        Arrow(
            stringResource(R.string.key_down),
            KeyEvent.KEYCODE_DPAD_DOWN,
            R.drawable.down,
            Alignment.BottomCenter,
            DownPart,
        )
        Arrow(
            stringResource(R.string.key_left),
            KeyEvent.KEYCODE_DPAD_LEFT,
            R.drawable.left,
            Alignment.CenterStart,
            LeftPart,
        )
        Arrow(
            stringResource(R.string.key_right),
            KeyEvent.KEYCODE_DPAD_RIGHT,
            R.drawable.right,
            Alignment.CenterEnd,
            RightPart,
        )
        Select(unit, greys, eclipse, Modifier.align(Alignment.Center)) { onKey(KeyEvent.KEYCODE_DPAD_CENTER, it) }
        val lastCircle = lastOf(circle) // what goes round while it fades away
        AnimatedVisibility(
            circle != null,
            Modifier.align(Alignment.Center),
            enter = fadeIn(tween(300)),
            exit = fadeOut(tween(300)),
        ) {
            lastCircle?.let { LoadingCircle(unit * DialParts.SELECT_WITH_GAP, unit * DialParts.LOADING_LINE, it) }
        }
    }
}

// Each arrow owns a quarter of the D-pad, cut along the diagonals.
private val UpPart = GenericShape { s, _ ->
    moveTo(0f, 0f)
    lineTo(s.width, 0f)
    lineTo(s.width / 2, s.height)
    close()
}
private val DownPart = GenericShape { s, _ ->
    moveTo(0f, s.height)
    lineTo(s.width, s.height)
    lineTo(s.width / 2, 0f)
    close()
}
private val LeftPart = GenericShape { s, _ ->
    moveTo(0f, 0f)
    lineTo(0f, s.height)
    lineTo(s.width, s.height / 2)
    close()
}
private val RightPart = GenericShape { s, _ ->
    moveTo(s.width, 0f)
    lineTo(s.width, s.height)
    lineTo(0f, s.height / 2)
    close()
}

/** The gap round it belongs to it, so a near miss is not an arrow. */
@Composable
private fun Select(unit: Dp, greys: FadingGreys, eclipse: Eclipse, modifier: Modifier, onKey: (Press) -> Unit) {
    val look = LocalLook.current
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (pressed) PRESSED_ROUND else 1f, tween(200, easing = Bounce), label = "select")
    Box(
        modifier
            .size(unit * DialParts.SELECT_WITH_GAP)
            .clip(CircleShape)
            .background(look.screen)
            .rim(eclipse)
            .spoken(stringResource(R.string.key_select), onKey)
            .touch(Hold.LongPress, { pressed = it }, onKey = onKey),
        Alignment.Center,
    ) {
        Box(
            Modifier.size(unit * DialParts.SELECT)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(CircleShape)
                .drawBehind { drawRect(if (pressed) greys.pressedIcon() else greys.icon()) }
                .shade(eclipse, look.screen),
        )
    }
}

/** Where the front of the circle is, in turns. It slows down and speeds up without ever stopping. */
private fun turned(time: Float) = time - .65f / (2 * PI.toFloat()) * sin(2 * PI.toFloat() * time)

/** Longer the faster it goes, because its tail is where the front was a moment ago. */
@Composable
fun LoadingCircle(across: Dp, line: Dp, color: Color) {
    val time by
        rememberInfiniteTransition(label = "loading")
            .animateFloat(0f, 1f, infiniteRepeatable(tween(2_400, easing = LinearEasing)), label = "time")
    Box(
        Modifier.size(across).drawBehind {
            val front = turned(time)
            val length = front - turned(time - .3f) + 1f / 12
            val width = line.toPx()
            rotate(360 * front - 90) {
                drawArc(
                    Brush.sweepGradient(1 - length to Color.Transparent, 1f to color),
                    startAngle = 360 * (1 - length),
                    sweepAngle = 360 * length,
                    useCenter = false,
                    topLeft = Offset(width / 2, width / 2),
                    size = Size(size.width - width, size.height - width),
                    style = Stroke(width),
                )
            }
        },
    )
}
