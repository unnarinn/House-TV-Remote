package app.houseremote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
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
import kotlinx.coroutines.launch

/**
 * Comes from the bottom for a code, the apps, Google Play, a TV that cannot be reached, the settings of a remote or one
 * of its places. It stays when one follows another. [onBeside] is told where the screen was touched beside it, and
 * [onHeight] how much of the screen's height it covers.
 */
@Composable
fun BottomSheet(
    open: Panel?,
    tint: Color,
    remotes: Remotes,
    onBeside: (Offset) -> Unit,
    onHeight: (Float) -> Unit,
) {
    val beside by rememberUpdatedState(onBeside)
    val isHere =
        open is Panel.Code || open is Panel.Apps || open is Panel.PlaySearch || open is Panel.Away || open.isAboutCard
    val panel = open.takeIf { isHere }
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
            val isPage = shown is Panel.PlaySearch
            val most = if (isPage) Sizes.HIGHEST_PAGE else Sizes.HIGHEST_SHEET
            val part by animateFloatAsState(most, tween(250, easing = Settle), label = "highest")
            val highest = maxHeight * part
            val question = remember(shown?.javaClass, shown.place) { TvQuestion() }
            val isCovered = question.asked != null || (shown as? Panel.RemoteSettings)?.asksToMove == true

            @Composable
            fun Sheet(spoken: String, highest: Dp = Dp.Infinity, content: @Composable ColumnScope.() -> Unit) =
                Sheet(
                    spoken,
                    highest,
                    isPage,
                    remotes::closePanel,
                    // The cards stay where they are when it goes up for a page, and while a list comes down from one.
                    {
                        val height = it / screen
                        if (!isPage) onHeight(if (part == most) height else minOf(height, most))
                    },
                    isCovered,
                    content,
                )

            CardsUnder(question)
            when (shown) {
                is Panel.Code -> Sheet(stringResource(R.string.enter_code)) { CodeEntry(shown, tint, remotes) }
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
                is Panel.PlaySearch ->
                    Sheet(stringResource(R.string.search_google_play), highest) { PlaySearch(shown, remotes) }
                is Panel.Away ->
                    Sheet("${shown.tv.name}. ${stringResource(R.string.away)}") { SwitchAnyway(shown.tv, remotes) }
                is Panel.RemoteSettings ->
                    Sheet(stringResource(R.string.remote_settings, shown.tv.name)) {
                        RemoteSettings(shown.tv, remotes)
                    }
                is Panel.Keys -> Sheet(shown.place.title(), highest) { KeyList(shown.place, remotes) }
                is Panel.InSpot -> Sheet(shown.place.title()) { InSpot(shown.place, remotes, question) }
                else -> {}
            }
            WhichTv(question, (shown as? Panel.Apps)?.tv, remotes)
            // While it moves, a second touch is still meant for what was there before.
            if (transition.isRunning) Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures {} })
        }
    }
}

/**
 * [spoken] is what a screen reader says when it opens. A page from elsewhere goes to the edges of the sheet, because it
 * has room on its sides already: [isPage]. What [isCovered] cannot be touched, so a screen reader leaves it out.
 */
@Composable
private fun Sheet(
    spoken: String,
    highest: Dp,
    isPage: Boolean,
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
            .graphicsLayer { translationY = pull.down.value }
            .background(
                if (isPage) look.page else look.sheet,
                RoundedCornerShape(topStart = Sizes.sheetCorner, topEnd = Sizes.sheetCorner),
            )
            .pointerInput(Unit) { detectTapGestures {} } // a touch between the keys does not close the sheet
            .nestedScroll(pull)
            .draggable(rememberDraggableState(pull::by), Orientation.Vertical, onDragStopped = { pull.letGo() })
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .padding(top = Sizes.edge)
            .then(
                if (isPage) Modifier else Modifier.padding(horizontal = Sizes.sheetSide).padding(bottom = Sizes.edge),
            ),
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

/** On a low screen the phone's keyboard would leave nothing of the sheet, which then goes higher up over it. */
@Composable
private fun Modifier.atMost(highest: Dp): Modifier {
    val keyboard = WindowInsets.ime
    val top = WindowInsets.safeDrawing
    return layout { measurable, constraints ->
        val covered = keyboard.getBottom(this)
        val room = constraints.maxHeight - top.getTop(this)
        val overKeyboard = if (covered > 0) minOf(covered + Sizes.overKeyboard.roundToPx(), room) else 0
        val most = maxOf(highest.roundToPx(), overKeyboard).coerceAtMost(constraints.maxHeight)
        val sheet = measurable.measure(constraints.copy(minHeight = 0, maxHeight = most))
        layout(sheet.width, sheet.height) { sheet.place(0, 0) }
    }
}

/** Pulling the sheet down, also by what scrolls on it once that is at its top. Pulled [enough], it closes. */
private class Pull(private val scope: CoroutineScope, private val enough: Float, private val close: () -> Unit) :
    NestedScrollConnection {

    val down = Animatable(0f)

    fun by(distance: Float) {
        scope.launch { down.snapTo((down.value + distance).coerceAtLeast(0f)) }
    }

    suspend fun letGo() {
        if (down.value > enough) close() else down.animateTo(0f)
    }

    /** A sheet that is pulled down goes back up before anything scrolls. */
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (available.y >= 0 || down.value == 0f) return Offset.Zero
        by(available.y)
        return available
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (available.y <= 0 || source != NestedScrollSource.UserInput) return Offset.Zero
        by(available.y)
        return available
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (down.value == 0f) return Velocity.Zero
        letGo()
        return available
    }
}
