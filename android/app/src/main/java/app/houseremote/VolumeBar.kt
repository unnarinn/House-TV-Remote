package app.houseremote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.houseremote.protocol.Volume
import app.houseremote.protocol.VolumeStep
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private const val VOLUME_SHOWN_MS = 700L

/** How long the volume bar takes to come and to go, and when the title that it covers starts to come back. */
private const val VOLUME_COMES_MS = 120
private const val VOLUME_GOES_MS = 250
private const val VOLUME_UNCOVERS_MS = 150

/** One of the phone's volume buttons went down, and [isDown] until it comes up again. */
class VolumeTouch {
    var isDown by mutableStateOf(true)
}

/** Whether the volume bar is shown: a volume button is used on a [connected] TV with a [volume] or [step] to show. */
@Composable
fun isVolumeShown(volume: Volume?, step: VolumeStep?, connected: Boolean, touch: () -> VolumeTouch?): Boolean {
    var used by remember { mutableStateOf(false) }
    val earlier = remember { touch() } // from before this TV was on screen, so not for it
    val newest = touch().takeIf { it !== earlier }
    val isDown = newest?.isDown == true
    LaunchedEffect(newest, isDown) {
        used = newest != null
        if (isDown) return@LaunchedEffect // it stays until the button is let go
        delay(VOLUME_SHOWN_MS)
        used = false
    }
    val known = volume?.takeIf { it.max > 0 }
    return used && connected && (known ?: step) != null
}

/**
 * How loud the TV is, while one of the phone's volume buttons is used. When the TV does not know, the half of the bar
 * that the last [step] went to lights up instead. The bar goes soft as it goes, from Android 12 on. It gives up its
 * height before it is gone, which tells what it covers to come back.
 */
@Composable
fun VolumeBar(volume: Volume?, step: VolumeStep?, isShown: Boolean, color: Color) {
    val look = LocalLook.current
    val known = volume?.takeIf { it.max > 0 }
    val last = lastOf(step) // what is on the bar while it fades away
    AnimatedVisibility(
        isShown,
        enter = fadeIn(tween(VOLUME_COMES_MS)),
        exit =
            fadeOut(tween(VOLUME_GOES_MS)) +
                shrinkVertically(snap(VOLUME_UNCOVERS_MS), shrinkTowards = Alignment.Top, clip = false) { 0 },
    ) {
        val blur =
            transition.animateFloat({ tween(VOLUME_GOES_MS) }, label = "blur") {
                if (it == EnterExitState.PostExit) 1f else 0f
            }
        val louder = last?.louder == true
        val spoken =
            if (known != null) stringResource(R.string.volume, known.level, known.max)
            else stringResource(if (louder) R.string.louder_spoken else R.string.quieter_spoken)
        Row(
            Modifier.graphicsLayer {
                    val radius = Sizes.volumeBlur.toPx() * blur.value
                    renderEffect = if (radius > 0) BlurEffect(radius, radius, TileMode.Decal) else null
                }
                .padding(horizontal = Sizes.volumeSide)
                .height(Sizes.volume)
                .semantics { contentDescription = spoken },
            Arrangement.spacedBy(Sizes.volumeGap),
            Alignment.CenterVertically,
        ) {
            Icon(if (volume?.muted == true) R.drawable.mute else R.drawable.volume_up, Sizes.volumeIcon, { look.quiet })
            Box(Modifier.weight(1f).height(Sizes.volumeLine).clip(CircleShape).background(look.raised)) {
                if (known != null) Level(known, color) else Half(last, louder, color)
            }
            if (known != null) Words(known.level.toString(), Type.volume, { look.quiet })
            else
                Words(
                    stringResource(if (louder) R.string.louder else R.string.quieter),
                    Type.volumeSign,
                    { look.quiet },
                )
        }
    }
}

@Composable
private fun Level(volume: Volume, color: Color) {
    val level = animateFloatAsState(volume.level.toFloat() / volume.max, tween(120), label = "level")
    Box(Modifier.fillMaxHeight().partOfWidth { level.value }.background(color, CircleShape))
}

/** Like fillMaxWidth, for a [part] that moves: what it is on is not composed again for each frame. */
private fun Modifier.partOfWidth(part: () -> Float) = layout { measurable, constraints ->
    val width = (constraints.maxWidth * part()).roundToInt().coerceIn(constraints.minWidth, constraints.maxWidth)
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(width, placeable.height) { placeable.place(0, 0) }
}

/** Lights up again at each [step]. */
@Composable
private fun BoxScope.Half(step: VolumeStep?, louder: Boolean, color: Color) {
    val light = remember { Animatable(STEP_AFTERGLOW) }
    LaunchedEffect(step) {
        light.snapTo(1f)
        light.animateTo(STEP_AFTERGLOW, tween(450))
    }
    val side = if (louder) Alignment.CenterEnd else Alignment.CenterStart
    Box(
        Modifier.align(side)
            .fillMaxHeight()
            .fillMaxWidth(.5f)
            .graphicsLayer { alpha = light.value }
            .background(color, CircleShape),
    )
}
