package app.houseremote

import android.animation.ValueAnimator
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.houseremote.protocol.Press
import app.houseremote.protocol.Status

private val OUTSIDE = Sizes.menuCorner
private val INSIDE = Sizes.menuInnerCorner

/**
 * All TVs: the paired ones, then those that can be added. A touch beside it closes it and does nothing else.
 * [onPressed] is told whether a finger is on a paired one.
 */
@Composable
fun TvMenu(remotes: Remotes, open: Boolean, modifier: Modifier = Modifier, onPressed: (Boolean) -> Unit) {
    AnimatedVisibility(open, Modifier.fillMaxSize(), enter = menuEnter(isAbove = false), exit = MenuExit) {
        Box(
            Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { remotes.closePanel() } },
            Alignment.TopCenter,
        ) {
            Column(
                modifier
                    .padding(start = Sizes.menuSide, end = Sizes.menuSide, bottom = Sizes.menuBelow)
                    // One shadow for both blocks, and outside what scrolls, because that cuts off what sticks out.
                    .menuShadow(LocalLook.current, RoundedCornerShape(OUTSIDE))
                    .stopsTouches() // a touch between the rows does not close the menu
                    .verticalScroll(rememberScrollState()),
            ) {
                Rows(remotes, onPressed)
            }
        }
    }
}

/** The menu, and the list of TVs over a sheet, grow out of what was touched. They stand under that unless [isAbove]. */
@Composable
fun menuEnter(isAbove: Boolean): EnterTransition {
    val rise = with(LocalDensity.current) { Sizes.menuRise.roundToPx() } * if (isAbove) 1 else -1
    val from = TransformOrigin(.5f, if (isAbove) .9f else .1f)
    return fadeIn(tween(200)) +
        scaleIn(tween(400, easing = Settle), .94f, from) +
        slideInVertically(tween(400, easing = Settle)) { rise }
}

/** Quick, because nothing under the menu can be touched until it is gone. */
val MenuExit = fadeOut(tween(100))

/** Only the light look has one. */
fun Modifier.menuShadow(look: Look, shape: Shape) =
    if (look.menuShadow != null) dropShadow(shape, look.menuShadow) else this

@Composable
private fun ColumnScope.Rows(remotes: Remotes, onPressed: (Boolean) -> Unit) {
    val look = LocalLook.current
    val tvs by remotes.tvs.collectAsStateWithLifecycle()
    val current by remotes.current.collectAsStateWithLifecycle()
    val found by remotes.found.collectAsStateWithLifecycle()
    val problem = (remotes.panel.collectAsStateWithLifecycle().value as? Panel.Menu)?.problem
    val new = found.filter { one -> tvs.none { it.saved.looksLike(one) } }
    val newShown = new.isNotEmpty() || tvs.isEmpty()
    val last = lastOf(new.takeIf { newShown }).orEmpty() // what is in their block while it folds up
    val wrong = problem?.let {
        stringResource(
            when (it.reason) {
                PairingProblem.NotAnswering -> R.string.not_answering
                PairingProblem.TooManyAttempts -> R.string.too_many_attempts
                PairingProblem.NoFreeStorage -> R.string.no_free_storage
            },
        )
    }

    if (tvs.isNotEmpty())
        Block(top = OUTSIDE, bottom = if (newShown) INSIDE else OUTSIDE) {
            for (tv in tvs) {
                val status by tv.connection.status.collectKeyed()
                val color = look.of(tv.saved).plain
                val held = look.of(tv.saved).held
                val under = if (problem != null && tv.isMeantBy(problem.tv)) wrong else status.word()
                TvRow(
                    name = tv.name,
                    under = under,
                    label = listOfNotNull(tv.name, under).joinToString(),
                    icon = R.drawable.tv,
                    iconColor = if (status == Status.Connected) color else look.waiting,
                    tick = if (tv === current) color else null,
                    held = held,
                    onPressed = onPressed,
                    onHold = { remotes.zoomOut(tv) },
                ) {
                    if (status == Status.NotPaired) {
                        remotes.pair(tv.toPair())
                    } else {
                        remotes.choose(tv)
                        remotes.closePanel()
                    }
                }
            }
        }
    AnimatedVisibility(newShown, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
        val top = if (tvs.isEmpty()) OUTSIDE else INSIDE
        Column {
            if (tvs.isNotEmpty()) Spacer(Modifier.height(Sizes.menuGap))
            Block(top, OUTSIDE, light = look.of(current?.saved).plain.takeIf { last.isNotEmpty() }) {
                for (tv in last) {
                    val under = wrong.takeIf { problem?.tv?.isSame(tv.name, tv.id) == true }
                    TvRow(
                        name = tv.name,
                        under = under,
                        label = listOfNotNull(stringResource(R.string.add, tv.name), under).joinToString(),
                        icon = R.drawable.add,
                        iconColor = look.quiet,
                        tick = null,
                    ) {
                        remotes.pair(tv)
                    }
                }
                if (last.isEmpty()) NoneYet(remotes)
            }
        }
    }
}

/** Stands where the first TV will be, until one is found. */
@Composable
private fun NoneYet(remotes: Remotes) {
    val look = LocalLook.current
    val hasWifi by remotes.hasWifi.collectAsStateWithLifecycle()
    val hasSearchedLong by remotes.hasSearchedLong.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxWidth().heightIn(min = Sizes.row), Alignment.Center) {
        when {
            !hasWifi -> Words(stringResource(R.string.no_wifi), Type.sheetText, { look.quiet })
            hasSearchedLong -> Words(stringResource(R.string.no_tv_found), Type.sheetText, { look.quiet })
            else -> LoadingCircle(Sizes.rowIcon, Sizes.loadingLine, look.ink)
        }
    }
}

/** A part of the menu. [light] is the colour of the light that goes round it. */
@Composable
fun Block(top: Dp, bottom: Dp, light: Color? = null, rows: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(top, top, bottom, bottom)
    Box(Modifier.fillMaxWidth().background(LocalLook.current.menu, shape)) {
        Column(Modifier.padding(Sizes.menuSpace), content = rows)
        if (light != null && ValueAnimator.areAnimatorsEnabled()) RoundLight(shape, light, Modifier.matchParentSize())
    }
}

/** [tick] is the colour of the tick of the chosen one. */
@Composable
fun TvRow(
    name: String,
    under: String?,
    label: String,
    @DrawableRes icon: Int,
    iconColor: Color,
    tick: Color?,
    held: Color = Color.Transparent,
    onPressed: (Boolean) -> Unit = {},
    onHold: (() -> Unit)? = null,
    onPick: () -> Unit,
) {
    val look = LocalLook.current
    Key(
        label,
        Modifier.fillMaxWidth().heightIn(min = Sizes.row).semantics { selected = tick != null },
        color = { if (tick != null) look.currentRow else look.pressedRow.copy(alpha = 0f) },
        pressedColor = { look.pressedRow },
        corner = Sizes.rowCorner,
        hold = if (onHold != null) Hold.Open else Hold.No,
        held = held,
        movesAway = onHold != null,
        onPressed = onPressed,
        onKey = { press ->
            when (press) {
                Press.Tap -> onPick()
                Press.Down -> onHold?.invoke()
                Press.Up -> {}
            }
        },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Sizes.rowSide),
            Arrangement.spacedBy(Sizes.rowInnerGap),
            Alignment.CenterVertically,
        ) {
            Icon(icon, Sizes.rowIcon, { iconColor })
            Column(Modifier.weight(1f), Arrangement.spacedBy(Sizes.lineGap)) {
                Words(name, Type.rowName, { look.ink })
                if (under != null) Words(under, Type.state, { look.quiet })
            }
            if (tick != null) Icon(R.drawable.chosen, Sizes.rowIcon, { tick })
        }
    }
}

private const val DOTS = 14
private const val DOT_STRENGTH = .4f

/** How far the dots are apart, as a part of the way round. With their size, the light is a third of the way long. */
private const val BETWEEN = .016f

/** A thin light with soft ends that goes round at one steady speed. It is a row of soft dots seen through the edge. */
@Composable
fun RoundLight(
    shape: Shape,
    color: Color,
    modifier: Modifier,
    line: Dp = Sizes.thinLine,
    dotSize: Dp = Sizes.lightDot,
) {
    val time =
        rememberInfiniteTransition(label = "light")
            .animateFloat(0f, 1f, infiniteRepeatable(tween(6_000, easing = LinearEasing)), label = "time")
    Box(
        modifier
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
                this.shape = shape
                clip = true
            }
            .drawWithCache {
                val width = line.toPx()
                val edge = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
                val way = PathMeasure().apply { setPath(edge, true) }
                val radius = dotSize.toPx() / 2
                val dot =
                    Brush.radialGradient(
                        listOf(color.copy(alpha = DOT_STRENGTH), Color.Transparent),
                        Offset.Zero,
                        radius,
                    )
                val onlyTheEdge = Paint().apply { blendMode = BlendMode.DstIn }
                val edgeLine = Stroke(2 * width) // half of it is outside and cut off
                onDrawBehind {
                    repeat(DOTS) { i ->
                        // Backwards along the edge, because Compose draws that counterclockwise.
                        val at = way.getPosition((1 - time.value + i * BETWEEN) % 1 * way.length)
                        translate(at.x, at.y) { drawCircle(dot, radius, Offset.Zero) }
                    }
                    drawIntoCanvas { canvas ->
                        canvas.saveLayer(size.toRect(), onlyTheEdge)
                        drawPath(edge, Color.Black, style = edgeLine)
                        canvas.restore()
                    }
                }
            },
    )
}
