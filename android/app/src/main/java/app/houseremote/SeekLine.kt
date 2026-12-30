package app.houseremote

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.util.lerp
import app.houseremote.protocol.Playing
import app.houseremote.protocol.Video
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

/** How long the line takes to change for a finger or a pause. */
private const val TOUCH_MS = 200

/** How much bigger the dot is while the line is pulled, and the number that shows where the finger is aiming. */
private const val PULLED_DOT = 1.75f
private const val PULLED_TIME = 1.12f

/** How strong the light round the dot is while the line is pulled. */
private const val DOT_LIGHT = .11f

/** What is left of the line and the times while something stands under the top row. */
private const val COVERED = .45f

/** The position is drawn again as often as it moves by a pixel, but not more often than this. */
private const val LEAST_STEP_MS = 16L

/** How far the position goes on before a screen reader is told. */
private const val SPOKEN_MS = 30_000L

/** Such as 1:42:10 or 12:04. */
fun clock(ms: Long): String {
    val seconds = ms / 1000
    val minutes = seconds / 60
    fun two(number: Long) = number.toString().padStart(2, '0')
    return if (minutes < 60) "$minutes:${two(seconds % 60)}"
    else "${minutes / 60}:${two(minutes % 60)}:${two(seconds % 60)}"
}

/**
 * Where the video is, and where the finger wants it to be. [onJump] is told that once, when the finger lifts. [now] is
 * the clock that [Playing] goes by.
 */
@Stable
class Seek(private val now: () -> Long, private val onJump: (Video, Long) -> Unit) {
    /** What is playing, or what was playing last. */
    private var playing by mutableStateOf<Playing?>(null)

    /** Whether it still is. */
    var isOn by mutableStateOf(false)
        private set

    /** While a finger is on the line. */
    var isTouched by mutableStateOf(false)
        private set

    private var position by mutableLongStateOf(0)
    private var aim by mutableStateOf<Long?>(null)

    /** The position for a screen reader, which would read every second of it aloud. */
    var spoken by mutableLongStateOf(0)
        private set

    val video by derivedStateOf { playing?.video }
    val isPaused by derivedStateOf { playing?.isPaused == true }
    val canJump by derivedStateOf { playing?.canJump == true }

    val length
        get() = video?.length ?: 0

    /** In milliseconds. */
    val shown
        get() = aim ?: position

    /** The part of the video that comes before that. */
    val part
        get() = partOf(shown)

    fun partOf(position: Long) = if (length == 0L) 0f else position.toFloat() / length

    /** Counts along with [whatPlays] on a line of at most so many [pixels]. */
    suspend fun follow(whatPlays: Flow<Playing?>, pixels: Float) = whatPlays.collectLatest { new ->
        val isOther = new?.video != video
        if (isOther || new == null) aim = null // the finger has nothing to pull any more
        isOn = new != null
        if (new == null) return@collectLatest
        playing = new
        position = new.positionAt(now())
        if (isOther || new.speed <= 0) spoken = position
        while (new.speed > 0 && position < length) {
            val step = min(1000f - position % 1000, length / pixels) / new.speed
            delay(step.toLong().coerceAtLeast(LEAST_STEP_MS))
            position = new.positionAt(now())
            if (abs(position - spoken) >= SPOKEN_MS) spoken = position
        }
    }

    fun touch() {
        isTouched = true
    }

    /** From where the video is. */
    fun grab() {
        aim = position
    }

    /** By this [part] of the line. */
    fun pull(part: Float) {
        aim = aim?.let { (it + (part * length).toLong()).coerceIn(0, length) }
    }

    fun drop() {
        aim?.let(::jump)
    }

    /** The finger is gone. Without a [drop] before it, nothing happens. */
    fun leave() {
        aim = null
        isTouched = false
    }

    /** A screen reader goes to this [part], counted from what was [spoken]. */
    fun step(part: Float) = jump(position + (part * length).toLong() - spoken)

    private fun jump(to: Long) {
        position = to.coerceIn(0, length)
        spoken = position
        video?.let { onJump(it, position) }
    }
}

/**
 * How much there is to see of a [seek]. [line] and [title] go to 1 while the video has them, [pull] while a finger is
 * on the line, [pause] while it is paused, and [cover] while something else stands under the top row. [played] is the
 * colour of the line up to the position, and [dot] of the dot or the pause sign there.
 */
@Stable
class SeekLook(
    val seek: Seek,
    line: State<Float>,
    title: State<Float>,
    pull: State<Float>,
    pause: State<Float>,
    cover: State<Float>,
    played: State<Color>,
    dot: State<Color>,
) {
    private val line by line
    val title by title
    val pull by pull
    val pause by pause
    val cover by cover
    val played by played
    val dot by dot

    /** What is left of the whole line. */
    val strength
        get() = lerp(1f, COVERED, line * cover)

    /** How much of the position and the times there is while the name is [held], or on a [card]. */
    fun there(held: Float, card: Float) = line * beside(held, card)

    /** The same for what does not depend on the line. */
    fun beside(held: Float, card: Float) = min(1 - 2 * held, leftOnCard(card)).coerceAtLeast(0f)

    /** How far the line has drawn in to make room for the times. It gets its width back as they are gone. */
    fun narrow(held: Float, card: Float): Float {
        val back = ((held - .5f) * 2.5f).coerceIn(0f, 1f)
        return line * (1 - max(back, 1 - leftOnCard(card)))
    }
}

/** For what [tv] plays, in its [color]. [isCovered] while something else stands under the top row. */
@Composable
fun seekLook(tv: Tv?, color: TvColor, isCovered: Boolean, onJump: (Tv, Video, Long) -> Unit): SeekLook =
    key(tv) {
        val look = LocalLook.current
        val jump by rememberUpdatedState(onJump)
        val seek = remember {
            Seek(SystemClock::elapsedRealtime) { video, position -> if (tv != null) jump(tv, video, position) }
        }
        val pixels = with(LocalDensity.current) { (Sizes.widest - (Sizes.side + Sizes.besideSeek) * 2).toPx() }
        if (tv != null) LaunchedEffect(seek, pixels) { seek.follow(tv.nowPlaying.playing, pixels) }

        @Composable
        fun part(isThere: Boolean, ms: Int, label: String) =
            animateFloatAsState(if (isThere) 1f else 0f, tween(ms, easing = Settle), label = label)
        val showsPause = seek.isPaused && !seek.isTouched
        val line = part(seek.isOn && seek.length > 0, 250, "seek line")
        val title = part(seek.isOn && seek.video?.title?.isNotEmpty() == true, 250, "title")
        val pull = part(seek.isTouched, TOUCH_MS, "pull")
        val pause = part(showsPause, TOUCH_MS, "pause")
        val cover = part(isCovered, 250, "cover")
        val played =
            animateColorAsState(
                if (seek.isTouched) color.underHeld else if (seek.isPaused) look.paused else color.underName,
                tween(TOUCH_MS),
                label = "played",
            )
        val dot =
            animateColorAsState(if (showsPause) look.pauseSign else color.underHeld, tween(TOUCH_MS), label = "dot")
        remember(seek) {
            SeekLook(
                seek,
                line = line,
                title = title,
                pull = pull,
                pause = pause,
                cover = cover,
                played = played,
                dot = dot,
            )
        }
    }

/**
 * Draws the played part of the line and the dot at its end, which is a pause sign while the video is paused. Between
 * the two halves of that sign, the [screen] shows. [light] is as for [DrawScope.light]. What comes back is told how far
 * down the middle of the line is, how much of the position is there, and how strong the whole line is.
 */
fun CacheDrawScope.position(
    look: SeekLook,
    light: Brush,
    screen: Color,
): DrawScope.(middle: Float, there: Float, strength: Float) -> Unit {
    val start = Sizes.besideSeek.toPx()
    val width = size.width - 2 * start
    // It gets its colour when it is drawn, so that another one makes no new gradient.
    val fadingIn =
        Brush.horizontalGradient(
            listOf(Color.Transparent, Color.Black),
            startX = start,
            endX = start + Sizes.seekStart.toPx(),
        )
    val tint = Tint()
    val bar = Path()
    return { middle, there, strength ->
        val alpha = there * strength
        val pull = look.pull
        val pause = look.pause
        val end = Offset(start + width * look.seek.part, middle)
        val thick = lerp(Sizes.line.toPx(), Sizes.litLine.toPx(), pull)
        val line = Size(end.x - start, thick)
        drawRect(fadingIn, Offset(start, middle - thick / 2), line, alpha, colorFilter = tint.of(look.played))
        if (pull > 0f) light(light, end, Sizes.dotLight.toPx(), Sizes.lineLight.toPx(), DOT_LIGHT * pull * alpha)
        val radius = Sizes.dot.toPx() / 2 * lerp(1f, PULLED_DOT, pull)
        if (pause == 0f) {
            drawCircle(look.dot, radius, end, alpha)
        } else {
            // Its two halves move apart and become the bars.
            val gap = Sizes.pauseGap.toPx() * pause
            val wide = lerp(radius, Sizes.pauseBar.toPx(), pause)
            val high = lerp(radius * 2, Sizes.pauseHeight.toPx(), pause)
            val inner = CornerRadius(Sizes.pauseBar.toPx() / 2 * pause)
            val outer = CornerRadius(lerp(radius, Sizes.pauseBar.toPx() / 2, pause))
            val half = Rect(Offset(end.x + gap / 2, middle - high / 2), Size(wide, high))
            bar.rewind()
            bar.addRoundRect(
                RoundRect(half, topLeft = inner, topRight = outer, bottomRight = outer, bottomLeft = inner),
            )
            // Not with the strength of the line, which would leave some of it in the gap.
            drawRect(screen, Offset(end.x - gap / 2, middle - thick / 2), Size(gap, thick), there)
            drawPath(bar, look.dot, alpha)
            scale(-1f, 1f, end) { drawPath(bar, look.dot, alpha) }
        }
    }
}

/**
 * What stands beside and under the line while something is playing, and where a finger pulls it: from the top of this
 * to [seekEnd]. [title] is how far down the title begins, and [titleLeft] how much of it is left. The name is [held],
 * or on a [card]. [isCovered] while something else lies over all of it.
 */
@Composable
fun BoxScope.WhatIsPlaying(
    look: SeekLook,
    color: TvColor,
    title: State<Dp>,
    seekEnd: Dp,
    canPull: Boolean,
    held: () -> Float,
    card: () -> Float,
    titleLeft: () -> Float,
    isCovered: Boolean,
) {
    val seek = look.seek
    val video = seek.video ?: return
    val quiet = LocalLook.current.quiet
    val reach = Modifier.outOfReach(isCovered)
    val there = { look.there(held(), card()) * look.strength }
    if (video.length > 0) {
        val positionColor = if (seek.isTouched) color.name else quiet
        Time({ clock(seek.shown) }, positionColor, Alignment.TopStart, { lerp(1f, PULLED_TIME, look.pull) }, there)
        Time({ clock(video.length) }, quiet, Alignment.TopEnd, { 1f }, there)
        if (canPull && seek.isOn) Handle(seek, reach.height(seekEnd))
    }
    // Over what the finger pulls, because a screen reader leaves out what is covered.
    Title(video.title, reach.top { title.value }) { look.title * look.beside(held(), card()) * titleLeft() }
}

/** One line, in the middle when it fits. Otherwise it begins where it is read from and fades out at its end. */
@Composable
private fun Title(title: String, modifier: Modifier, strength: () -> Float) {
    var textWidth by remember { mutableIntStateOf(0) }
    var isRtl by remember { mutableStateOf(false) }
    Box(
        modifier
            .fillMaxWidth()
            .padding(horizontal = Sizes.besideVideo)
            .height(Sizes.video)
            .wrapContentHeight(unbounded = true) // a big text size on the phone makes it higher
            .graphicsLayer {
                alpha = strength()
                val isLong = textWidth > size.width
                // Only what is in this layer fades out, and not the screen under it.
                if (isLong) {
                    compositingStrategy = CompositingStrategy.Offscreen
                    clip = true
                }
            }
            .drawWithCache {
                val fadeWidth = Sizes.videoFades.toPx()
                val fade =
                    if (isRtl)
                        Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = fadeWidth)
                    else
                        Brush.horizontalGradient(
                            listOf(Color.Black, Color.Transparent),
                            startX = size.width - fadeWidth,
                            endX = size.width,
                        )
                onDrawWithContent {
                    drawContent()
                    if (textWidth > size.width) drawRect(fade, blendMode = BlendMode.DstIn)
                }
            },
        Alignment.Center,
    ) {
        BasicText(
            title,
            Modifier.wrapContentWidth(if (isRtl) AbsoluteAlignment.Right else AbsoluteAlignment.Left, unbounded = true),
            style = Type.state.copy(color = LocalLook.current.quiet, textDirection = TextDirection.Content),
            overflow = TextOverflow.Clip,
            softWrap = false,
            maxLines = 1,
            onTextLayout = {
                textWidth = it.size.width
                isRtl = it.getParagraphDirection(0) == ResolvedTextDirection.Rtl
            },
        )
    }
}

/** Level with the line, over the keys of your own. Big text gets no wider than they are. */
@Composable
private fun BoxScope.Time(
    time: () -> String,
    color: Color,
    side: Alignment,
    size: () -> Float,
    strength: () -> Float,
) {
    val text by remember(time) { derivedStateOf(time) }
    val shown by animateColorAsState(color, tween(TOUCH_MS), label = "time")
    Box(
        Modifier.align(side)
            .padding(horizontal = Sizes.besideSpot)
            .size(Sizes.spot, Sizes.toLine * 2 + Sizes.line)
            .wrapContentHeight(unbounded = true),
        Alignment.Center,
    ) {
        Words(
            text,
            Type.time,
            { shown },
            Modifier.clearAndSetSemantics {}
                .graphicsLayer {
                    alpha = strength()
                    scaleX = size()
                    scaleY = scaleX
                },
            least = with(LocalDensity.current) { Sizes.leastWords.toSp() },
        )
    }
}

/** The line as a screen reader sees it, and where a finger pulls it. */
@Composable
private fun Handle(seek: Seek, modifier: Modifier) {
    val label = stringResource(R.string.position)
    val spoken = stringResource(R.string.position_of, clock(seek.spoken), clock(seek.length))
    Box(
        modifier
            .fillMaxWidth()
            .padding(horizontal = Sizes.besideSeek)
            .then(if (seek.canJump) Modifier.pulls(seek) else Modifier)
            .semantics {
                contentDescription = label
                stateDescription = spoken
                progressBarRangeInfo = ProgressBarRangeInfo(seek.partOf(seek.spoken), 0f..1f)
                if (seek.canJump)
                    setProgress { part ->
                        seek.step(part)
                        true
                    }
            },
    )
}

/** A touch lights the line up, and only pulling moves anything. */
private fun Modifier.pulls(seek: Seek) =
    pointerInput(seek) {
        awaitEachGesture {
            val finger = awaitFirstDown().id
            seek.touch()
            try {
                val pulled =
                    awaitHorizontalTouchSlopOrCancellation(finger) { change, by ->
                        change.consume()
                        seek.grab()
                        seek.pull(by / size.width)
                    }
                val isLifted =
                    pulled != null &&
                        horizontalDrag(pulled.id) {
                            seek.pull(it.positionChange().x / size.width)
                            it.consume()
                        }
                if (isLifted) seek.drop()
            } finally {
                seek.leave() // also when the line goes away under the finger
            }
        }
    }
