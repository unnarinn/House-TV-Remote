package app.houseremote

import android.animation.ValueAnimator
import androidx.compose.animation.core.EaseOutCubic
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.util.lerp
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/** How fast the light follows a voice that gets louder and one that gets quieter, in seconds. */
private const val RISE = .05f
private const val FALL = .18f

/** How strong the light is when animations are off. */
private const val STILL = .35f

/** How much of the light is left on a TV that is off. */
private const val MUTED = .35f

/** How strong the light behind Select is in silence, and with a loud voice. */
private const val QUIET_GLOW = .19f
private const val LOUD_GLOW = .5f

/** How far the middle of each light is from that of Select, in the units of [DialParts]. */
private const val QUIET_AWAY = 5f
private const val LOUD_AWAY = 14f

/**
 * Where a light begins to fade, which is under Select, how far it reaches in silence, and how much further with a loud
 * voice. All three are in the units of [DialParts].
 */
private const val FADES_FROM = DialParts.SELECT_WITH_GAP / 2f - 16
private const val QUIET_REACH = 90f
private const val REACH_MORE = 74f

/** One of the lights behind Select. It goes round by [speed], from [start], and reaches out by its share [reach]. */
private class Lamp(val speed: Float, val start: Float, val reach: Float)

private val Lamps = listOf(Lamp(.9f, 0f, 1f), Lamp(-.6f, 2.4f, .8f), Lamp(.35f, 4.4f, .65f))

/** How a light fades outwards, and how bright the line in the gap is on its way round. */
private val Fading = listOf(0f to 1f, .28f to .52f, .6f to .16f, 1f to 0f)
private val Round = listOf(0f to 1f, .2f to .55f, .45f to .95f, .7f to .5f, 1f to 1f)

/**
 * What the TV listens to. [loudness] is from 0 to 1. [lit] is how much of its [color] the remote shows: from 0, muted
 * as on a TV that is off, to 1.
 */
class Voice(val color: TvColor, val lit: () -> Float, val loudness: () -> Float)

/**
 * While the TV listens, Select goes dark and the voice is the light behind it. [cover] is how much of Select is dark,
 * and [bars] how far the mic on the Voice key has turned into bars, both from 0 to 1.
 */
class Eclipse(cover: State<Float>, bars: State<Float>) {
    val cover by cover
    val bars by bars
    var voice by mutableStateOf<Voice?>(null)

    /** How strong the light is, from 0 to 1. */
    var level by mutableFloatStateOf(0f)
    var seconds by mutableFloatStateOf(0f)
}

/** [voice] is null while the TV does not listen. */
@Composable
fun eclipse(voice: Voice?): Eclipse {
    val current by rememberUpdatedState(voice)
    val aim = if (voice != null) 1f else 0f
    val leaving = tween<Float>(190, easing = EaseOutCubic)
    val bars =
        animateFloatAsState(aim, if (voice != null) tween(230, easing = EaseOutCubic) else leaving, label = "bars")
    // Select waits for the line round the Voice key.
    val cover =
        animateFloatAsState(
            aim,
            if (voice != null) tween(230, delayMillis = 140, easing = EaseOutCubic) else leaving,
            label = "cover",
        )
    val eclipse = remember { Eclipse(cover, bars) }
    if (voice != null) eclipse.voice = voice // the colour it goes away in
    val isSeen by remember { derivedStateOf { eclipse.bars > 0f || eclipse.cover > 0f } }
    if (isSeen) {
        LaunchedEffect(Unit) {
            if (!ValueAnimator.areAnimatorsEnabled()) {
                eclipse.level = STILL
                return@LaunchedEffect
            }
            var last = withFrameNanos { it }
            while (true) {
                withFrameNanos { now ->
                    val passed = (now - last) / 1e9f
                    last = now
                    val aim = current?.loudness?.invoke() ?: 0f
                    val pace = if (aim > eclipse.level) RISE else FALL
                    eclipse.level += (aim - eclipse.level) * (1 - exp(-passed / pace))
                    eclipse.seconds += passed
                }
            }
        }
    }
    return eclipse
}

private fun Color.part(part: Float) = copy(alpha = part)

/** How much of the light is left. */
val Voice.strength
    get() = lerp(MUTED, 1f, lit())

/** The light that falls on the D-pad. How it fades depends on the loudness, so it is another one in every frame. */
fun DrawScope.drawGlow(eclipse: Eclipse) {
    val voice = eclipse.voice ?: return
    if (eclipse.cover == 0f) return
    val unit = size.width / DialParts.WIDTH
    val strength = lerp(QUIET_GLOW, LOUD_GLOW, eclipse.level) * eclipse.cover * voice.strength
    for (lamp in Lamps) {
        val angle = lamp.start + lamp.speed * eclipse.seconds
        val middle = size.center + Offset(cos(angle), sin(angle)) * (lerp(QUIET_AWAY, LOUD_AWAY, eclipse.level) * unit)
        val inner = FADES_FROM * unit
        val outer = (QUIET_REACH + REACH_MORE * lamp.reach * eclipse.level) * unit
        val stops = Fading.map { (at, part) ->
            (inner + (outer - inner) * at) / outer to voice.color.glow.part(strength * part)
        }
        drawRect(Brush.radialGradient(*stops.toTypedArray(), center = middle, radius = outer))
    }
}

/** The bright line in the gap round Select. */
fun Modifier.rim(eclipse: Eclipse) = drawWithCache {
    val voice = eclipse.voice ?: return@drawWithCache onDrawBehind {}
    val stops = Round.map { (at, part) -> at to voice.color.rim.part(part) }
    val line = Brush.sweepGradient(*stops.toTypedArray())
    onDrawBehind {
        if (eclipse.cover == 0f) return@onDrawBehind
        val strength = lerp(.6f, 1f, eclipse.level) * eclipse.cover * voice.strength
        rotate(Math.toDegrees(.7 * eclipse.seconds).toFloat()) { drawCircle(line, alpha = strength) }
    }
}

/** Select itself. The [dark] closes from its edge inwards, and opens again the same way. */
fun Modifier.shade(eclipse: Eclipse, dark: Color) = drawWithCache {
    val voice = eclipse.voice ?: return@drawWithCache onDrawBehind {}
    val radius = size.minDimension / 2
    val plain = voice.color.plain
    val edge = Brush.radialGradient(.62f to plain.part(0f), 1f to plain, center = size.center, radius = radius)
    onDrawBehind {
        if (eclipse.cover == 0f) return@onDrawBehind
        val ring = Stroke(radius * eclipse.cover)
        val middle = radius * (1 - eclipse.cover / 2)
        drawCircle(dark, middle, style = ring)
        drawCircle(edge, middle, style = ring, alpha = lerp(.2f, .5f, eclipse.level) * voice.strength)
    }
}
