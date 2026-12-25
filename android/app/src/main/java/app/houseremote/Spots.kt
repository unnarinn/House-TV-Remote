package app.houseremote

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.min
import app.houseremote.protocol.Press
import app.houseremote.protocol.Status

/** How the spots of a remote look and what they do, which is another thing on a card. */
class SpotLook(
    /** All TVs, because a key can be for another one than the remote's own. */
    val tvs: List<Tv> = emptyList(),
    /** On a card, touching any spot opens it to be filled. */
    val isCard: Boolean = false,
    val canTouch: Boolean = true,
    /** The one that is being filled. */
    val filled: Int? = null,
    /** Is told where each of them is. */
    val onPlaced: (Int, LayoutCoordinates) -> Unit = { _, _ -> },
    val onSpot: (Tv, Int, Press) -> Unit = { _, _, _ -> },
)

/** Where the spots are: [away] above and below the middle of the D-pad, and how big. */
class SpotPlaces(val away: Dp, val size: Dp)

/**
 * As far from the middle of a D-pad of the size [dial] as the drawing has them, or as [above] and [below] it leave room
 * for. Two of them stand over each other, so with very little room they get smaller too.
 */
fun spotPlaces(dial: Dp, above: Dp, below: Dp): SpotPlaces {
    val reach = min(above, below) - Sizes.aroundSpot
    val size = min(Sizes.spot, reach - Sizes.aroundSpot / 2)
    return SpotPlaces(min(dial * (DialParts.TO_SPOT / DialParts.WIDTH), reach - size / 2), size)
}

/**
 * The four spots round the D-pad of [tv]'s remote, whose middle is [middle] from the top. An empty one can only be seen
 * as far as the remote is a [card].
 */
@Composable
fun BoxScope.Spots(
    tv: Tv,
    places: SpotPlaces,
    middle: Dp,
    greys: Greys,
    look: SpotLook,
    card: () -> Float,
    breath: Modifier,
) {
    for (index in 0 until SPOTS) key(tv, index) {
        val side = if (index % 2 == 0) Alignment.TopStart else Alignment.TopEnd
        val y = middle - places.size / 2 + if (index < 2) -places.away else places.away
        val place = Modifier.align(side).padding(horizontal = Sizes.besideSpot).absoluteOffset(y = y).size(places.size)
        Spot(tv, index, greys, look, card, place.onPlaced { look.onPlaced(index, it) }.then(breath))
    }
}

@Composable
private fun Spot(tv: Tv, index: Int, greys: Greys, spots: SpotLook, card: () -> Float, modifier: Modifier) {
    val look = LocalLook.current
    val spot = tv.saved.spots[index]
    val shown = spot.shown
    val isBeingFilled = spots.filled == index
    val plain = look.of(tv.saved).plain
    val canTouch = spots.canTouch && (spots.isCard || shown != null)
    val reach = if (canTouch) Modifier else Modifier.clearAndSetSemantics {}
    CompositionLocalProvider(LocalTouch provides canTouch) {
        Box(modifier.then(reach).then(if (isBeingFilled) Modifier.ring(plain) else Modifier)) {
            if (shown == null) {
                Key(
                    stringResource(R.string.add_key),
                    Modifier.matchParentSize()
                        .graphicsLayer { alpha = card() }
                        .then(if (isBeingFilled) Modifier else Modifier.dashes(look.emptySpot)),
                    Color.Transparent,
                    look.raised,
                    round = true,
                    onKey = { spots.onSpot(tv, index, it) },
                ) {
                    Icon(R.drawable.add, Sizes.spotIcon, if (isBeingFilled) plain else look.quiet)
                }
            } else {
                val other = spots.tvs.of(shown)
                val name = shown.app?.name ?: stringResource(shown.known.name)
                Key(
                    if (other == null || other === tv) name else "$name, ${other.name}",
                    Modifier.matchParentSize().then(growing(shown)),
                    greys.button,
                    look.raised,
                    round = true,
                    hold = if (spots.isCard) Hold.No else spot.hold,
                    held = look.of(spots.tvs.of(spot.long)?.saved).held,
                    onKey = { spots.onSpot(tv, index, it) },
                ) { pressed ->
                    val color = if (other == null || other === tv) greys.icon else colorOf(other)
                    val now = if (pressed && other === tv) look.ink else color
                    KeySign(shown.known, shown.app, Sizes.spotIcon, now, Type::spotSign)
                }
            }
        }
    }
}

/** The colour of a key for [other] on the remote of another TV. */
@Composable
private fun colorOf(other: Tv): Color {
    val status by other.connection.status.collectAsState()
    return LocalLook.current.of(other.saved).run { if (status == Status.Connected) plain else muted }
}

/** A key that was just put there grows to its size. */
@Composable
private fun growing(shown: OwnKey): Modifier {
    val size = remember { Animatable(1f) }
    var before by remember { mutableStateOf(shown) }
    LaunchedEffect(shown) {
        if (shown == before) return@LaunchedEffect
        before = shown
        size.snapTo(Sizes.NEW_KEY)
        size.animateTo(1f, tween(400, easing = Bounce))
    }
    return Modifier.graphicsLayer {
        scaleX = size.value
        scaleY = size.value
    }
}

private fun Modifier.dashes(color: Color) = drawBehind {
    val width = Sizes.spotRing.toPx()
    val dashes = PathEffect.dashPathEffect(floatArrayOf(Sizes.spotDash.toPx(), Sizes.betweenDashes.toPx()))
    drawCircle(
        color,
        (size.minDimension - width) / 2,
        style = Stroke(width, cap = StrokeCap.Round, pathEffect = dashes),
    )
}

/** As thick as the line round the card. */
private fun Modifier.ring(color: Color) = drawWithContent {
    drawContent()
    val width = CardParts.line.toPx() / CardParts.SIZE
    drawCircle(color, (size.minDimension - width) / 2, style = Stroke(width))
}
