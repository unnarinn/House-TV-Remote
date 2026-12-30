package app.houseremote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp

/** Round at the two ends of the bar, and nearly square where two places meet. */
private fun barShape(isFirst: Boolean, isLast: Boolean): Shape {
    val start = if (isFirst) Sizes.barCorner else Sizes.innerBarCorner
    val end = if (isLast) Sizes.barCorner else Sizes.innerBarCorner
    return RoundedCornerShape(start, end, end, start)
}

/** The favorites of [tv]'s remote. [scale] is how much of their size the keys of that have. */
@Composable
fun FavoritesBar(tv: Tv, scale: Float, greys: FadingGreys, look: SpotLook, card: () -> Float, breath: () -> Float) {
    val size = tv.saved.favorites.size
    // It shrinks with the bar, but not to less than the icon of a key.
    val appIcon = (Sizes.barAppIcon * scale).coerceAtLeast(Sizes.barIcon)
    Row(
        Modifier.onPlaced { look.places?.barIsAt(it) }.fillMaxWidth().height(Sizes.bar * scale).breathing(breath),
        Arrangement.spacedBy(Sizes.barGap),
    ) {
        for (index in 0 until size) key(tv, index) {
            Favorite(tv, index, barShape(index == 0, index == size - 1), appIcon, greys, look, card)
        }
    }
}

@Composable
private fun RowScope.Favorite(
    tv: Tv,
    index: Int,
    shape: Shape,
    appIcon: Dp,
    greys: FadingGreys,
    bar: SpotLook,
    card: () -> Float,
) {
    val look = LocalLook.current
    val key = tv.saved.favorites.keys[index]
    val plain = look.of(tv.saved).plain
    val isBeingFilled = (bar.filled as? Place.OnBar)?.index == index
    val reach = if (bar.canTouch) Modifier else Modifier.clearAndSetSemantics {}
    val mark =
        when {
            isBeingFilled -> Modifier.border(CardParts.line / CardParts.SIZE, plain, shape)
            key == null -> Modifier.dashes(look.emptySpot, shape, card)
            else -> Modifier
        }
    CompositionLocalProvider(LocalTouch provides bar.canTouch) {
        Key(
            if (key == null) stringResource(R.string.add_key) else key.app?.name ?: stringResource(key.known.name),
            Modifier.weight(1f)
                .fillMaxHeight()
                .onPlaced { bar.places?.favoriteIsAt(index, it) }
                .then(reach)
                .then(mark)
                .clip(shape)
                // On a card, an empty place has only its line.
                .drawBehind { drawRect(greys.button(), alpha = if (key == null) 1 - card() else 1f) },
            { greys.pressedRound().copy(alpha = 0f) },
            greys.pressedRound,
            corner = 0.dp,
            pressedCorner = 0.dp,
            hold = if (bar.isCard || key == null) Hold.No else Spot(key).hold,
            onKey = { bar.onFavorite(tv, index, it) },
        ) { pressed ->
            Box(Modifier.growing(key), Alignment.Center) {
                val color = if (pressed) greys.pressedIcon else greys.icon
                if (key == null) Icon(R.drawable.add, Sizes.emptyBarIcon, { if (isBeingFilled) plain else look.quiet })
                else FavoriteSign(key, tv.saved.favorites.size, appIcon, color, greys.logo)
            }
        }
    }
}

/** The icon of an app, or its name when it has none, and the icon of a key or its sign. */
@Composable
private fun FavoriteSign(key: OwnKey, places: Int, appIcon: Dp, color: ColorProducer, logo: () -> Float) {
    if (key.app != null)
        return AppIcon(key.app.id, appIcon, strength = logo) {
            BarWords(key.app.name, Type.barName(places), color)
        }
    key.known.icon?.let {
        return Icon(it, Sizes.barIcon, color)
    }
    val sign = stringResource(key.known.sign)
    BarWords(sign, Type.barSign(sign), color)
}

/** On more lines and smaller than [style] when it does not fit otherwise. */
@Composable
private fun BarWords(text: String, style: TextStyle, color: ColorProducer) =
    BasicText(
        text,
        Modifier.padding(horizontal = Sizes.besideBarName),
        style.copy(textAlign = TextAlign.Center),
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        color = color,
        autoSize = remember(style) { WholeWords(style.fontSize, Sizes.leastWords) },
    )

/** The biggest size from [most] down to [least] at which the text fits and no word is cut in two. */
private data class WholeWords(val most: TextUnit, val least: Dp) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        var size = most
        while (size.toDp() > least) {
            val lines = performLayout(constraints, text, size)
            val isWhole = (1 until lines.lineCount).all { !text[lines.getLineStart(it) - 1].isLetterOrDigit() }
            if (isWhole && !lines.hasVisualOverflow) return size
            size = (size.value - 1).sp
        }
        return least.toSp()
    }
}

/** The same line as round an empty spot, inside the edge of [shape]. */
private fun Modifier.dashes(color: Color, shape: Shape, strength: () -> Float) = drawBehind {
    val width = Sizes.spotRing.toPx()
    val dashes = PathEffect.dashPathEffect(floatArrayOf(Sizes.spotDash.toPx(), Sizes.betweenDashes.toPx()))
    val inside = shape.createOutline(Size(size.width - width, size.height - width), layoutDirection, this)
    translate(width / 2, width / 2) {
        drawOutline(inside, color, strength(), Stroke(width, cap = StrokeCap.Round, pathEffect = dashes))
    }
}

/** Whether the remote of [tv] has the favorites bar, and under that how big it is and where it stands. */
@Composable
fun BarSettings(tv: Tv, remotes: Remotes) {
    val favorites = tv.saved.favorites
    Column {
        BarSwitch(tv) { if (favorites.isOn) remotes.hideBar(tv) else remotes.showBar(tv) }
        AnimatedVisibility(
            favorites.isOn,
            enter = expandVertically(tween(250, easing = Settle)) + fadeIn(tween(250)),
            exit = shrinkVertically(tween(200)) + fadeOut(tween(120)),
        ) {
            Column(Modifier.padding(top = Sizes.barGap), Arrangement.spacedBy(Sizes.barGap)) {
                val sizes = (FEWEST_FAVORITES..MOST_FAVORITES).toList()
                Choices(tv, sizes, favorites.size, isLast = false, { it.toString() }) {
                    remotes.changeBar(tv) { copy(size = it) }
                }
                val names = BarPlace.entries.associateWith { it.word() }
                Choices(tv, BarPlace.entries, favorites.place, isLast = true, names::getValue) {
                    remotes.changeBar(tv) { copy(place = it) }
                }
            }
        }
    }
}

@Composable
@ReadOnlyComposable
private fun BarPlace.word() =
    stringResource(
        when (this) {
            BarPlace.Bottom -> R.string.bar_bottom
            BarPlace.AboveHome -> R.string.bar_above_home
            BarPlace.AboveDial -> R.string.bar_above_dial
        },
    )

@Composable
private fun BarSwitch(tv: Tv, onTurn: () -> Unit) {
    val look = LocalLook.current
    val isOn = tv.saved.favorites.isOn
    val name = stringResource(R.string.show_favorites_bar)
    val under by animateDpAsState(if (isOn) Sizes.innerBarCorner else Sizes.settingCorner, tween(250), label = "corner")
    val on by animateFloatAsState(if (isOn) 1f else 0f, tween(250, easing = Settle), label = "switch")
    val track by animateColorAsState(if (isOn) look.of(tv.saved).plain else look.pressed, tween(250), label = "track")
    val dot by animateColorAsState(if (isOn) look.sheet else look.quiet, tween(250), label = "dot")
    Key(
        name,
        Modifier.fillMaxWidth()
            .height(Sizes.setting)
            .semantics { toggleableState = ToggleableState(isOn) }
            .graphicsLayer {
                shape = RoundedCornerShape(Sizes.settingCorner, Sizes.settingCorner, under, under)
                clip = true
            },
        { look.raised },
        corner = 0.dp,
        pressedCorner = 0.dp,
        onKey = { onTurn() },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = Sizes.settingSide, end = Sizes.switchEnd),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Words(name, Type.setting, { look.ink }, Modifier.weight(1f))
            Box(
                Modifier.size(Sizes.switchWidth, Sizes.switch).drawBehind {
                    drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2))
                },
                Alignment.CenterStart,
            ) {
                val gap = (Sizes.switch - Sizes.switchDot) / 2
                val end = Sizes.switchWidth - Sizes.switchDot - gap
                Box(
                    Modifier.offset { IntOffset(lerp(gap, end, on).roundToPx(), 0) }
                        .size(Sizes.switchDot)
                        .drawBehind { drawCircle(dot) },
                )
            }
        }
    }
}

/** A row to pick one of [all] from. The [isLast] one has the round corners of the whole block. */
@Composable
private fun <T> Choices(
    tv: Tv,
    all: List<T>,
    chosen: T,
    isLast: Boolean,
    word: (T) -> String,
    onPick: (T) -> Unit,
) {
    val look = LocalLook.current
    val color = look.of(tv.saved)
    Row(horizontalArrangement = Arrangement.spacedBy(Sizes.barGap)) {
        for (each in all) {
            val isChosen = each == chosen
            val start = if (isLast && each == all.first()) Sizes.settingCorner else Sizes.innerBarCorner
            val end = if (isLast && each == all.last()) Sizes.settingCorner else Sizes.innerBarCorner
            val shape = RoundedCornerShape(Sizes.innerBarCorner, Sizes.innerBarCorner, end, start)
            Key(
                word(each),
                Modifier.weight(1f).height(Sizes.choice).semantics { selected = isChosen }.clip(shape),
                { if (isChosen) color.fill else look.raised },
                corner = 0.dp,
                pressedCorner = 0.dp,
                onKey = { onPick(each) },
            ) {
                val style = if (isLast) Type.choice else Type.setting
                Words(word(each), style, { if (isChosen) color.onFill else look.ink }, lines = 2)
            }
        }
    }
}

/** The names with "and" before the last one. */
@Composable
@ReadOnlyComposable
private fun joined(names: List<String>) =
    if (names.size < 2) names.joinToString()
    else stringResource(R.string.and, names.dropLast(1).joinToString(), names.last())

/** Asks whether Keyboard and Apps may replace the keys in their spots on [tv]'s remote. */
@Composable
@ReadOnlyComposable
fun moveQuestion(tv: Tv, remotes: Remotes): Question {
    val replaced = tv.saved.replaced
    val movers = replaced.map { (code, _) -> stringResource(knownKey(code).name) }
    val keys = replaced.flatMap { (_, spot) -> listOfNotNull(spot.press, spot.long) }
    val names = keys.map { it.app?.name ?: stringResource(it.known.name) }
    val text = if (movers.size > 1) R.string.they_would_replace else R.string.it_would_replace
    return Question(
        tv,
        stringResource(R.string.move, joined(movers)),
        stringResource(text, joined(names)),
        no = Answer(R.string.do_not_move) { remotes.showBar(tv, replaces = false) },
        yes = Answer(R.string.do_move) { remotes.showBar(tv, replaces = true) },
    )
}
