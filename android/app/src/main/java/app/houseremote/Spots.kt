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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import app.houseremote.protocol.Press
import app.houseremote.protocol.Status
import app.houseremote.protocol.TvApp

/** How the spots and the favorites bar of a remote look and what they do, which is another thing on a card. */
class SpotLook(
    /** All TVs, because a key can be for another one than the remote's own. */
    val tvs: List<Tv> = emptyList(),
    /** On a card, touching any place opens it to be filled. */
    val isCard: Boolean = false,
    val canTouch: Boolean = true,
    /** The one that is being filled. */
    val filled: Place? = null,
    /** Is told where everything is. */
    val places: CardPlaces? = null,
    val onSpot: (Tv, Int, Press) -> Unit = { _, _, _ -> },
    val onFavorite: (Tv, Int, Press) -> Unit = { _, _, _ -> },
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
    greys: Greys,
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
private fun Spot(tv: Tv, index: Int, greys: Greys, spots: SpotLook, card: () -> Float, modifier: Modifier) {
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
                        .then(if (isBeingFilled) Modifier else Modifier.dashes(look.emptySpot)),
                    look.raised.copy(alpha = 0f),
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
                    Modifier.matchParentSize().then(growing),
                    greys.button,
                    greys.pressedRound,
                    round = true,
                    hold = if (spots.isCard) Hold.No else spot.hold,
                    held = look.of(spots.tvs.of(spot.long)?.saved).held,
                    onKey = { spots.onSpot(tv, index, it) },
                ) { pressed ->
                    val isOwn = other == null || other === tv
                    val (color, logo) = if (isOwn) greys.icon to greys.logo else colorsOf(other)
                    val now = if (pressed && other === tv) greys.pressedIcon else color
                    if (shown.app == null) KeySign(shown.known, Sizes.spotIcon, now, Type::spotSign)
                    else SpotApp(shown.app, now, logo, ring = color.takeUnless { isOwn })
                }
            }
        }
    }
}

/** An app in a spot. A [ring] in the colour of the TV that it opens on goes round it when that is another one. */
@Composable
private fun SpotApp(app: TvApp, color: Color, strength: Float, ring: Color?) {
    val shape = RoundedCornerShape(Sizes.ICON_CORNER)
    val round = if (ring == null) Modifier else Modifier.border(Sizes.appRing, ring, shape).padding(Sizes.toAppRing)
    AppSign(app, Sizes.spotAppIcon, color, Type::spotSign, round, strength)
}

/** The colour of a key for [other] on the remote of another TV, and how much there is of the icon of an app. */
@Composable
private fun colorsOf(other: Tv): Pair<Color, Float> {
    val status by other.connection.status.collectAsState()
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
