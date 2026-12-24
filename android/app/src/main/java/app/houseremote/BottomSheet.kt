package app.houseremote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Comes from the bottom for a code, the apps or the settings of a remote. It stays when one follows another. */
@Composable
fun BottomSheet(open: Panel?, tint: Color, remotes: Remotes) {
    val panel = open.takeIf { it is Panel.Code || it is Panel.Apps || it is Panel.RemoteSettings }
    var last by remember { mutableStateOf(panel) }
    if (panel != null) last = panel // what is on the sheet while it slides away
    AnimatedVisibility(
        panel != null,
        enter = fadeIn(tween(100)) + slideInVertically(tween(400, easing = Settle)) { it },
        exit = fadeOut(tween(200)) + slideOutVertically(tween(200)) { it },
    ) {
        BoxWithConstraints(
            Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { remotes.closePanel() } },
            Alignment.BottomCenter,
        ) {
            when (val shown = last) {
                is Panel.Code ->
                    Sheet(stringResource(R.string.enter_code), Dp.Infinity, remotes::closePanel) {
                        CodeEntry(shown, tint, remotes)
                    }
                is Panel.Apps ->
                    Sheet(stringResource(R.string.apps), maxHeight * Sizes.HIGHEST_SHEET, remotes::closePanel) {
                        AppTiles(shown, remotes)
                    }
                is Panel.RemoteSettings ->
                    Sheet(
                        stringResource(R.string.remote_settings, shown.tv.name),
                        Dp.Infinity,
                        remotes::closePanel,
                    ) {
                        RemoteSettings(shown.tv, remotes)
                    }
                else -> {}
            }
            // While it moves, a second touch is still meant for what was there before.
            if (transition.isRunning) Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures {} })
        }
    }
}

/** [spoken] is what a screen reader says when it opens. */
@Composable
private fun Sheet(spoken: String, highest: Dp, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val look = LocalLook.current
    val enough = with(LocalDensity.current) { Sizes.pullToClose.toPx() }
    val scope = rememberCoroutineScope()
    val pull = remember { Pull(scope, enough, close) }
    Column(
        Modifier.widthIn(max = Sizes.widest)
            .fillMaxWidth()
            .heightIn(max = highest)
            .semantics { paneTitle = spoken }
            .graphicsLayer { translationY = pull.down.value }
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
