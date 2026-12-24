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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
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

/** Where the Voice key is, seen from the middle of Select. */
private val TowardsVoice = Offset(.4f, .92f)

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
class Voice(val color: TvColor, val lit: Float, val loudness: () -> Float)

/**
 * While the TV listens, Select goes dark and the voice is the light behind it. [cover] is how much of Select is dark,
 * from 0 to 1.
 */
class Eclipse(cover: State<Float>) {
    val cover by cover
    var voice by mutableStateOf<Voice?>(null)

    /** How strong the light is, from 0 to 1. */
    var level by mutableFloatStateOf(0f)
    var seconds by mutableFloatStateOf(0f)
}

/** [voice] is null while the TV does not listen. */
@Composable
fun eclipse(voice: Voice?): Eclipse {
    val current by rememberUpdatedState(voice)
    val cover =
        animateFloatAsState(
            if (voice != null) 1f else 0f,
            tween(if (voice != null) 500 else 400, easing = EaseOutCubic),
            label = "eclipse",
        )
    val eclipse = remember { Eclipse(cover) }
    if (voice != null) eclipse.voice = voice // the colour it goes away in
    val isSeen by remember { derivedStateOf { eclipse.cover > 0f } }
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

private val Voice.strength
    get() = lerp(MUTED, 1f, lit)

/** The light that falls on the D-pad. */
fun DrawScope.drawGlow(eclipse: Eclipse) {
    val voice = eclipse.voice ?: return
    if (eclipse.cover == 0f) return
    val unit = size.width / DialParts.WIDTH
    val strength = .42f * (.45f + .75f * eclipse.level) * eclipse.cover * voice.strength
    for (lamp in Lamps) {
        val angle = lamp.start + lamp.speed * eclipse.seconds
        val middle = size.center + Offset(cos(angle), sin(angle)) * ((5 + 9 * eclipse.level) * unit)
        val inner = (DialParts.SELECT_WITH_GAP / 2f - 16) * unit
        val outer = inner + (32 + 74 * lamp.reach * eclipse.level) * unit
        val stops = Fading.map { (at, part) ->
            (inner + (outer - inner) * at) / outer to voice.color.glow.part(strength * part)
        }
        drawRect(Brush.radialGradient(*stops.toTypedArray(), center = middle, radius = outer))
    }
}

/** The bright line in the gap round Select. */
fun DrawScope.drawRim(eclipse: Eclipse) {
    val voice = eclipse.voice ?: return
    if (eclipse.cover == 0f) return
    val stops = Round.map { (at, part) -> at to voice.color.rim.part(part) }
    val strength = (.6f + .4f * eclipse.level) * eclipse.cover * voice.strength
    rotate(Math.toDegrees(.7 * eclipse.seconds).toFloat()) {
        drawCircle(Brush.sweepGradient(*stops.toTypedArray()), alpha = strength)
    }
}

/** Select itself. The [dark] comes from the side of the Voice key and goes back there. */
fun DrawScope.drawShade(eclipse: Eclipse, dark: Color) {
    val voice = eclipse.voice ?: return
    if (eclipse.cover == 0f) return
    val radius = size.minDimension / 2
    val from = size.center + TowardsVoice * radius
    val reach = 2.3f * radius * eclipse.cover
    val edge =
        Brush.radialGradient(
            .62f to voice.color.plain.part(0f),
            1f to voice.color.plain.part((.2f + .3f * eclipse.level) * voice.strength),
            center = size.center,
            radius = radius,
        )
    drawCircle(dark, reach, from)
    drawCircle(edge, reach, from)
}
