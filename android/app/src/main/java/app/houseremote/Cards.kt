package app.houseremote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.houseremote.protocol.Status
import kotlin.math.abs
import kotlin.math.sign

/** How far past the last card the finger can pull. */
private const val PAST_THE_END = .3f

/** How much of a second a flick goes on after the finger has left. */
private const val FLICK = .2f

/** How far a card is pulled, as a part of the way to the next one, before that one takes its place. */
private const val PULLED = .16f

/** The part of the way to its card that a remote gets its corners in. */
private const val ROUND_AFTER = .25f

/** How much of a card a remote of this [size] is. One that is only held is none. */
fun cardPart(size: Float) = ((CardParts.HELD - size) / (CardParts.HELD - CardParts.SIZE)).coerceIn(0f, 1f)

/**
 * Where a remote that fills the screen goes when it is only [size] of that: up to its place among the cards, [away]
 * cards from the middle. [up] is how much further up it stands for a sheet, as a part of the screen's height.
 */
fun Modifier.cardPlace(size: () -> Float, up: () -> Float, away: () -> Float = { 0f }, strength: () -> Float) =
    fillMaxSize().graphicsLayer {
        val out = (1 - size()) / (1 - CardParts.SIZE)
        val width = this.size.width
        scaleX = size()
        scaleY = size()
        translationX =
            away() * lerp(width + CardParts.farGap.toPx(), width * CardParts.SIZE + CardParts.gap.toPx(), out)
        translationY = -this.size.height * (CardParts.UP * out + up())
        shape = RoundedCornerShape(CardParts.corner * (out / ROUND_AFTER).coerceIn(0f, 1f))
        clip = out > 0f
        alpha = strength()
    }

/**
 * How much further up the cards stand over a [sheet] that covers so much of the screen's height, so that what ends at
 * [bottom] on the remote in the middle stays in sight. All of them are parts of the screen's height.
 */
fun upOver(sheet: Float, bottom: Float): Float {
    val onCard = .5f + (bottom - .5f) * CardParts.SIZE - CardParts.UP
    return (onCard + CardParts.OVER_SHEET - (1 - sheet)).coerceAtLeast(CardParts.UP_MORE)
}

/** The line round a card. */
fun Modifier.cardLine(color: ColorProducer) = drawWithContent {
    drawContent()
    val width = CardParts.line.toPx() / CardParts.SIZE
    drawRoundRect(
        color(),
        Offset(width / 2, width / 2),
        Size(size.width - width, size.height - width),
        CornerRadius(CardParts.corner.toPx() - width / 2),
        Stroke(width),
    )
}

/** Where the spots and the favorites bar of one card are. How far down on it something ends is from 0 to 1. */
class CardPlaces {
    var card: LayoutCoordinates? = null
    private val spotEnds = mutableStateListOf(*Array(SPOTS) { 0f })
    private var barEnd by mutableFloatStateOf(0f)
    private val favorites = arrayOfNulls<LayoutCoordinates>(MOST_FAVORITES)

    fun spotIsAt(index: Int, spot: LayoutCoordinates) {
        endOf(spot)?.let { spotEnds[index] = it }
    }

    fun barIsAt(bar: LayoutCoordinates) {
        endOf(bar)?.let { barEnd = it }
    }

    fun favoriteIsAt(index: Int, favorite: LayoutCoordinates) {
        favorites[index] = favorite
    }

    private fun endOf(part: LayoutCoordinates) = card?.let { it.localBoundingBoxOf(part).bottom / it.size.height }

    /** How far down the part ends that the sheet for this [panel] has to leave in sight, if there is one. */
    fun endFor(panel: Panel?) =
        when (val place = panel.place) {
            is Place.InSpot -> spotEnds[place.index]
            is Place.OnBar -> barEnd
            null -> barEnd.takeIf { (panel as? Panel.RemoteSettings)?.tv?.saved?.favorites?.isOn == true }
        }

    /** The place of the favorites bar at this [point] of the screen, if there is one. */
    fun favoriteAt(point: Offset) =
        favorites.indexOfFirst { it?.isAttached == true && it.boundsInRoot().contains(point) }.takeIf { it >= 0 }
}

/**
 * All remotes side by side, with the way to their settings and the app's. The one in the middle is the one that gets
 * the keys. [size] and [up] are as in [cardPlace]. [card] is how much of the middle card can be seen over the remote
 * itself. [onAppSettings] is told where the button for the app's settings is, and [places] where the parts of each card
 * are.
 */
@Composable
fun Cards(
    remotes: Remotes,
    panel: Panel?,
    size: () -> Float,
    up: () -> Float,
    card: () -> Float,
    onAppSettings: (Rect) -> Unit,
    places: (Tv) -> CardPlaces,
) {
    val tvs by remotes.tvs.collectAsStateWithLifecycle()
    val current by remotes.current.collectAsStateWithLifecycle()
    val here = tvs.indexOf(current).coerceAtLeast(0)
    var middle by remember { mutableFloatStateOf(here.toFloat()) }
    var isDragged by remember { mutableStateOf(false) }
    var goesIn by remember { mutableStateOf(false) }
    LaunchedEffect(here, isDragged, goesIn) {
        if (isDragged) return@LaunchedEffect
        animate(middle, here.toFloat(), animationSpec = tween(400, easing = Settle)) { now, _ -> middle = now }
        if (goesIn) {
            goesIn = false
            // Something else may have been opened while the card came to the middle.
            if (remotes.panel.value is Panel.Cards) remotes.closePanel()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize(), Alignment.TopCenter) {
        val step = with(LocalDensity.current) { (maxWidth * CardParts.SIZE + CardParts.gap).toPx() }
        val drag = rememberDraggableState { distance ->
            middle = (middle - distance / step).coerceIn(-PAST_THE_END, tvs.lastIndex + PAST_THE_END)
        }
        val dragged =
            Modifier.draggable(
                drag,
                Orientation.Horizontal,
                onDragStarted = {
                    isDragged = true
                    goesIn = false
                },
                onDragStopped = { speed ->
                    val pulled = middle - here - speed * FLICK / step
                    val next = if (abs(pulled) < PULLED) here else here + pulled.sign.toInt()
                    remotes.choose(tvs[next.coerceIn(tvs.indices)])
                    isDragged = false
                },
            )
        // On the way back into a remote, a second touch would already be on its keys.
        val touched = if (panel.isZoomedOut) dragged else Modifier.pointerInput(Unit) { detectTapGestures {} }
        val spoken = if (panel is Panel.Cards) Modifier else Modifier.clearAndSetSemantics {}
        Box(Modifier.fillMaxSize().then(touched).then(spoken)) {
            for ((i, tv) in tvs.withIndex()) key(tv) {
                val isMiddle = tv === current
                // On the way back the remote itself is there already.
                if (!isMiddle || panel.isZoomedOut)
                    Card(
                        tv,
                        i,
                        isMiddle,
                        panel,
                        { middle },
                        size,
                        up,
                        { if (isMiddle) card() else 1f },
                        tvs,
                        places(tv),
                        onSpot = remotes::openSpot,
                        onFavorite = remotes::openFavorite,
                    ) {
                        if (isMiddle) remotes.closePanel()
                        else {
                            remotes.choose(tv)
                            goesIn = true
                        }
                    }
            }
        }
        Buttons(current, panel is Panel.Cards, maxHeight * CardParts.SLIDERS_TOP, remotes, onAppSettings)
    }
}

@Composable
private fun Card(
    tv: Tv,
    index: Int,
    isMiddle: Boolean,
    panel: Panel?,
    middle: () -> Float,
    size: () -> Float,
    up: () -> Float,
    seen: () -> Float,
    tvs: List<Tv>,
    places: CardPlaces,
    onSpot: (Int) -> Unit,
    onFavorite: (Int) -> Unit,
    onPick: () -> Unit,
) {
    val look = LocalLook.current
    // Slides to its new place when one before it is removed.
    val place by animateFloatAsState(index.toFloat(), tween(400, easing = Settle), label = "place")
    val rest = if (panel.isAboutCard) CardParts.STRENGTH_UNDER_SHEET else CardParts.STRENGTH
    val strength by animateFloatAsState(if (isMiddle) 1f else rest, tween(300), label = "strength")
    val edge = if (isMiddle) look.of(tv.saved).edge else look.cardLine
    val line by animateColorAsState(edge, tween(300), label = "edge")
    val status by tv.connection.status.collectKeyed()
    val label = listOfNotNull(tv.name, status.word()).joinToString()
    val spots =
        SpotLook(
            tvs,
            isCard = true,
            canTouch = isMiddle && panel is Panel.Cards,
            filled = panel.place.takeIf { isMiddle },
            places = places,
            onSpot = { _, index, _ -> onSpot(index) },
            onFavorite = { _, index, _ -> onFavorite(index) },
        )
    Box(
        Modifier.cardPlace(size, up, { place - middle() }, { strength * seen() })
            .cardLine { line }
            .onPlaced { places.card = it },
    ) {
        // Lies under the remote, whose keys let every touch through.
        Box(
            Modifier.matchParentSize()
                .clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onPick)
                .semantics { contentDescription = label },
        )
        TvRemote(tv, { cardPart(size()) }, spots = spots)
    }
}

/** App settings above the cards, and the settings of the remote in the middle under them. */
@Composable
private fun Buttons(
    tv: Tv?,
    areShown: Boolean,
    slidersTop: Dp,
    remotes: Remotes,
    onAppSettings: (Rect) -> Unit,
) {
    val look = LocalLook.current
    val shown = remember { MutableTransitionState(false) }
    shown.targetState = areShown
    val fade = fadeIn(tween(200, delayMillis = 250))
    val gone = fadeOut(tween(120))
    Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
        AnimatedVisibility(shown, Modifier.insideTheBars().padding(top = Sizes.edge), enter = fade, exit = gone) {
            Key(
                stringResource(R.string.app_settings),
                Modifier.height(CardParts.appSettings).onPlaced { onAppSettings(it.boundsInRoot()) },
                { look.connected.button },
                { look.raised },
                onKey = { remotes.openAppSettings() },
            ) {
                Row(
                    Modifier.padding(start = Sizes.side, end = Sizes.settingSide),
                    Arrangement.spacedBy(CardParts.appSettingsGap),
                    Alignment.CenterVertically,
                ) {
                    Icon(R.drawable.settings, CardParts.appSettingsIcon, { look.quiet })
                    Words(stringResource(R.string.app_settings), Type.appSettings, { look.quiet })
                }
            }
        }
        if (tv != null)
            AnimatedVisibility(
                shown,
                Modifier.padding(top = slidersTop),
                enter = fade + scaleIn(tween(350, delayMillis = 250, easing = Bounce), .6f),
                exit = gone,
            ) {
                val status by tv.connection.status.collectKeyed()
                val isConnected = status == Status.Connected
                val color = look.of(tv.saved)
                val surface by
                    animateColorAsState(
                        if (isConnected) color.fill else look.connected.button,
                        tween(300),
                        label = "sliders",
                    )
                Key(
                    stringResource(R.string.remote_settings, tv.name),
                    Modifier.size(CardParts.sliders),
                    { surface },
                    { look.raised },
                    round = true,
                    onKey = { remotes.openRemoteSettings() },
                ) {
                    Icon(R.drawable.sliders, CardParts.slidersIcon, { if (isConnected) color.onFill else color.muted })
                }
            }
    }
}
