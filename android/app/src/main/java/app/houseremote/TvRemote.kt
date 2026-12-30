package app.houseremote

import android.view.KeyEvent
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.min
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.houseremote.protocol.Press
import app.houseremote.protocol.Status
import app.houseremote.protocol.Video
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.StateFlow

/**
 * The part of the way to its card in which a remote loses what a card does not have: Mute, Power, the arrow and what is
 * playing.
 */
private const val GONE_AFTER = .25f

/** How strong the arrow is beside the name. */
private const val ARROW_STRENGTH = .75f

@Composable
@ReadOnlyComposable
fun Status.word() =
    when (this) {
        Status.Connected -> null
        Status.Reconnecting -> stringResource(R.string.reconnecting)
        Status.NoWifi -> stringResource(R.string.no_wifi)
        Status.Off -> stringResource(R.string.off)
        Status.NotPaired -> stringResource(R.string.pair_again)
    }

/**
 * Collects a flow of a TV's connection. With the key, another TV in the same place has its own value at once, and not
 * that of the one before it for a frame.
 */
@Composable fun <T> StateFlow<T>.collectKeyed(): State<T> = key(this) { collectAsStateWithLifecycle() }

/**
 * What the keys of a remote do. Those with the same functions are equal, so that a new one does not compose the remote
 * again.
 */
data class RemoteActions(
    val onKey: (Int, Press) -> Unit = { _, _ -> },
    val onVoice: () -> Unit = {},
    val onKeyboard: () -> Unit = {},
    val onApps: () -> Unit = {},
    val onJump: (Tv, Video, Long) -> Unit = { _, _, _ -> },
    val onSelector: (Press) -> Unit = {},
    val onSelectorPressed: (Boolean) -> Unit = {},
)

/**
 * On a card the keys do nothing. All cards share this one, because on Android another one would have functions of its
 * own and not be equal to it.
 */
private val NoActions = RemoteActions()

/** The phone's keyboard is not one of them. */
private val bars
    @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout)

/** The screen without the system's bars. */
@Composable fun Modifier.insideTheBars() = widthIn(max = Sizes.widest).windowInsetsPadding(bars)

/**
 * The remote of [tv], as big as the screen. [open] is what lies over it. [card] is how much of a card it is, from 0 to
 * 1: a card has only the name above the D-pad, big enough to be read when the card is made smaller. While the TV
 * [hasField], the D-pad makes room for the phone's keyboard. [loudness] is that of the voice while the TV listens.
 * [onHead] is told how high the top row is, and [underHead] is what appears right under it. On a card nothing but the
 * [spots] can be touched. Without a [tv] and while nothing lies over it, there is only the [FirstTv].
 */
@Composable
fun TvRemote(
    tv: Tv?,
    card: () -> Float,
    open: Panel? = null,
    hasField: Boolean = false,
    loudness: () -> Float = { 0f },
    actions: RemoteActions = NoActions,
    spots: SpotLook,
    onHead: (Int) -> Unit = {},
    underHead: @Composable (Status?) -> Unit = {},
) {
    val look = LocalLook.current
    val status = tv?.connection?.status?.collectKeyed()?.value
    val listening = tv?.connection?.listening?.collectKeyed()?.value == true
    val menuOpen = open is Panel.Menu
    val isFirst = tv == null && open == null
    val first = animateFloatAsState(if (isFirst) 1f else 0f, tween(300, easing = Settle), label = "first")
    val lit by animateFloatAsState(if (status == Status.Connected) 1f else 0f, tween(COLORS_MS), label = "lit")
    val greys = remember(look) { FadingGreys(look.notConnected, look.connected) { lit } }
    val tvColor = look.of(tv?.saved)
    val breath = breath(tv, status)
    // A question has a black of its own over everything.
    val isFaded = open.underQuestion != null
    val remoteLeft by
        animateFloatAsState(
            when {
                isFirst -> 0f
                isFaded -> look.faded
                else -> 1f
            },
            tween(250),
            label = "remote",
        )
    val selectorLeft by
        animateFloatAsState(if (isFaded && !menuOpen) look.faded else 1f, tween(250), label = "selector")
    // Without a TV there is no connection to wait for.
    val isConnected = tv == null || status == Status.Connected
    var isNameHeld by remember { mutableStateOf(false) }
    val held by heldPart(isNameHeld && tv != null)
    val isCovered = open != null || isFirst || spots.isCard
    var hasUnderHead by remember { mutableStateOf(false) }
    val seek = seekLook(tv, tvColor, hasUnderHead, actions.onJump)

    CompositionLocalProvider(LocalTouch provides !(spots.isCard || isFirst)) {
        Box(Modifier.fillMaxSize().background(look.screen), Alignment.TopCenter) {
            Column(Modifier.insideTheBars().padding(horizontal = Sizes.side, vertical = Sizes.edge)) {
                // Over the D-pad, because the first TV comes from there.
                Box(
                    Modifier.zIndex(1f)
                        .fillMaxWidth()
                        .onSizeChanged { onHead(it.height) }
                        .nameLine(greys.line, tvColor, isConnected, held = { held }, card = card, seek) {
                            selectorLeft * (1 - first.value)
                        },
                ) {
                    val beside =
                        Modifier.outOfReach(isCovered).graphicsLayer {
                            alpha = remoteLeft * leftOnCard(card())
                        }
                    // With the key, as on the D-pad and the keys below, a touch ends when another TV comes.
                    key(tv) {
                        RoundKey(
                            R.drawable.mute,
                            stringResource(R.string.key_mute),
                            greys,
                            beside.align(Alignment.CenterStart),
                        ) {
                            actions.onKey(KeyEvent.KEYCODE_VOLUME_MUTE, it)
                        }
                    }
                    // The first TV is the only thing that can be touched.
                    CompositionLocalProvider(LocalTouch provides !spots.isCard) {
                        Selector(
                            name = tv?.name ?: stringResource(R.string.add_tv),
                            word = status?.word(),
                            open = menuOpen,
                            color = tvColor,
                            isConnected = isConnected,
                            hold = if (tv != null) Hold.Open else Hold.No,
                            card = card,
                            isFirst = isFirst,
                            first = { first.value },
                            Modifier.outOfReach(open != null && !menuOpen || spots.isCard)
                                .selectorPlace(card = card, first = { first.value })
                                .graphicsLayer { alpha = selectorLeft },
                            onPressed = {
                                isNameHeld = it
                                actions.onSelectorPressed(it)
                            },
                            onKey = actions.onSelector,
                        )
                    }
                    key(tv) {
                        PowerKey(greys, beside.align(Alignment.CenterEnd)) {
                            actions.onKey(KeyEvent.KEYCODE_POWER, Press.Tap)
                        }
                    }
                }
                Box(
                    Modifier.weight(1f).graphicsLayer {
                        alpha = remoteLeft
                        scaleX = lerp(1f, CardParts.HELD, first.value)
                        scaleY = scaleX
                    },
                ) {
                    val circle = tvColor.plain.takeIf { status == Status.Reconnecting }
                    Remote(
                        tv,
                        greys,
                        circle,
                        breath = breath,
                        voice = if (listening) Voice(tvColor, lit = { lit }, loudness = loudness) else null,
                        hasField = hasField,
                        actions,
                        spots,
                        card = card,
                        isCovered = isCovered,
                        seek,
                        tvColor,
                        held = { held },
                        canPull = open == null && !hasField && !spots.isCard,
                    )
                    Box(Modifier.onSizeChanged { hasUnderHead = it.height > 0 }) { underHead(status) }
                }
            }
        }
    }
}

/** A screen reader leaves out what cannot be touched now. */
fun Modifier.outOfReach(isOut: Boolean) = if (isOut) clearAndSetSemantics {} else this

/** How much is left of what a [card] does not have. */
fun leftOnCard(card: Float) = (1 - card / GONE_AFTER).coerceAtLeast(0f)

/**
 * Between Mute and Power. On a card it takes their room, and grows upwards and downwards without moving the D-pad.
 * Before the [first] TV it is as big as that one, in the middle of the screen.
 */
private fun Modifier.selectorPlace(card: () -> Float, first: () -> Float) = layout { measurable, constraints ->
    val side = lerp(Sizes.top + Sizes.topGap, CardParts.side, card()).roundToPx()
    val firstWidth = FirstTvParts.width.roundToPx().coerceAtMost(constraints.maxWidth)
    val width = lerp(constraints.maxWidth - 2 * side, firstWidth, first())
    val onCard = lerp(0.dp, CardParts.name - Sizes.top, card()).roundToPx()
    val more = onCard + lerp(0.dp, FirstTvParts.height - Sizes.top, first()).roundToPx()
    val selector = measurable.measure(Constraints.fixedWidth(width).copy(minHeight = Sizes.top.roundToPx() + more))
    layout(constraints.maxWidth, selector.height - more) {
        val top = -(onCard * CardParts.NAME_UP).roundToInt()
        val middle = (constraints.maxHeight * FirstTvParts.MIDDLE).roundToInt() - selector.height / 2
        selector.place((constraints.maxWidth - width) / 2, lerp(top, middle, first()))
    }
}

/**
 * The name with the [arrow] right beside it, together in the middle of the selector. On a card the name is bigger and
 * has the middle for itself, as it does before the [first] TV.
 */
@Composable
private fun NameWithArrow(
    card: () -> Float,
    first: () -> Float,
    name: @Composable () -> Unit,
    arrow: @Composable () -> Unit,
) =
    Layout({
        Box { name() }
        Box { arrow() }
    }) { (nameBox, arrowBox), constraints ->
        val width = constraints.maxWidth
        val alone = max(card(), first())
        val scale = lerp(1f, CardParts.NAME_SIZE, card())
        val down = arrowBox.measure(Constraints())
        val forArrow = (down.width + (Sizes.toArrow - Sizes.arrowAir).roundToPx()) * (1 - alone)
        val room = width - forArrow - 2 * CardParts.besideName.toPx() * alone
        val words = nameBox.measure(Constraints(maxWidth = (room / scale).toInt().coerceAtLeast(0)))
        val height = max(words.height, down.height)
        layout(width, height) {
            val start = ((width - forArrow - words.width) / 2).roundToInt()
            words.placeWithLayer(start, (height - words.height) / 2) {
                scaleX = scale
                scaleY = scale
            }
            down.place(start + words.width + Sizes.toArrow.roundToPx(), (height - down.height) / 2)
        }
    }

/** The size of the remote's parts, which breathe once when [tv] is turned on or off. */
@Composable
private fun breath(tv: Tv?, status: Status?): () -> Float {
    val size = remember { Animatable(1f) }
    var before by remember(tv) { mutableStateOf(status) }
    LaunchedEffect(tv, status) {
        val was = before
        before = status
        when {
            was == Status.Off && status == Status.Connected -> size.animateTo(1f, breathIn(size.value))
            was == Status.Connected && status == Status.Off -> size.animateTo(1f, breathOut(size.value))
            else -> size.snapTo(1f)
        }
    }
    return { size.value }
}

fun Modifier.breathing(breath: () -> Float) = graphicsLayer {
    scaleX = breath()
    scaleY = scaleX
}

@Composable
private fun RoundKey(
    @DrawableRes icon: Int,
    label: String,
    greys: FadingGreys,
    modifier: Modifier = Modifier,
    color: ColorProducer = greys.icon,
    pressedColor: ColorProducer = greys.pressedIcon,
    line: ColorProducer = NoColor,
    onKey: (Press) -> Unit,
) =
    Key(
        label,
        modifier.size(Sizes.top),
        { greys.pressedRound().copy(alpha = 0f) },
        greys.pressedRound,
        round = true,
        line = line,
        onKey = onKey,
    ) { pressed ->
        Icon(icon, Sizes.topIcon, if (pressed) pressedColor else color)
    }

/** Its edge lights up for a moment on each press, like the light on a real remote. */
@Composable
private fun PowerKey(greys: FadingGreys, modifier: Modifier, onPress: () -> Unit) {
    var presses by remember { mutableIntStateOf(0) }
    val light = remember { Animatable(0f) }
    LaunchedEffect(presses) { if (presses > 0) light.animateTo(0f, pulse(light.value)) }
    Box(modifier) {
        Spacer(Modifier.matchParentSize().lightRound(CircleShape, greys.power) { light.value })
        RoundKey(
            R.drawable.power,
            stringResource(R.string.key_power),
            greys,
            color = greys.power,
            pressedColor = greys.power,
            line = { greys.power().copy(alpha = light.value) },
        ) {
            presses++
            onPress()
        }
    }
}

/**
 * A soft light round something that can be seen through, so none of it is inside the [shape]. The shadow that it is
 * made of is blurred once: its [color] and [strength] are left to the drawing.
 */
private fun Modifier.lightRound(shape: Shape, color: ColorProducer, strength: () -> Float) = drawWithCache {
    val inside = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
    val light = obtainShadowContext().createDropShadowPainter(shape, Shadow(Sizes.light, spread = -Sizes.lightInwards))
    val tint = Tint()
    onDrawBehind {
        val alpha = strength()
        if (alpha > 0f) clipPath(inside, ClipOp.Difference) { with(light) { draw(size, alpha, tint.of(color())) } }
    }
}

/**
 * The TV that gets the keys. Opens the menu of all TVs, and held, all remotes side by side. It is only a name, over the
 * [nameLine]. Before the [first] TV it is drawn as one, and the same touch leads to adding it.
 */
@Composable
private fun Selector(
    name: String,
    word: String?,
    open: Boolean,
    color: TvColor,
    isConnected: Boolean,
    hold: Hold,
    card: () -> Float,
    isFirst: Boolean,
    first: () -> Float,
    modifier: Modifier,
    onPressed: (Boolean) -> Unit,
    onKey: (Press) -> Unit,
) {
    val look = LocalLook.current
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(300, easing = Settle), label = "arrow")
    val text by
        animateColorAsState(
            when {
                isFirst -> color.plain
                isConnected -> color.name
                else -> color.nameOff
            },
            tween(COLORS_MS),
            label = "text",
        )
    val pressed = ColorProducer { look.connected.pressedArrow.let { it.copy(alpha = it.alpha * first()) } }
    // Nothing shows where the button ends, and round corners would cut into a long name.
    val corner = if (first() > 0f) firstTvCorner(first()) else 0.dp
    FirstTv(color, first, modifier) {
        Key(
            listOfNotNull(name, word).joinToString(),
            color = { pressed().copy(alpha = 0f) },
            pressedColor = pressed,
            corner = corner,
            pressedCorner = corner, // not tighter, because the light of the first TV goes along its edge
            line = { color.line.copy(alpha = first()) },
            hold = hold,
            movesAway = hold == Hold.Open,
            onPressed = onPressed,
            onKey = onKey,
        ) {
            NameWithArrow(
                card = card,
                first = first,
                name = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (first() > 0f)
                            Icon(
                                R.drawable.add,
                                FirstTvParts.plus * first(),
                                { text },
                                Modifier.padding(bottom = FirstTvParts.underPlus * first()),
                            )
                        Words(name, Type.tvName, { text }, least = Type.leastTvName)
                        if (word != null) Words(word, Type.state, { look.underTvName })
                    }
                },
                arrow = {
                    Icon(
                        R.drawable.down,
                        Sizes.topIcon,
                        { text },
                        Modifier.graphicsLayer {
                            rotationZ = turn
                            alpha = ARROW_STRENGTH * leftOnCard(card()) * (1 - first())
                        },
                    )
                },
            )
        }
    }
}

/** [to], reached in a moment when the favorites bar changes, and at once when anything else does. */
@Composable
private fun moving(to: Dp, everythingElse: Any): State<Dp> =
    key(everythingElse) { animateDpAsState(to, tween(300, easing = Settle), label = "moving") }

/**
 * The D-pad and the keys, where [RemoteLayout] has them. [circle] is the colour of the circle that goes round Select
 * while reconnecting. [breath] is what each part does when the TV is turned on or off. [voice] is null while the TV
 * does not listen. While the TV [hasField], the phone's keyboard and the [TypingBar] lie over the keys, and the D-pad
 * goes up to the middle of the room that they leave. [isCovered] is for everything but the [spots] and the favorites
 * bar. The title of what is playing goes away for the D-pad then. [held] is how far the name is on its way to the
 * cards.
 */
@Composable
private fun Remote(
    tv: Tv?,
    greys: FadingGreys,
    circle: Color?,
    breath: () -> Float,
    voice: Voice?,
    hasField: Boolean,
    actions: RemoteActions,
    spots: SpotLook,
    card: () -> Float,
    isCovered: Boolean,
    seek: SeekLook,
    color: TvColor,
    held: () -> Float,
    canPull: Boolean,
) =
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth
        val height = maxHeight
        val place = tv?.saved?.favorites?.run { place.takeIf { isOn } }
        val layout = remember(width, height, place) { RemoteLayout(width, height, place) }
        val rest = Triple(tv, width, height)
        val typing = animateFloatAsState(if (hasField) 1f else 0f, tween(400, easing = Settle), label = "typing")
        val onlyBars = bars
        val barsAndKeyboard = WindowInsets.safeDrawing
        // With the key, the light of a voice does not stay for another TV.
        val eclipse = key(tv) { eclipse(voice) }
        val size = layout.dialSize
        val reach = Modifier.outOfReach(isCovered)
        val makesRoom = Modifier.graphicsLayer {
            val keyboardHeight = (barsAndKeyboard.getBottom(this) - onlyBars.getBottom(this)).toDp()
            val room = height + Sizes.edge - keyboardHeight - Sizes.typing - Sizes.aroundTyping * 2
            val small = min(size, room - Sizes.aroundSmallDial).coerceAtLeast(0.dp)
            scaleX = lerp(1f, small / size, typing.value)
            scaleY = scaleX
            translationY = min(room / 2 - layout.dial - size / 2, 0.dp).toPx() * typing.value
        }
        val dial = moving(layout.dial, rest)
        Box(reach.align(Alignment.TopCenter).top { dial.value }.then(makesRoom)) {
            key(tv) { Dial(size, greys, circle, eclipse, Modifier.breathing(breath), actions.onKey) }
        }
        val home = moving(layout.home, rest)
        Box(reach.top { home.value }.graphicsLayer { alpha = 1 - typing.value }) {
            key(tv) { Keys(layout.scale, greys, breath, voice, eclipse, actions, hasLowKeys = place == null) }
            // Out of sight, the keys get no touches.
            if (hasField) Box(Modifier.matchParentSize().stopsTouches())
        }
        val isOverDial = place == BarPlace.AboveDial
        val besideBar = tv?.saved?.spots?.run { if (isOverDial) take(2) else drop(2) }
        val isAlone = besideBar?.all { it.shown == null } == true
        if (tv != null)
            Box(Modifier.matchParentSize().graphicsLayer { alpha = 1 - typing.value }) {
                val upper = moving(layout.upperSpots, rest)
                val upperOnCard = moving(layout.upperOnCard, rest)
                val lower = moving(layout.lowerSpots, rest)
                Spots(
                    tv,
                    layout.spotSize,
                    upper = { lerp(upper.value, upperOnCard.value, card()) },
                    lower = { lower.value },
                    greys,
                    spots,
                    card = card,
                    breath = breath,
                )
                // On a card the empty spots can be seen, so the bar leaves room for them there.
                val onCard = moving(layout.bar, rest)
                val onRemote = moving(if (isAlone) layout.barAlone else layout.bar, rest)
                // With the key, that of another TV is there at once.
                key(tv) {
                    AnimatedVisibility(
                        place != null,
                        Modifier.top { lerp(onRemote.value, onCard.value, card()) },
                        enter = fadeIn(tween(200)),
                        exit = fadeOut(tween(120)),
                    ) {
                        FavoritesBar(tv, layout.scale, greys, spots, card = card, breath = breath)
                    }
                }
            }
        val title = moving(if (isAlone) layout.videoAlone else layout.video, rest)
        // Right under the line it has the place of what comes there.
        val titleLeft = {
            if (layout.fitsVideo) (1 - typing.value) * (if (isOverDial) 1f else 1 - seek.cover) else 0f
        }
        WhatIsPlaying(
            seek,
            color,
            title,
            layout.seekEnd,
            canPull = canPull,
            held = held,
            card = card,
            titleLeft = titleLeft,
            isCovered = isCovered,
        )
    }

@Composable
private fun Keys(
    scale: Float,
    greys: FadingGreys,
    breath: () -> Float,
    voice: Voice?,
    eclipse: Eclipse,
    actions: RemoteActions,
    hasLowKeys: Boolean,
) {
    fun RowScope.keySize(weight: Float, height: Dp) = Modifier.weight(weight).height(height * scale).breathing(breath)

    @Composable
    fun IconKey(
        @DrawableRes icon: Int,
        iconSize: Dp,
        label: String,
        modifier: Modifier,
        light: ColorProducer = NoColor,
        hold: Hold = Hold.No,
        onKey: (Press) -> Unit,
    ) =
        Key(label, modifier, greys.button, greys.pressed, light = light, hold = hold, onKey = onKey) { pressed ->
            Icon(icon, iconSize, if (pressed) greys.pressedIcon else greys.icon)
        }

    Column(verticalArrangement = Arrangement.spacedBy(Sizes.rowGap * scale)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Sizes.keyGap), Alignment.CenterVertically) {
            val side = keySize(Sizes.BACK_WEIGHT, Sizes.back)
            val home = keySize(Sizes.HOME_WEIGHT, Sizes.home)
            IconKey(R.drawable.back, Sizes.backIcon, stringResource(R.string.key_back), side) {
                actions.onKey(KeyEvent.KEYCODE_BACK, it)
            }
            IconKey(
                R.drawable.home,
                Sizes.homeIcon,
                stringResource(R.string.key_home),
                home,
                greys.homeLight,
                Hold.LongPress,
            ) {
                actions.onKey(KeyEvent.KEYCODE_HOME, it)
            }
            // Works as the finger lands, so that it can be tapped or held while talking.
            VoiceKey(side, greys, voice, eclipse, actions.onVoice)
        }
        LowKeys(hasLowKeys) {
            val low = keySize(1f, Sizes.lowKey)
            IconKey(R.drawable.keyboard, Sizes.lowIcon, stringResource(R.string.keyboard), low) { actions.onKeyboard() }
            IconKey(R.drawable.apps, Sizes.lowIcon, stringResource(R.string.apps), low) { actions.onApps() }
        }
    }
}

/** They fade when the favorites bar comes or goes. */
@Composable
private fun LowKeys(areThere: Boolean, keys: @Composable RowScope.() -> Unit) =
    AnimatedVisibility(areThere, enter = fadeIn(tween(200)), exit = fadeOut(tween(120))) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Sizes.keyGap), content = keys)
    }
