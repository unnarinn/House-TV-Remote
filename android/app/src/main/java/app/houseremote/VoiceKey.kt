package app.houseremote

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.util.lerp
import app.houseremote.protocol.Press
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** How long an end of the line takes to the top, how far behind it its tail is, and all of it, in seconds. */
private const val ROUND = .26f
private const val TAIL = .1f
private const val WHOLE = .75f

/** When the ends are so close that the line flashes. */
private const val MEET = .23f

/** How strong the line is when it runs back. */
private const val BACK = .5f

/** The soft light along the line: how strong it is next to it, and how many lines it is made of. */
private const val LIGHT = .2f
private const val LAYERS = 5

/** In how many places round the key the brightness of the line is worked out. */
private const val PLACES = 72

/** Where the bottom is on the way round, which starts on the right. */
private const val BOTTOM = .25f

/** The size of the drawing in the icon's file, and how much higher each bar gets in it, from the middle outwards. */
private const val ICON = 960f
private val Louder = listOf(600f, 432f, 240f)

/** In the same drawing: the width of a bar, which is its least height too, and from the middle of one to the next. */
private const val BAR = 88f
private const val TO_NEXT_BAR = 158f

/**
 * While the TV listens it is filled with the TV's colour, and its mic is five bars that follow the voice. A line runs
 * up round it as the TV starts to listen, and back down when it has heard enough.
 */
@Composable
fun VoiceKey(modifier: Modifier, greys: FadingGreys, voice: Voice?, eclipse: Eclipse, onVoice: () -> Unit) {
    val listens = voice != null
    val on by animateFloatAsState(if (listens) 1f else 0f, tween(140), label = "voice")
    val last = eclipse.voice // the colours it fades from
    val surface = ColorProducer { last?.run { lerp(greys.button(), color.fill, lit() * on) } ?: greys.button() }
    val line = ColorProducer { last?.run { lerp(color.line, color.fill, lit()).copy(alpha = on) } ?: Color.Transparent }
    val icon = ColorProducer {
        last?.run { lerp(greys.icon(), lerp(color.muted, color.onFill, lit()), on) } ?: greys.icon()
    }
    val out = remember { Animatable(0f) }
    val back = remember { Animatable(0f) }
    val current by rememberUpdatedState(listens)
    LaunchedEffect(Unit) {
        snapshotFlow { current }
            .drop(1)
            .collect { starts ->
                val seconds = if (starts) out else back
                launch {
                    seconds.snapTo(0f)
                    seconds.animateTo(WHOLE, tween((WHOLE * 1000).toInt(), easing = LinearEasing))
                }
            }
    }
    Key(
        stringResource(R.string.voice),
        modifier.semantics { selected = listens },
        surface,
        greys.pressed,
        line = line,
        hold = Hold.Repeat,
        over = { shape ->
            if (last != null) {
                drawRun(shape, out.value, last) { it }
                drawRun(shape, back.value, last, BACK) { 1 - it }
            }
        },
        onKey = { if (it == Press.Tap) onVoice() },
    ) { pressed ->
        Mic(eclipse, if (pressed && !listens) greys.pressedIcon else icon)
    }
}

/**
 * The icon, whose head turns into bars while its stand moves up and fades. At rest it looks like the one in voice.xml.
 */
@Composable
private fun Mic(eclipse: Eclipse, color: ColorProducer) {
    val stand = painterResource(R.drawable.voice_stand)
    val tint = remember { Tint() }
    Canvas(Modifier.size(Sizes.backIcon)) {
        val unit = size.width / ICON
        val bars = eclipse.bars
        val level = eclipse.level
        val ink = color()
        translate(top = -90 * unit * bars) {
            with(stand) { draw(size, (1 - 2.2f * bars).coerceAtLeast(0f), tint.of(ink)) }
        }
        for (place in if (bars > 0f) -2..2 else 0..0) {
            val far = abs(place)
            val silent = BAR + 16 * (1 - level) * (1 + sin(3.4f * eclipse.seconds - .8f * far))
            val bar = Size(lerp(240f, BAR, bars), lerp(480f, silent + level * Louder[far], bars)) * unit
            val middle = Offset(480 + TO_NEXT_BAR * place * bars, lerp(320f, 480f, bars)) * unit
            drawRoundRect(ink, middle - bar.center, bar, CornerRadius(bar.width / 2))
        }
    }
}

private fun smooth(part: Float) = part.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

private fun flash(seconds: Float) =
    if (seconds < 0) 0f else min(1f, seconds / .03f) * exp(-(seconds - .03f).coerceAtLeast(0f) / .075f)

/**
 * The line round a key of this [shape], some [seconds] after it left the bottom. Its ends go both ways and meet at the
 * top. [turn] says how far on its way each place is, from how far it is from the bottom, both from 0 to 1.
 */
private fun DrawScope.drawRun(
    shape: RoundRect,
    seconds: Float,
    voice: Voice,
    strength: Float = 1f,
    turn: (Float) -> Float,
) {
    if (seconds <= 0f || seconds >= WHOLE) return
    val front = smooth(seconds / ROUND)
    val tail = smooth((seconds - TAIL) / ROUND)
    val flash = flash(seconds - MEET)
    fun bright(way: Float): Float {
        val run = if (way > tail && way < front) ((way - tail) / (front - tail)).pow(1.2f) else 0f
        val softEnd = ((front - way) / .035f).coerceIn(0f, 1f)
        return run * softEnd + flash * exp(-((1 - way) / .2f).pow(2))
    }

    val most = strength * voice.strength
    val places =
        List(PLACES + 1) {
            val round = (it / PLACES.toFloat() - BOTTOM).mod(1f)
            (bright(turn(2 * min(round, 1 - round))) * most).coerceAtMost(1f)
        }
    fun paint(color: Color) = Brush.sweepGradient(places.map { color.copy(alpha = it) })

    val width = (Sizes.run + Sizes.runMore * flash).toPx()
    val inside = Sizes.run.toPx() / 2
    val edge = Rect(shape.left, shape.top, shape.right, shape.bottom).deflate(inside)
    val path = Path().apply { addRoundRect(RoundRect(edge, CornerRadius(shape.topLeftCornerRadius.x - inside))) }
    val light = paint(voice.color.glow)
    for (layer in 1..LAYERS) {
        drawPath(path, light, LIGHT / LAYERS, Stroke(width + 2 * Sizes.runLight.toPx() * layer / LAYERS))
    }
    drawPath(path, paint(voice.color.rim), style = Stroke(width))
}
