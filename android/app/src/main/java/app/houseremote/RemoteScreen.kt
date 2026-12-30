package app.houseremote

import android.Manifest
import android.animation.ValueAnimator
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.offset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.houseremote.protocol.Press
import app.houseremote.protocol.Status
import app.houseremote.protocol.Volume
import app.houseremote.protocol.VolumeStep
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.launch

/** Android's key codes, which the TV uses too. */
object Code {
    /**
     * Not keys: an app, what opens the phone's keyboard and the apps on the phone, and the TV's settings for its
     * picture. Never sent to a TV.
     */
    const val APP = 0
    const val KEYBOARD = -1
    const val APPS = -2
    const val PICTURE_SETTINGS = -3
    const val HOME = 3
    const val BACK = 4
    const val UP = 19
    const val DOWN = 20
    const val LEFT = 21
    const val RIGHT = 22
    const val SELECT = 23
    const val LOUDER = 24
    const val QUIETER = 25
    const val POWER = 26
    const val MENU = 82
    const val MUTE = 164
    const val GUIDE = 172
    const val SETTINGS = 176
    const val INPUT = 178
    const val ALL_APPS = 284
}

private const val VOLUME_SHOWN_MS = 700L

/** How long the volume bar takes to come and to go, and when the title that it covers starts to come back. */
private const val VOLUME_COMES_MS = 120
private const val VOLUME_GOES_MS = 250
private const val VOLUME_UNCOVERS_MS = 150

private const val NO_FIELD_SHOWN_MS = 2_000L

/** Nobody reads a question and answers it sooner than this. Android by itself took 22 to 98 ms on a slow emulator. */
private const val FASTEST_FINGER_MS = 500L

/** One of the phone's volume buttons went down, and [isDown] until it comes up again. */
class VolumeTouch {
    var isDown by mutableStateOf(true)
}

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
                                Code.KEYBOARD -> onKeyboard()
                                Code.APPS -> remotes.openApps()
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
                            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                                VolumeBar(volume, step, status == Status.Connected, color, volumeTouch)
                                NothingToTypeIn(inVain, hasField = field != null)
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

/**
 * Asks for the microphone, and does [talk] when it is given. Once it is refused for good, which on most phones takes
 * two refusals, Android shows no question any more, and says so only by answering at once. Then the app's page in the
 * phone's settings opens, where it can still be given.
 *
 * Android's shouldShowRequestPermissionRationale cannot tell that it is refused for good. It is false then, but also
 * after a question that was closed without an answer.
 */
@Composable
private fun askForMicrophone(talk: () -> Unit): () -> Unit {
    val context = LocalContext.current
    var askedAt by remember { mutableStateOf<Long?>(null) }
    val question =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGiven ->
            val wasInstant = askedAt?.let { SystemClock.elapsedRealtime() - it < FASTEST_FINGER_MS } == true
            askedAt = null
            if (isGiven) {
                talk()
            } else if (wasInstant) {
                val page = Uri.fromParts("package", context.packageName, null)
                try {
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, page))
                } catch (_: ActivityNotFoundException) {} // a managed phone can have its settings hidden
            }
        }
    return {
        if (askedAt == null) { // Android answers a second question at once, with no, while the first is open
            askedAt = SystemClock.elapsedRealtime()
            question.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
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

/**
 * How loud the TV is, while one of the phone's volume buttons is used. When the TV does not know, the half of the bar
 * that the last [step] went to lights up instead. The bar goes soft as it goes, from Android 12 on. It gives up its
 * height before it is gone, which tells what it covers to come back.
 */
@Composable
private fun VolumeBar(volume: Volume?, step: VolumeStep?, connected: Boolean, color: Color, touch: () -> VolumeTouch?) {
    val look = LocalLook.current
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
    val last = lastOf(step) // what is on the bar while it fades away
    AnimatedVisibility(
        used && connected && (known ?: step) != null,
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

/** Says so for a moment each time [touches] goes up, unless a field opens meanwhile. */
@Composable
private fun NothingToTypeIn(touches: Int, hasField: Boolean) {
    val look = LocalLook.current
    var isShown by remember { mutableStateOf(false) }
    LaunchedEffect(touches) {
        isShown = touches > 0
        delay(NO_FIELD_SHOWN_MS)
        isShown = false
    }
    AnimatedVisibility(isShown && !hasField, enter = fadeIn(tween(120)), exit = fadeOut()) {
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
