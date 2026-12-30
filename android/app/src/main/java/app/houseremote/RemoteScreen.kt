package app.houseremote

import android.animation.ValueAnimator
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.offset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.houseremote.protocol.Press
import app.houseremote.protocol.Status
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.launch

private const val NO_FIELD_SHOWN_MS = 2_000L

/** [volumeTouch] is the last one, or null before the first. */
@Composable
fun RemoteScreen(remotes: Remotes, volumeTouch: () -> VolumeTouch?) {
    val current by remotes.current.collectAsStateWithLifecycle()
    val tvs by remotes.tvs.collectAsStateWithLifecycle()
    val panel by remotes.panel.collectAsStateWithLifecycle()
    val isZoomedOut = panel.isZoomedOut
    val connection = current?.connection
    val open = connection?.field?.collectKeyed()?.value
    val wantsKeyboard = connection?.wantsKeyboard?.collectKeyed()?.value == true
    val field = open.takeIf { wantsKeyboard && panel == null }
    var inVain by remember(connection) { mutableIntStateOf(0) } // touches on Keyboard with nothing to type in

    BackHandler(panel != null || field != null) {
        if (panel != null) remotes.closePanel() else connection?.showKeyboard(false)
    }

    CompositionLocalProvider(LocalLook provides lookOfThePhone(), LocalGooglePlay provides remotes.play) {
        val look = LocalLook.current
        var held by remember { mutableStateOf(false) }
        val size by remoteSize(isZoomedOut, held)
        var sheet by remember { mutableFloatStateOf(0f) }
        val cardPlaces = remember { mutableMapOf<Tv, CardPlaces>() }
        fun placesOf(tv: Tv) = cardPlaces.getOrPut(tv, ::CardPlaces)
        // Made here, because cardsUp reads the aim in a snapshotFlow, where making the state of a CardPlaces throws.
        val places = current?.let(::placesOf)
        val up by cardsUp {
            val lowest = places?.endFor(panel)
            when {
                lowest != null -> upOver(sheet, lowest)
                panel is Panel.RemoteSettings -> CardParts.UP_MORE
                else -> 0f
            }
        }
        // The card comes over the remote, which is at the same place, and is gone at once on the way back.
        val card by
            animateFloatAsState(if (isZoomedOut) 1f else 0f, if (isZoomedOut) tween(200) else snap(), label = "card")
        val isAway by remember { derivedStateOf { size < CardParts.HELD } }
        var headHeight by remember { mutableIntStateOf(0) }
        var appSettingsButton by remember { mutableStateOf(Rect.Zero) }
        val onKeyboard: () -> Unit = {
            if (open != null) connection.showKeyboard(true)
            else if (connection?.status?.value == Status.Connected) inVain++
        }
        val actions = actions(remotes, current, onKeyboard, onSelectorPressed = { held = it && current != null })

        Box(Modifier.fillMaxSize().background(look.behindCards)) {
            Box(
                Modifier.cardPlace(
                        size = { size },
                        up = { up },
                        strength = { if (isZoomedOut && card == 1f) 0f else 1f },
                    )
                    .cardLine { look.of(current?.saved).edge.copy(alpha = cardPart(size)) }
                    .outOfReach(isZoomedOut),
            ) {
                TvRemote(
                    current,
                    card = { cardPart(size) },
                    open = panel.takeUnless { isZoomedOut },
                    hasField = field != null,
                    loudness = { remotes.loudness.value },
                    actions,
                    SpotLook(
                        tvs,
                        canTouch = panel == null && field == null,
                        onSpot = { tv, index, touch ->
                            val spot = tv.saved.spots[index]
                            // Not out of actions, which is a new object each time. With it in here, this would be a
                            // new one too, and the remote would be composed again.
                            when (spot.does(touch)?.first?.code) {
                                NotKeys.KEYBOARD -> onKeyboard()
                                NotKeys.APPS -> remotes.openApps()
                                else -> remotes.touch(tv, spot, touch)
                            }
                        },
                        onFavorite = { tv, index, touch ->
                            val key = tv.saved.favorites.keys[index]
                            if (key == null) remotes.openFavorite(index) else remotes.touch(tv, Spot(key), touch)
                        },
                    ),
                    onHead = { headHeight = it },
                ) { status ->
                    current?.let { tv ->
                        // With the key, nothing of the TV before this one stays on the bar.
                        key(tv) {
                            val volume by tv.connection.volume.collectAsStateWithLifecycle()
                            val step by tv.connection.volumeStep.collectAsStateWithLifecycle()
                            val color = look.of(tv.saved).plain
                            val showsVolume = isVolumeShown(volume, step, status == Status.Connected, volumeTouch)
                            Box(Modifier.fillMaxWidth(), Alignment.TopCenter) {
                                VolumeBar(volume, step, showsVolume, color)
                                NothingToTypeIn(inVain, isHidden = field != null || showsVolume)
                            }
                        }
                    }
                }
                Box(Modifier.fillMaxSize(), Alignment.TopCenter) {
                    TvMenu(
                        remotes,
                        panel is Panel.Menu,
                        Modifier.insideTheBars().underHead { headHeight },
                    ) {
                        held = it
                    }
                }
            }
            if (isZoomedOut || isAway)
                Cards(
                    remotes,
                    panel,
                    size = { size },
                    up = { up },
                    card = { card },
                    onAppSettings = { appSettingsButton = it },
                    places = ::placesOf,
                )
            TypingBar(field, look.of(current?.saved).plain, connection)
            // The sheet lies over the cards, but the favorites bar can be touched beside it.
            val onBeside = { point: Offset ->
                val isAboutBar = panel is Panel.RemoteSettings || panel.place is Place.OnBar
                val favorite = current?.takeIf { isAboutBar }?.let { placesOf(it).favoriteAt(point) }
                if (favorite != null) remotes.openFavorite(favorite) else remotes.closePanel()
            }
            BottomSheet(panel, remotes, onBeside) { sheet = it }
            val question =
                when (val asking = panel) {
                    is Panel.RemoteSettings -> if (asking.asksToMove) moveQuestion(asking.tv, remotes) else null
                    is Panel.AddHouseTvApps -> addQuestion(asking, remotes)
                    else -> null
                }
            Popup(question, remotes)
            AppSettings(panel as? Panel.AppSettings, appSettingsButton, remotes)
        }
    }
}

/**
 * What is done on [tv]'s remote. Its keys are for that TV, also in the moment when another one is chosen and not on
 * screen yet. Voice is for the chosen one, because no other gets what the microphone hears.
 */
@Composable
private fun actions(
    remotes: Remotes,
    tv: Tv?,
    onKeyboard: () -> Unit,
    onSelectorPressed: (Boolean) -> Unit,
): RemoteActions {
    val context = LocalContext.current
    val talk: () -> Unit = { remotes.current.value?.connection?.voice() }
    val askForMicrophone = askForMicrophone(talk)
    return RemoteActions(
        onKey = { code, press -> tv?.connection?.press(code, press) },
        onVoice = {
            when {
                remotes.current.value == null -> {}
                context.mayRecord() -> talk()
                else -> askForMicrophone()
            }
        },
        onKeyboard = onKeyboard,
        onApps = remotes::openApps,
        onJump = remotes::jump,
        onSelector = { press ->
            when (press) {
                Press.Tap -> if (remotes.panel.value is Panel.Menu) remotes.closePanel() else remotes.openMenu()
                Press.Down -> remotes.current.value?.let(remotes::zoomOut)
                Press.Up -> {}
            }
        },
        onSelectorPressed = onSelectorPressed,
    )
}

/** How much of its size the remote has: less while its name is held, and least as a card. */
@Composable
private fun remoteSize(isZoomedOut: Boolean, held: Boolean): State<Float> {
    val size = remember { Animatable(if (isZoomedOut) CardParts.SIZE else 1f) }
    val aim =
        when {
            isZoomedOut -> CardParts.SIZE
            held && ValueAnimator.areAnimatorsEnabled() -> CardParts.HELD
            else -> 1f
        }
    LaunchedEffect(aim) {
        if (size.value == aim) return@LaunchedEffect // at rest on the first composition, so ask for no frames
        val movement =
            when {
                aim == CardParts.HELD -> tween<Float>(460, delayMillis = 40, easing = Sink)
                aim == 1f && size.value >= CardParts.HELD -> tween(350, easing = Bounce)
                else -> tween(500, easing = Zoom)
            }
        size.animateTo(aim, movement)
    }
    return size.asState()
}

/**
 * How much further up the cards stand for the sheet: always on the way to [aim]. That changes in every frame while the
 * sheet grows or the favorites bar moves, so it is read here and not while composing.
 */
@Composable
private fun cardsUp(aim: () -> Float): State<Float> {
    val up = remember { Animatable(aim()) }
    val newest by rememberUpdatedState(aim)
    LaunchedEffect(Unit) {
        // Each movement takes over from the one before while that still runs. If that was stopped first, as
        // collectLatest does, the cards would stand still for as long as the aim changes.
        snapshotFlow { newest() }
            .dropWhile { it == up.value } // where they start: a movement to there would ask for frames for nothing
            .collect { launch { up.animateTo(it, tween(400, easing = Settle)) } }
    }
    return up.asState()
}

/**
 * Where the menu stands, under the top row and its line. [head] is how high that row is, which is read while measuring,
 * so that another height does not compose the screen again.
 */
private fun Modifier.underHead(head: () -> Int) = layout { measurable, constraints ->
    val top = head() + (Sizes.edge + Sizes.toLine + Sizes.line + Sizes.menuTop).roundToPx()
    val placeable = measurable.measure(constraints.offset(vertical = -top))
    layout(placeable.width, constraints.constrainHeight(placeable.height + top)) { placeable.place(0, top) }
}

/** Says so for a moment each time [touches] goes up, unless [isHidden] by a field or the volume bar. */
@Composable
private fun NothingToTypeIn(touches: Int, isHidden: Boolean) {
    val look = LocalLook.current
    var isShown by remember { mutableStateOf(false) }
    var seen by remember { mutableIntStateOf(touches) }
    LaunchedEffect(touches, isHidden) {
        if (isHidden) {
            seen = touches
            isShown = false
            return@LaunchedEffect
        }
        if (touches == seen) return@LaunchedEffect
        seen = touches
        isShown = true
        delay(NO_FIELD_SHOWN_MS)
        isShown = false
    }
    AnimatedVisibility(isShown && !isHidden, enter = fadeIn(tween(120)), exit = fadeOut(tween(120))) {
        Box(Modifier.height(Sizes.volume).semantics { liveRegion = LiveRegionMode.Polite }, Alignment.Center) {
            Words(
                stringResource(R.string.no_text_field),
                Type.sheetText,
                { look.quiet },
                least = with(LocalDensity.current) { Sizes.leastWords.toSp() },
            )
        }
    }
}
