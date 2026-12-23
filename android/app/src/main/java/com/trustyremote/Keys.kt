package com.trustyremote

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.trustyremote.protocol.Press

private const val HOLD_MS = 400L

/** What holding a key down does. */
enum class Hold {
    /** Nothing: the key works when the finger lifts. */
    No,

    /** The TV gets a real long press, so a short one can only be known when the finger lifts. */
    LongPress,

    /** The key works the moment it is touched, and repeats while it is held. */
    Repeat,
}

/** What a screen reader says and does. */
fun Modifier.spoken(label: String, onKey: (Press) -> Unit) = semantics {
    role = Role.Button
    contentDescription = label
    onClick {
        onKey(Press.Tap)
        true
    }
}

/**
 * The touch of one key. A long press or repeat is made by the TV itself, between "down" and "up", except for volume:
 * [com.trustyremote.protocol.TvConnection] decides that. "Up" is always sent, also when the finger slides away or the
 * app is left. The phone vibrates as the finger lands, unless its owner has turned touch vibration off.
 */
fun Modifier.touch(
    hold: Hold = Hold.No,
    onPressed: (Boolean) -> Unit = {},
    onKey: (Press) -> Unit,
): Modifier = composed {
    val send by rememberUpdatedState(onKey)
    val pressed by rememberUpdatedState(onPressed)
    val vibration = LocalHapticFeedback.current
    pointerInput(hold) {
        awaitEachGesture {
            awaitFirstDown()
            pressed(true)
            vibration.performHapticFeedback(HapticFeedbackType.VirtualKey)
            try {
                if (hold == Hold.Repeat) send(Press.Tap)
                var lifted = false
                var stillDown = false
                if (hold == Hold.No) {
                    lifted = waitForUpOrCancellation() != null
                } else {
                    stillDown = withTimeoutOrNull(HOLD_MS) { lifted = waitForUpOrCancellation() != null } == null
                }
                if (stillDown) {
                    send(Press.Down)
                    try {
                        waitForUpOrCancellation()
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

/** A gradient surface with a thin light line along its top edge. */
fun Modifier.surface(shape: Shape, colors: Pair<Color, Color>, edge: Color, over: Color = Color.Transparent) =
    clip(shape).drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val fill = Brush.verticalGradient(listOf(colors.first, colors.second))
        val line =
            Brush.verticalGradient(
                listOf(edge, Color.Transparent),
                endY = Sizes.edgeFade.toPx().coerceAtMost(size.height / 2),
            )
        onDrawBehind {
            drawOutline(outline, fill)
            if (over.alpha > 0) drawOutline(outline, over)
            if (edge.alpha > 0) drawOutline(outline, line, style = Stroke(Sizes.edgeLine.toPx()))
        }
    }

/** A key with a surface of its own. */
@Composable
fun Key(
    label: String,
    shape: Shape,
    colors: Pair<Color, Color>,
    modifier: Modifier = Modifier,
    hold: Hold = Hold.No,
    onKey: (Press) -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val look = LocalLook.current
    var pressed by remember { mutableStateOf(false) }
    Box(
        modifier
            .surface(shape, colors, look.topEdge, if (pressed) look.pressed else Color.Transparent)
            .spoken(label, onKey)
            .touch(hold, { pressed = it }, onKey),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/** Light that appears at once under a finger and fades when it lifts. [center] is in parts of the size. */
fun Modifier.glow(on: Boolean, color: Color, center: Offset, radius: Float) = composed {
    val strength by animateFloatAsState(if (on) 1f else 0f, if (on) snap() else tween(250), label = "glow")
    drawWithCache {
        val brush =
            Brush.radialGradient(
                listOf(color, Color.Transparent),
                center = Offset(center.x * size.width, center.y * size.height),
                radius = radius * size.maxDimension,
            )
        onDrawBehind { if (strength > 0f) drawRect(brush, alpha = strength) }
    }
}

@Composable
fun Icon(icon: ImageVector, size: Dp, color: Color, modifier: Modifier = Modifier) {
    val painter = rememberVectorPainter(icon)
    Canvas(modifier.size(size)) { with(painter) { draw(this@Canvas.size, colorFilter = ColorFilter.tint(color)) } }
}

/** A part of a gradient, for two rows of keys that share one. */
fun Pair<Color, Color>.part(from: Float, to: Float) = lerp(first, second, from) to lerp(first, second, to)
