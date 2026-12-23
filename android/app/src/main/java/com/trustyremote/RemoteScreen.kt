package com.trustyremote

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.min
import com.trustyremote.protocol.Press
import com.trustyremote.protocol.Status

/** Android's numbers for the keys. */
private object Code {
    const val HOME = 3
    const val BACK = 4
    const val UP = 19
    const val DOWN = 20
    const val LEFT = 21
    const val RIGHT = 22
    const val SELECT = 23
    const val VOLUME_UP = 24
    const val VOLUME_DOWN = 25
    const val PLAY_PAUSE = 85
    const val MUTE = 164
}

private fun corners(topStart: Boolean, topEnd: Boolean, bottomEnd: Boolean, bottomStart: Boolean): Shape {
    fun size(outer: Boolean) = if (outer) Sizes.outerCorner else Sizes.innerCorner
    return RoundedCornerShape(size(topStart), size(topEnd), size(bottomEnd), size(bottomStart))
}

/** The shape of row [i] of [count] rows that together look like one block. */
private fun rowShape(i: Int, count: Int) =
    (i == 0).let { first -> (i == count - 1).let { corners(first, first, it, it) } }

@Composable
fun Words(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) =
    BasicText(text, modifier, style.copy(color = color), maxLines = 1, overflow = TextOverflow.Ellipsis)

@Composable
private fun Status.word() =
    when (this) {
        Status.Connected -> null
        Status.Reconnecting -> stringResource(R.string.reconnecting)
        Status.Off -> stringResource(R.string.off)
        Status.NotPaired -> stringResource(R.string.pair_again)
    }

@Composable
fun RemoteScreen(remotes: Remotes) {
    val tvs by remotes.tvs.collectAsState()
    val current by remotes.current.collectAsState()
    val adding by remotes.adding.collectAsState()
    var listOpen by rememberSaveable { mutableStateOf(false) }
    val status = current?.connection?.status?.collectAsState()?.value

    BackHandler(listOpen) { listOpen = false }
    BackHandler(adding != null) { remotes.stopAdding() }

    CompositionLocalProvider(LocalLook provides lookOfThePhone()) {
        val look = LocalLook.current
        Box(Modifier.fillMaxSize().background(look.screen), Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = Sizes.widest)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(start = Sizes.side, end = Sizes.side, top = Sizes.top, bottom = Sizes.side),
            ) {
                Head(
                    name = current?.name ?: stringResource(R.string.add_tv),
                    word = status?.word(),
                    open = listOpen,
                    powerLit = status == Status.Off,
                    powerWorks = status == Status.Connected || status == Status.Off,
                    onAdd = {
                        listOpen = false
                        remotes.startAdding()
                    },
                    onPick = { if (tvs.isEmpty()) remotes.startAdding() else listOpen = !listOpen },
                    onPower = { remotes.current.value?.connection?.power() },
                )
                Box(Modifier.weight(1f)) {
                    Remote(status) { code, press -> remotes.current.value?.connection?.press(code, press) }
                    if (listOpen)
                        TvList(tvs, current, onClose = { listOpen = false }) {
                            remotes.choose(it)
                            listOpen = false
                        }
                }
                Spacer(Modifier.height(Sizes.side + Sizes.button)) // the row for Apps
            }
            adding?.let { AddSheet(it, tvs, remotes) }
        }
    }
}

/** Add, the TV, Power. */
@Composable
private fun Head(
    name: String,
    word: String?,
    open: Boolean,
    powerLit: Boolean,
    powerWorks: Boolean,
    onAdd: () -> Unit,
    onPick: () -> Unit,
    onPower: () -> Unit,
) {
    val look = LocalLook.current
    Row(horizontalArrangement = Arrangement.spacedBy(Sizes.gap), verticalAlignment = Alignment.CenterVertically) {
        Key(stringResource(R.string.add_tv), CircleShape, look.pill, Modifier.size(Sizes.button), onKey = { onAdd() }) {
            Icon(Icons.Add, Sizes.topIcon, look.ink)
        }
        Key(
            listOfNotNull(name, word).joinToString(),
            RoundedCornerShape(Sizes.outerCorner),
            look.pill,
            Modifier.weight(1f).heightIn(min = Sizes.button),
            onKey = { onPick() },
        ) {
            Column(
                Modifier.padding(horizontal = Sizes.besideName, vertical = Sizes.aboveName),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Words(name, Type.tvName, look.ink)
                if (word != null) Words(word, Type.tvState, look.quiet)
            }
            Icon(
                Icons.Open,
                Sizes.openIcon,
                look.quiet,
                Modifier.align(Alignment.CenterEnd).padding(end = Sizes.side).size(Sizes.openIcon).graphicsLayer {
                    rotationZ = if (open) 180f else 0f
                },
            )
        }
        Key(
            stringResource(R.string.power),
            CircleShape,
            if (powerLit) look.chosen else look.pill,
            Modifier.size(Sizes.button),
            onKey = { onPower() },
        ) {
            Icon(
                Icons.Power,
                Sizes.topIcon,
                if (powerLit) look.onChosen else if (powerWorks) look.ink else look.waiting,
            )
        }
    }
}

/** The D-pad and the keys. On a low screen the gaps shrink first, then the keys, then the D-pad. */
@Composable
private fun Remote(status: Status?, onKey: (Int, Press) -> Unit) =
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val keys = (maxHeight - maxWidth - Sizes.aroundDial).coerceIn(Sizes.lowestKeys, Sizes.highestKeys)
        val dial = min(maxWidth, maxHeight - keys - Sizes.aroundDial)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { Dial(dial, status, onKey) }
            KeyBlock(status, Modifier.height(keys), onKey)
        }
    }

@Composable
private fun Dial(size: Dp, status: Status?, onKey: (Int, Press) -> Unit) {
    val look = LocalLook.current
    val color = if (status == Status.Connected) look.ink else look.waiting
    val unit = size / DialParts.WIDTH
    var touched by remember { mutableStateOf<Offset?>(null) }
    var lastTouched by remember { mutableStateOf(Offset.Zero) }

    Box(
        Modifier.size(size)
            .surface(CircleShape, look.dial, look.topEdge)
            .glow(touched != null, look.glow, lastTouched, radius = .48f),
    ) {
        @Composable
        fun Arrow(label: String, code: Int, icon: ImageVector, at: Alignment, shape: Shape, glowAt: Offset) {
            val tall = at == Alignment.CenterStart || at == Alignment.CenterEnd
            Box(
                Modifier.align(at)
                    .then(if (tall) Modifier.fillMaxHeight().size(size / 2, size) else Modifier.size(size, size / 2))
                    .clip(shape)
                    .touch(Hold.Repeat, { touched = if (it) glowAt.also { p -> lastTouched = p } else null }) {
                        onKey(code, it)
                    },
            ) {
                // The four touch areas overlap as rectangles, so only the arrow itself is what a screen reader finds.
                Box(
                    Modifier.align(at)
                        .padding(unit * (DialParts.ARROW_TO_EDGE - DialParts.ARROW_SPOKEN))
                        .spoken(label) { onKey(code, it) }
                        .padding(unit * DialParts.ARROW_SPOKEN),
                ) {
                    Icon(icon, unit * DialParts.ARROW, color)
                }
            }
        }
        Arrow(stringResource(R.string.up), Code.UP, Icons.Up, Alignment.TopCenter, UpPart, Offset(.5f, .03f))
        Arrow(stringResource(R.string.down), Code.DOWN, Icons.Down, Alignment.BottomCenter, DownPart, Offset(.5f, .97f))
        Arrow(stringResource(R.string.left), Code.LEFT, Icons.Left, Alignment.CenterStart, LeftPart, Offset(.03f, .5f))
        Arrow(
            stringResource(R.string.right),
            Code.RIGHT,
            Icons.Right,
            Alignment.CenterEnd,
            RightPart,
            Offset(.97f, .5f),
        )
        Select(unit, status, Modifier.align(Alignment.Center)) { onKey(Code.SELECT, it) }
    }
}

// Each arrow owns a quarter of the D-pad, cut along the diagonals.
private val UpPart = GenericShape { s, _ ->
    moveTo(0f, 0f)
    lineTo(s.width, 0f)
    lineTo(s.width / 2, s.height)
    close()
}
private val DownPart = GenericShape { s, _ ->
    moveTo(0f, s.height)
    lineTo(s.width, s.height)
    lineTo(s.width / 2, 0f)
    close()
}
private val LeftPart = GenericShape { s, _ ->
    moveTo(0f, 0f)
    lineTo(0f, s.height)
    lineTo(s.width, s.height / 2)
    close()
}
private val RightPart = GenericShape { s, _ ->
    moveTo(s.width, 0f)
    lineTo(s.width, s.height)
    lineTo(0f, s.height / 2)
    close()
}

/** Lit only while the TV can take a press. The gap round it belongs to it, so a near miss is not an arrow. */
@Composable
private fun Select(unit: Dp, status: Status?, modifier: Modifier, onKey: (Press) -> Unit) {
    val look = LocalLook.current
    var pressed by remember { mutableStateOf(false) }
    val colors =
        when {
            pressed -> look.selectPressed
            status == Status.Connected -> look.select
            else -> look.selectWaiting to look.selectWaiting
        }
    Box(
        modifier
            .size(unit * DialParts.SELECT_WITH_GAP)
            .clip(CircleShape)
            .background(look.screen)
            .spoken(stringResource(R.string.select), onKey)
            .touch(Hold.LongPress, { pressed = it }, onKey),
        Alignment.Center,
    ) {
        Box(Modifier.size(unit * DialParts.SELECT).surface(CircleShape, colors, Color.Transparent))
    }
    if (status == Status.Reconnecting) LoadingCircle(unit, modifier)
}

@Composable
private fun LoadingCircle(unit: Dp, modifier: Modifier) {
    val color = LocalLook.current.loading
    val turn by
        rememberInfiniteTransition(label = "loading")
            .animateFloat(0f, 360f, infiniteRepeatable(tween(1_500, easing = LinearEasing)), label = "turn")
    Box(
        modifier
            .size(unit * DialParts.LOADING)
            .graphicsLayer { rotationZ = turn }
            .drawBehind {
                val width = (unit * DialParts.LOADING_LINE).toPx()
                drawArc(
                    Brush.sweepGradient(.55f to Color.Transparent, 1f to color),
                    startAngle = 198f,
                    sweepAngle = 162f,
                    useCenter = false,
                    topLeft = Offset(width / 2, width / 2),
                    size = Size(this.size.width - width, this.size.height - width),
                    style = Stroke(width),
                )
            },
    )
}

@Composable
private fun KeyBlock(status: Status?, modifier: Modifier, onKey: (Int, Press) -> Unit) {
    val look = LocalLook.current
    val color = if (status == Status.Connected) look.ink else look.waiting
    val upper = look.key.part(0f, .48f)
    val lower = look.key.part(.52f, 1f)

    @Composable
    fun RowScope.One(
        label: String,
        code: Int,
        icon: ImageVector,
        shape: Shape,
        colors: Pair<Color, Color>,
        hold: Hold = Hold.No,
    ) =
        Key(label, shape, colors, Modifier.weight(1f).fillMaxHeight(), hold, { onKey(code, it) }) {
            Icon(icon, Sizes.keyIcon, color)
        }

    Row(modifier.fillMaxWidth(), Arrangement.spacedBy(Sizes.gap)) {
        Column(Modifier.weight(2f), Arrangement.spacedBy(Sizes.gap)) {
            Row(Modifier.weight(1f), Arrangement.spacedBy(Sizes.gap)) {
                One(
                    stringResource(R.string.back),
                    Code.BACK,
                    Icons.Back,
                    corners(true, false, false, false),
                    upper,
                    Hold.LongPress,
                )
                One(
                    stringResource(R.string.play_pause),
                    Code.PLAY_PAUSE,
                    Icons.PlayPause,
                    corners(false, false, false, false),
                    upper,
                )
            }
            Row(Modifier.weight(1f), Arrangement.spacedBy(Sizes.gap)) {
                One(
                    stringResource(R.string.home),
                    Code.HOME,
                    Icons.Home,
                    corners(false, false, false, true),
                    lower,
                    Hold.LongPress,
                )
                One(stringResource(R.string.mute), Code.MUTE, Icons.Mute, corners(false, false, false, false), lower)
            }
        }
        Volume(color, Modifier.weight(1f), onKey)
    }
}

@Composable
private fun Volume(color: Color, modifier: Modifier, onKey: (Int, Press) -> Unit) {
    val look = LocalLook.current
    var touched by remember { mutableIntStateOf(0) }
    var end by remember { mutableFloatStateOf(0f) }
    Column(
        modifier
            .fillMaxHeight()
            .surface(corners(false, true, true, false), look.key, look.topEdge)
            .glow(touched != 0, look.glow, Offset(.5f, end), radius = .58f),
    ) {
        @Composable
        fun Half(label: String, code: Int, icon: ImageVector, at: Float) =
            Box(
                Modifier.weight(1f)
                    .fillMaxWidth()
                    .spoken(label) { onKey(code, it) }
                    .touch(
                        Hold.Repeat,
                        {
                            if (it) end = at
                            touched += if (it) 1 else -1
                        },
                    ) {
                        onKey(code, it)
                    },
                Alignment.Center,
            ) {
                Icon(icon, Sizes.volumeIcon, color)
            }
        Half(stringResource(R.string.volume_up), Code.VOLUME_UP, Icons.VolumeUp, 0f)
        Half(stringResource(R.string.volume_down), Code.VOLUME_DOWN, Icons.VolumeDown, 1f)
    }
}

/** Covers what is under an open list. A touch closes the list and does nothing else. */
@Composable
private fun Shade(onClose: () -> Unit) =
    Box(
        Modifier.fillMaxSize().background(LocalLook.current.screen.copy(alpha = .76f)).pointerInput(Unit) {
            detectTapGestures { onClose() }
        },
    )

@Composable
private fun TvList(tvs: List<Tv>, current: Tv?, onClose: () -> Unit, onPick: (Tv) -> Unit) {
    val look = LocalLook.current
    Shade(onClose)
    LazyColumn(
        Modifier.background(
            look.screen,
            RoundedCornerShape(bottomStart = Sizes.sheetCorner, bottomEnd = Sizes.sheetCorner),
        ),
        contentPadding = PaddingValues(top = Sizes.gap, bottom = Sizes.gap),
        verticalArrangement = Arrangement.spacedBy(Sizes.rowGap),
    ) {
        itemsIndexed(tvs) { i, tv ->
            val status by tv.connection.status.collectAsState()
            val on = tv === current
            Key(
                listOfNotNull(tv.name, status.word()).joinToString(),
                rowShape(i, tvs.size),
                if (on) look.chosen else look.key,
                Modifier.fillMaxWidth().heightIn(min = Sizes.row),
                onKey = { onPick(tv) },
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = Sizes.rowText),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Words(tv.name, Type.tvName, if (on) look.onChosen else look.ink, Modifier.weight(1f))
                    status.word()?.let { Words(it, Type.tvStateInList, if (on) look.onChosen else look.quiet) }
                }
            }
        }
    }
}

@Composable
private fun SheetTitle(text: String) =
    Words(
        text,
        Type.button,
        LocalLook.current.quiet,
        Modifier.padding(start = Sizes.sheetTextSide, end = Sizes.sheetTextSide, bottom = Sizes.sheetText),
    )

/** Choosing a TV on this Wi-Fi, then typing the code it shows. */
@Composable
private fun AddSheet(step: Adding, tvs: List<Tv>, remotes: Remotes) {
    val look = LocalLook.current
    Shade(remotes::stopAdding)
    Box(Modifier.fillMaxSize(), Alignment.BottomCenter) {
        val shape = RoundedCornerShape(topStart = Sizes.sheetCorner, topEnd = Sizes.sheetCorner)
        Column(
            Modifier.widthIn(max = Sizes.widest)
                .fillMaxWidth()
                .surface(shape, look.sheet to look.sheet, look.sheetEdge)
                .pointerInput(Unit) { detectTapGestures {} } // a touch between the buttons does not close the sheet
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                .padding(start = Sizes.side, end = Sizes.side, top = Sizes.sheetTop, bottom = Sizes.side),
        ) {
            when (step) {
                is Adding.Choosing -> Found(step, tvs, remotes::pair)
                is Adding.Typing -> CodePad(step, remotes)
            }
            Spacer(Modifier.height(Sizes.sheetTop))
            val cancel = stringResource(R.string.cancel)
            Key(
                cancel,
                RoundedCornerShape(Sizes.outerCorner),
                look.key,
                Modifier.fillMaxWidth().height(Sizes.button),
                onKey = { remotes.stopAdding() },
            ) {
                Words(cancel, Type.button, look.ink)
            }
        }
    }
}

@Composable
private fun Found(step: Adding.Choosing, tvs: List<Tv>, onPick: (FoundTv) -> Unit) {
    val look = LocalLook.current
    val known = tvs.filter { it.connection.status.collectAsState().value != Status.NotPaired }
    val found = step.found.filter { tv -> known.none { it.saved.looksLike(tv) } }
    val said =
        when (val problem = step.problem) {
            null -> stringResource(R.string.on_this_wifi)
            else ->
                if (problem.tooManyAttempts) stringResource(R.string.too_many_attempts)
                else stringResource(R.string.not_answering, problem.tv)
        }
    SheetTitle(said)
    Column(verticalArrangement = Arrangement.spacedBy(Sizes.rowGap)) {
        found.forEachIndexed { i, tv ->
            Key(
                tv.name,
                rowShape(i, found.size),
                look.key,
                Modifier.fillMaxWidth().heightIn(min = Sizes.row),
                onKey = { onPick(tv) },
            ) {
                Words(
                    tv.name,
                    Type.button,
                    look.ink,
                    Modifier.align(Alignment.CenterStart).padding(horizontal = Sizes.rowText),
                )
            }
        }
        if (found.isEmpty())
            Box(Modifier.fillMaxWidth().height(Sizes.row), Alignment.Center) {
                LoadingCircle(Sizes.sheetLoading / DialParts.LOADING, Modifier)
            }
    }
}

@Composable
private fun CodePad(step: Adding.Typing, remotes: Remotes) {
    val look = LocalLook.current
    val inner = RoundedCornerShape(Sizes.innerCorner)
    val said =
        if (step.wrong) stringResource(R.string.wrong_code) else stringResource(R.string.enter_code, step.tv.name)
    SheetTitle(said)
    Row(horizontalArrangement = Arrangement.spacedBy(Sizes.rowGap)) {
        repeat(CODE_LENGTH) { i ->
            val next = step.ready && i == step.code.length
            Box(
                Modifier.weight(1f)
                    .height(Sizes.button)
                    .background(look.screen, inner)
                    .border(
                        if (next) Sizes.codeEdgeNext else Sizes.codeEdge,
                        if (next) look.quiet else look.sheetEdge,
                        inner,
                    ),
                Alignment.Center,
            ) {
                step.code.getOrNull(i)?.let { Words(it.toString(), Type.code, look.ink) }
            }
        }
    }
    Spacer(Modifier.height(Sizes.sheetText))
    BoxWithConstraints {
        val key = Modifier.size((maxWidth - Sizes.rowGap * 5) / 6, Sizes.button)
        Column(verticalArrangement = Arrangement.spacedBy(Sizes.rowGap)) {
            for (row in listOf("123456", "7890AB", "CDEF")) Row(
                horizontalArrangement = Arrangement.spacedBy(Sizes.rowGap),
            ) {
                for (letter in row) Key(letter.toString(), inner, look.key, key, onKey = { remotes.type(letter) }) {
                    Words(letter.toString(), Type.codeKey, look.ink)
                }
                if (row.length < 6)
                    Key(
                        stringResource(R.string.erase),
                        inner,
                        look.key,
                        Modifier.weight(1f).height(Sizes.button),
                        onKey = { remotes.erase() },
                    ) {
                        Icon(Icons.Erase, Sizes.eraseIcon, look.ink)
                    }
            }
        }
    }
}
