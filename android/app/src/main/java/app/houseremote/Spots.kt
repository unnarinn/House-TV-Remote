package app.houseremote

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import app.houseremote.protocol.Press
import app.houseremote.protocol.Status

/**
 * How the spots and the favorites bar of a remote look and what they do, which is another thing on a card. [Stable] has
 * Compose compare two of them with `equals`, which it does not do by itself for a class with a list in it.
 */
@Stable
data class SpotLook(
    /** All TVs, because a key can be for another one than the remote's own. */
    val tvs: List<Tv>,
    /** On a card, touching any place opens it to be filled. */
    val isCard: Boolean = false,
    val canTouch: Boolean,
    /** The one that is being filled. */
    val filled: Place? = null,
    /** Is told where everything is. */
    val places: CardPlaces? = null,
    val onSpot: (Tv, Int, Press) -> Unit,
    val onFavorite: (Tv, Int, Press) -> Unit,
)

/**
 * The four spots round the D-pad of [tv]'s remote: two that begin at [upper] and two at [lower]. An empty one can only
 * be seen as far as the remote is a [card].
 */
@Composable
fun BoxScope.Spots(
    tv: Tv,
    size: Dp,
    upper: () -> Dp,
    lower: () -> Dp,
    greys: FadingGreys,
    look: SpotLook,
    card: () -> Float,
    breath: () -> Float,
) {
    for (index in 0 until SPOTS) key(tv, index) {
        val side = if (index % 2 == 0) Alignment.TopStart else Alignment.TopEnd
        val top = if (index < 2) upper else lower
        val place = Modifier.align(side).padding(horizontal = Sizes.besideSpot).top(top).size(size)
        Spot(tv, index, greys, look, card, place.onPlaced { look.places?.spotIsAt(index, it) }.breathing(breath))
    }
}

/** Moves something down to where it begins. */
fun Modifier.top(top: () -> Dp) = offset { IntOffset(0, top().roundToPx()) }

@Composable
private fun Spot(tv: Tv, index: Int, greys: FadingGreys, spots: SpotLook, card: () -> Float, modifier: Modifier) {
    val look = LocalLook.current
    val spot = tv.saved.spots[index]
    val shown = spot.shown
    val isBeingFilled = (spots.filled as? Place.InSpot)?.index == index
    val plain = look.of(tv.saved).plain
    val canTouch = spots.canTouch && (spots.isCard || shown != null)
    val reach = if (canTouch) Modifier else Modifier.clearAndSetSemantics {}
    val growing = Modifier.growing(shown)
    CompositionLocalProvider(LocalTouch provides canTouch) {
        Box(modifier.then(reach).then(if (isBeingFilled) Modifier.ring(plain) else Modifier)) {
            if (shown == null) {
                Key(
                    stringResource(R.string.add_key),
                    Modifier.matchParentSize()
                        .graphicsLayer { alpha = card() }
                        .then(if (isBeingFilled) Modifier else Modifier.dashes(look.emptySpot, CircleShape)),
                    { look.raised.copy(alpha = 0f) },
                    { look.raised },
                    round = true,
                    onKey = { spots.onSpot(tv, index, it) },
                ) {
                    Icon(R.drawable.add, Sizes.spotIcon, { if (isBeingFilled) plain else look.quiet })
                }
            } else {
                val other = spots.tvs.of(shown)
                val name = shown.app?.name ?: stringResource(shown.known.name)
                Key(
                    if (other == null || other === tv) name else "$name, ${other.name}",
                    Modifier.matchParentSize().then(growing),
                    greys.button,
                    greys.pressedRound,
                    round = true,
                    hold = if (spots.isCard) Hold.No else spot.hold,
                    held = look.of(spots.tvs.of(spot.long)?.saved).held,
                    onKey = { spots.onSpot(tv, index, it) },
                ) { pressed ->
                    val own = if (pressed && other === tv) greys.pressedIcon else greys.icon
                    val theirs = if (other == null || other === tv) null else colorsOf(other)
                    // Called in one place. With a call for each case, an app without an icon would lose its letter when
                    // its key gets another TV, until Google Play has answered again.
                    SpotSign(
                        shown,
                        if (theirs == null) own else ColorProducer { theirs.first },
                        if (theirs == null) greys.logo else ({ theirs.second }),
                        ring = theirs?.first,
                    )
                }
            }
        }
    }
}

/** What is in a spot. Round an app that opens on another TV goes a [ring] in the colour of that one. */
@Composable
private fun SpotSign(key: OwnKey, color: ColorProducer, logo: () -> Float, ring: Color?) {
    if (key.app == null) return KeySign(key.known, Sizes.spotIcon, color, Type::spotSign)
    val round =
        if (ring == null) Modifier else Modifier.border(Sizes.appRing, ring, AppIconShape).padding(Sizes.toAppRing)
    AppSign(key.app, Sizes.spotAppIcon, color, Type::spotSign, round, logo)
}

/** The colour of a key for [other] on the remote of another TV, and how much there is of the icon of an app. */
@Composable
private fun colorsOf(other: Tv): Pair<Color, Float> {
    val status by other.connection.status.collectKeyed()
    val look = LocalLook.current
    val color = look.of(other.saved)
    return if (status == Status.Connected) color.plain to look.connected.logo else color.muted to look.notConnected.logo
}

/**
 * A key that was just put there grows to its size. An empty place needs this too, with nothing [shown], or its first
 * key would count as one that was always there.
 */
@Composable
fun Modifier.growing(shown: OwnKey?): Modifier {
    var before by remember { mutableStateOf(shown) }
    // Small from the start, because the first frame with the key is drawn before the effect runs.
    val size =
        remember(shown) {
            val isNew = shown != null && shown != before
            Animatable(if (isNew && ValueAnimator.areAnimatorsEnabled()) Sizes.NEW_KEY else 1f)
        }
    LaunchedEffect(size) {
        before = shown
        if (size.value < 1f) size.animateTo(1f, tween(400, easing = Bounce))
    }
    return graphicsLayer {
        scaleX = size.value
        scaleY = size.value
    }
}

/** The dashed line round an empty place, inside the edge of its [shape]. The [strength] is read while drawing. */
fun Modifier.dashes(color: Color, shape: Shape, strength: () -> Float = { 1f }) = drawWithCache {
    val width = Sizes.spotRing.toPx()
    val dashes = PathEffect.dashPathEffect(floatArrayOf(Sizes.spotDash.toPx(), Sizes.betweenDashes.toPx()))
    val line = Stroke(width, cap = StrokeCap.Round, pathEffect = dashes)
    val inside = shape.createOutline(Size(size.width - width, size.height - width), layoutDirection, this)
    onDrawBehind { translate(width / 2, width / 2) { drawOutline(inside, color, strength(), line) } }
}

/** As thick as the line round the card. */
private fun Modifier.ring(color: Color) = drawWithContent {
    drawContent()
    val width = CardParts.line.toPx() / CardParts.SIZE
    drawCircle(color, (size.minDimension - width) / 2, style = Stroke(width))
}
