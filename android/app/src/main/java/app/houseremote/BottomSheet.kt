package app.houseremote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Comes from the bottom for a code, the apps, a TV that cannot be reached, the settings of a remote or one of its
 * places. It stays when one follows another, and under a question. [onBeside] is told where the screen was touched
 * beside it, and [onHeight] how much of the screen's height it covers.
 */
@Composable
fun BottomSheet(
    open: Panel?,
    remotes: Remotes,
    onBeside: (Offset) -> Unit,
    onHeight: (Float) -> Unit,
) {
    val beside by rememberUpdatedState(onBeside)
    val under = open.underQuestion
    val isHere = under is Panel.Code || under is Panel.Apps || under is Panel.Away || under.isAboutCard
    val panel = under.takeIf { isHere }
    var last by remember { mutableStateOf(panel) }
    if (panel != null) last = panel // what is on the sheet while it slides away
    AnimatedVisibility(
        panel != null,
        enter = fadeIn(tween(100)) + slideInVertically(tween(400, easing = Settle)) { it },
        exit = fadeOut(tween(200)) + slideOutVertically(tween(200)) { it },
    ) {
        BoxWithConstraints(
            Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { beside(it) } },
            Alignment.BottomCenter,
        ) {
            val screen = constraints.maxHeight.toFloat()
            val shown = last
            val highest = maxHeight * Sizes.HIGHEST_SHEET
            // The list of TVs stands at a row that is somewhere else in a window of another size, so it closes then.
            val question = remember(shown?.javaClass, shown.place, constraints) { TvQuestion() }
            val isCovered =
                question.asked != null ||
                    open is Panel.AddHouseTvApps ||
                    (shown as? Panel.RemoteSettings)?.asksToMove == true

            @Composable
            fun Sheet(spoken: String, highest: Dp = Dp.Infinity, content: @Composable ColumnScope.() -> Unit) =
                Sheet(spoken, highest, remotes::closePanel, { onHeight(it / screen) }, isCovered, content)

            CardsUnder(question)
            when (shown) {
                is Panel.Code -> Sheet(stringResource(R.string.enter_code)) { Scrolling { CodeEntry(shown, remotes) } }
                is Panel.Apps -> {
                    val name = if (shown.place is Place.OnBar) R.string.favorites_bar else R.string.apps
                    Sheet(stringResource(name), highest) {
                        when (shown.place) {
                            null -> AppTiles(shown, remotes)
                            is Place.InSpot -> AppsForSpot(shown, shown.place, remotes, question)
                            is Place.OnBar -> KeyList(shown.place, remotes, shown)
                        }
                    }
                }
                is Panel.Away ->
                    Sheet("${shown.tv.name}. ${stringResource(R.string.away)}") { SwitchAnyway(shown.tv, remotes) }
                is Panel.RemoteSettings ->
                    Sheet(stringResource(R.string.remote_settings, shown.tv.name)) {
                        Scrolling { RemoteSettings(shown.tv, remotes) }
                    }
                is Panel.Keys -> Sheet(shown.place.title(), highest) { KeyList(shown.place, remotes) }
                is Panel.SpotKeys ->
                    Sheet(shown.place.title()) { Scrolling { SpotKeys(shown.place, remotes, question) } }
                else -> {}
            }
            // A window of another size starts the list anew. If it faded out instead, it would keep a row that can lie
            // below the new window, and that gives a padding less than zero, which crashes the app.
            key(constraints) { WhichTv(question, (shown as? Panel.Apps)?.tv, remotes) }
            NoTouchWhileMoving()
        }
    }
}

/** Lies over what comes and goes. While that moves, a second touch is still meant for what was there before. */
@Composable
fun AnimatedVisibilityScope.NoTouchWhileMoving() {
    if (transition.isRunning) Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures {} })
}

/**
 * [spoken] is what a screen reader says when it opens. What [isCovered] cannot be touched, so a screen reader leaves it
 * out.
 */
@Composable
private fun Sheet(
    spoken: String,
    highest: Dp,
    close: () -> Unit,
    onHeight: (Int) -> Unit,
    isCovered: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    val look = LocalLook.current
    val enough = with(LocalDensity.current) { Sizes.pullToClose.toPx() }
    val scope = rememberCoroutineScope()
    val pull = remember { Pull(scope, enough, close) }
    Column(
        Modifier.widthIn(max = Sizes.widest)
            .fillMaxWidth()
            .atMost(highest)
            .onSizeChanged { onHeight(it.height) }
            .then(if (isCovered) Modifier.clearAndSetSemantics {} else Modifier.semantics { paneTitle = spoken })
            .graphicsLayer { translationY = pull.down }
            .background(look.sheet, RoundedCornerShape(topStart = Sizes.sheetCorner, topEnd = Sizes.sheetCorner))
            .pointerInput(Unit) { detectTapGestures {} } // a touch between the keys does not close the sheet
            .nestedScroll(pull)
            .draggable(rememberDraggableState(pull::by), Orientation.Vertical, onDragStopped = { pull.letGo() })
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .padding(horizontal = Sizes.sheetSide, vertical = Sizes.edge),
    ) {
        Box(
            Modifier.align(Alignment.CenterHorizontally)
                .size(Sizes.gripWidth, Sizes.grip)
                .background(look.pressed, CircleShape),
        )
        Spacer(Modifier.height(Sizes.underGrip))
        content()
    }
}

/** What a low window has no room for can be scrolled to. */
@Composable
private fun ColumnScope.Scrolling(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), content = content)

/**
 * On a low screen the phone's keyboard would leave nothing of the sheet, which then goes higher up over it. It never
 * goes under the status bar.
 */
@Composable
private fun Modifier.atMost(highest: Dp): Modifier {
    val keyboard = WindowInsets.ime
    val top = WindowInsets.safeDrawing
    return layout { measurable, constraints ->
        val covered = keyboard.getBottom(this)
        val room = constraints.maxHeight - top.getTop(this)
        val overKeyboard = if (covered > 0) covered + Sizes.overKeyboard.roundToPx() else 0
        val most = maxOf(highest.roundToPx(), overKeyboard).coerceAtMost(room)
        val sheet = measurable.measure(constraints.copy(minHeight = 0, maxHeight = most))
        layout(sheet.width, sheet.height) { sheet.place(0, 0) }
    }
}

/** Pulling the sheet down, also by what scrolls on it once that is at its top. Pulled [enough], it closes. */
class Pull(private val scope: CoroutineScope, private val enough: Float, private val close: () -> Unit) :
    NestedScrollConnection {

    /** How far down the sheet is. */
    var down by mutableFloatStateOf(0f)
        private set

    private var wayBack: Job? = null

    /** Counts at once, because the finger can lift right after it. */
    fun by(distance: Float) {
        wayBack?.cancel()
        down = (down + distance).coerceAtLeast(0f)
    }

    fun letGo() {
        wayBack?.cancel()
        if (down > enough) return close()
        wayBack = scope.launch { animate(down, 0f) { now, _ -> down = now } }
    }

    /** A sheet that is pulled down goes back up before anything scrolls. */
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (available.y >= 0 || down == 0f) return Offset.Zero
        by(available.y)
        return available
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (available.y <= 0 || source != NestedScrollSource.UserInput) return Offset.Zero
        by(available.y)
        return available
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (down == 0f) return Velocity.Zero
        letGo()
        return available
    }
}
