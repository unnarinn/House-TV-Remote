package app.houseremote

import android.animation.ValueAnimator
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.min
import androidx.compose.ui.util.lerp
import app.houseremote.protocol.Press
import kotlin.math.max

private const val HOLD_MS = 400L
private const val HOLD_TO_OPEN_MS = 500

/** How much of the spreading colour is solid before it fades out at its edge. */
private const val SOLID = .7f

private const val PRESSED_CONTENT = .9f

/** For what a key does not have, such as a line. */
val NoColor = ColorProducer { Color.Transparent }

/** Whether keys can be touched. On a card they cannot, so that a touch picks the card. */
val LocalTouch = compositionLocalOf { true }

/** The size of a round button while it is pressed. */
const val PRESSED_ROUND = .93f

/** What holding a key down does. */
enum class Hold {
    /** Nothing: the key works when the finger lifts. */
    No,

    /** The TV gets a real long press, so a short one can only be known when the finger lifts. */
    LongPress,

    /** The key works the moment it is touched, and repeats while it is held. */
    Repeat,

    /** Something else happens while the finger is still down, and a colour shows it coming. */
    Open,
}

/** What a screen reader says and does, instead of reading what is drawn on the key. */
fun Modifier.spoken(label: String, onKey: (Press) -> Unit) = clearAndSetSemantics {
    role = Role.Button
    contentDescription = label
    onClick {
        onKey(Press.Tap)
        true
    }
}

private fun Modifier.spokenHold(onHold: () -> Unit) = semantics {
    onLongClick {
        onHold()
        true
    }
}

/**
 * The touch of one key. A long press or repeat is made by the TV itself, between "down" and "up", except for volume:
 * [app.houseremote.protocol.TvConnection] decides that. "Up" is always sent, also when the finger slides away or the
 * app is left. A key for a TV belongs in `key(tv)`: when another TV comes, the touch ends, with "up" for the TV that it
 * began on. The phone vibrates as the finger lands, unless its owner has turned touch vibration off. [onFinger] is told
 * how far from the left it landed.
 *
 * What makes the whole remote smaller while it is held [movesAway] from the finger, which may then be as far outside it
 * as it is high.
 */
@Composable
fun Modifier.touch(
    hold: Hold = Hold.No,
    onPressed: (Boolean) -> Unit = {},
    onFinger: (Float) -> Unit = {},
    movesAway: Boolean = false,
    onKey: (Press) -> Unit,
): Modifier {
    if (!LocalTouch.current) return this
    val send by rememberUpdatedState(onKey)
    val pressed by rememberUpdatedState(onPressed)
    val landed by rememberUpdatedState(onFinger)
    val vibration = LocalHapticFeedback.current
    return pointerInput(hold, movesAway) {
        val slack = if (movesAway) size.height.toFloat() else Sizes.slack.toPx()
        awaitEachGesture {
            landed(awaitFirstDown().position.x)
            pressed(true)
            vibration.performHapticFeedback(HapticFeedbackType.VirtualKey)
            try {
                if (hold == Hold.Repeat) send(Press.Tap)
                var lifted = false
                var stillDown = false
                if (hold == Hold.No) {
                    lifted = waitForLift(slack)
                } else {
                    val ms = if (hold == Hold.Open) HOLD_TO_OPEN_MS.toLong() else HOLD_MS
                    stillDown = withTimeoutOrNull(ms) { lifted = waitForLift(slack) } == null
                }
                if (stillDown) {
                    if (hold == Hold.Open) vibration.performHapticFeedback(HapticFeedbackType.LongPress)
                    send(Press.Down)
                    try {
                        waitForLift(slack)
                    } finally {
                        send(Press.Up)
                    }
                } else if (lifted && hold != Hold.Repeat) {
                    send(Press.Tap)
                }
            } finally {
                pressed(false)
            }
        }
    }
}

/**
 * False when the finger goes further than [slack] outside, or when something else takes the touch, as scrolling does.
 */
private suspend fun AwaitPointerEventScope.waitForLift(slack: Float): Boolean {
    while (true) {
        val touches = awaitPointerEvent().changes
        if (touches.all { it.changedToUp() }) return true
        if (touches.any { it.isConsumed || it.isOutOfBounds(size, Size(slack, slack)) }) return false
        // Whatever this is on has seen the touch only by now.
        if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) return false
    }
}

/** A touch that nothing on this takes ends here. It reaches neither what lies behind this nor what this is on. */
fun Modifier.stopsTouches() = pointerInput(Unit) { detectTapGestures {} }

/** How much of the time has passed that opens something, from 0 to 1. Without animations it stays 0. */
@Composable
fun heldPart(isHeld: Boolean): State<Float> {
    val rises = isHeld && ValueAnimator.areAnimatorsEnabled()
    return animateFloatAsState(
        if (rises) 1f else 0f,
        if (rises) tween(HOLD_TO_OPEN_MS, easing = Spread) else tween(300),
        label = "held",
    )
}

/** Corners between [rest] and [pressed], and never rounder than the button's ends can be. */
private class KeyShape(private val rest: Dp, private val pressed: Dp, private val press: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        with(density) {
            val roundest = size.minDimension / 2
            val corner = lerp(rest.toPx().coerceAtMost(roundest), pressed.toPx().coerceAtMost(roundest), press)
            Outline.Rounded(RoundRect(size.toRect(), CornerRadius(corner.coerceIn(0f, roundest))))
        }
}

/**
 * A button. Pressed, its corners tighten and what is in it shrinks a little. A [round] one stays round and shrinks as a
 * whole. One that shows no surface has [pressedColor] without its alpha as [color]: [Color.Transparent] is black, which
 * would show while the press fades. [line] is the colour of a thin line inside its edge, and [light] that of a soft
 * light in the middle, which goes out while it is pressed. These four are read while drawing. [held] is the colour that
 * spreads from the finger while a key with [Hold.Open] is held; without it nothing spreads. [movesAway] is as for
 * [touch]. [over] draws on top of the button, also outside its edge, and is told the shape it has at that moment.
 *
 * [corner] is how round all four corners are. A key of another shape is clipped to that shape in the [modifier], with a
 * [corner] of 0.
 */
@Composable
fun Key(
    label: String,
    modifier: Modifier = Modifier,
    color: ColorProducer,
    pressedColor: ColorProducer = LocalLook.current.let { look -> ColorProducer { look.pressed } },
    corner: Dp = Dp.Infinity,
    pressedCorner: Dp = min(corner, Sizes.pressedCorner),
    round: Boolean = false,
    line: ColorProducer = NoColor,
    light: ColorProducer = NoColor,
    hold: Hold = Hold.No,
    held: Color = Color.Transparent,
    movesAway: Boolean = false,
    over: (DrawScope.(RoundRect) -> Unit)? = null,
    onPressed: (Boolean) -> Unit = {},
    onKey: (Press) -> Unit,
    /** Is told whether the button is pressed. */
    content: @Composable BoxScope.(Boolean) -> Unit,
) {
    var pressed by remember { mutableStateOf(false) }
    val press = animateFloatAsState(if (pressed) 1f else 0f, tween(160, easing = Bounce), label = "press")
    val tone = animateFloatAsState(if (pressed) 1f else 0f, if (pressed) snap() else tween(250), label = "tone")
    val spreads = pressed && hold == Hold.Open && held.alpha > 0f
    val spread = heldPart(spreads)
    var finger by remember { mutableFloatStateOf(0f) }
    val shapeNow = { KeyShape(corner, if (round) corner else pressedCorner, press.value) }
    Box(
        modifier
            .then(
                if (over == null) Modifier
                else
                    Modifier.drawWithContent {
                        drawContent()
                        over(shapeNow().createOutline(size, layoutDirection, this).roundRect)
                    },
            )
            .graphicsLayer {
                shape = shapeNow()
                clip = true
                scaleX = if (round) lerp(1f, PRESSED_ROUND, press.value) else 1f
                scaleY = scaleX
            }
            .drawWithCache {
                // It gets its colour when it is drawn, so that another one makes no new gradient.
                val glow = Brush.radialGradient(listOf(Color.Black, Color.Transparent))
                val tint = Tint()
                val wide = size.width
                val fading =
                    Brush.radialGradient(
                        SOLID to held,
                        1f to held.copy(alpha = 0f),
                        center = Offset.Zero,
                        radius = wide,
                    )
                // Half of the line is outside and cut off.
                val edge = Stroke(2 * Sizes.line.toPx())
                onDrawBehind {
                    drawRect(lerp(color(), pressedColor(), tone.value))
                    val middle = light()
                    if (middle.alpha > 0f) drawCircle(glow, alpha = 1 - tone.value, colorFilter = tint.of(middle))
                    if (spread.value > 0f) {
                        val radius = max(finger, wide - finger) / SOLID * spread.value
                        withTransform({
                            translate(finger, size.height / 2)
                            scale(radius / wide, radius / wide, Offset.Zero)
                        }) {
                            drawCircle(fading, wide, Offset.Zero, alpha = if (spreads) 1f else spread.value)
                        }
                    }
                    drawOutline(shapeNow().createOutline(size, layoutDirection, this), line(), style = edge)
                }
            }
            .then(if (hold == Hold.Open) Modifier.spokenHold { onKey(Press.Down) } else Modifier)
            .spoken(label, onKey)
            .touch(
                hold,
                onPressed = {
                    pressed = it
                    onPressed(it)
                },
                onFinger = { finger = it },
                movesAway = movesAway,
                onKey = onKey,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.graphicsLayer {
                scaleX = if (round) 1f else lerp(1f, PRESSED_CONTENT, press.value)
                scaleY = scaleX
            },
            contentAlignment = Alignment.Center,
        ) {
            content(pressed)
        }
    }
}

private class Last<T>(var value: T)

/** What there is [now], or was before that became null: it is still on the screen while it goes away. */
@Composable
fun <T : Any> lastOf(now: T?): T? {
    val last = remember { Last(now) } // no state, because only the caller reads it, which is being composed already
    if (now != null) last.value = now
    return last.value
}

/** Fills [size] with the drawing in the file of an [icon], which is square. The [color] is read while drawing. */
@Composable
fun Icon(@DrawableRes icon: Int, size: Dp, color: ColorProducer, modifier: Modifier = Modifier) {
    val drawing = painterResource(icon)
    val tint = remember { Tint() }
    Box(
        modifier.size(size).drawBehind {
            with(drawing) { draw(this@drawBehind.size, colorFilter = tint.of(color())) }
        },
    )
}

/** The [color] is read while drawing. */
@Composable
fun Words(
    text: String,
    style: TextStyle,
    color: ColorProducer,
    modifier: Modifier = Modifier,
    least: TextUnit = style.fontSize,
    lines: Int = 1,
) =
    BasicText(
        text,
        modifier,
        style,
        maxLines = lines,
        overflow = TextOverflow.Ellipsis,
        color = color,
        autoSize = if (least < style.fontSize) Shrinking(style.fontSize, least) else null,
    )

/**
 * The biggest size from [most] down to [least] that fits. The library's search lays a text out several times, also one
 * that fits at [most], as nearly all do.
 */
private data class Shrinking(private val most: TextUnit, private val least: TextUnit) : TextAutoSize {
    private val search = TextAutoSize.StepBased(least, most)

    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit =
        if (performLayout(constraints, text, most).hasVisualOverflow) with(search) { getFontSize(constraints, text) }
        else most
}
