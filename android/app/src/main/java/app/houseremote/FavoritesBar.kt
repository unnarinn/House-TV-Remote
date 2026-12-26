package app.houseremote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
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
import androidx.compose.ui.unit.TextUnit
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
fun FavoritesBar(tv: Tv, scale: Float, greys: Greys, look: SpotLook, card: () -> Float, breath: Modifier) {
    val size = tv.saved.favorites.size
    Row(
        Modifier.onPlaced { look.places?.barIsAt(it) }.fillMaxWidth().height(Sizes.bar * scale).then(breath),
        Arrangement.spacedBy(Sizes.barGap),
    ) {
        for (index in 0 until size) key(tv, index) {
            Favorite(tv, index, barShape(index == 0, index == size - 1), greys, look, card)
        }
    }
}

@Composable
private fun RowScope.Favorite(
    tv: Tv,
    index: Int,
    shape: Shape,
    greys: Greys,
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
                .drawBehind { drawRect(greys.button, alpha = if (key == null) 1 - card() else 1f) },
            Color.Transparent,
            greys.pressedRound,
            corner = 0.dp,
            pressedCorner = 0.dp,
            hold = if (bar.isCard || key == null) Hold.No else Spot(key).hold,
            onKey = { bar.onFavorite(tv, index, it) },
        ) { pressed ->
            Box(growing(key), Alignment.Center) {
                val color = if (pressed) greys.pressedIcon else greys.icon
                if (key == null) Icon(R.drawable.add, Sizes.emptyBarIcon, if (isBeingFilled) plain else look.quiet)
                else FavoriteSign(key, tv.saved.favorites.size, color, greys.logo)
            }
        }
    }
}

/** The icon of an app, or its name when it has none, and the icon of a key or its sign. */
@Composable
private fun FavoriteSign(key: OwnKey, places: Int, color: Color, logo: Float) {
    if (key.app != null)
        return AppIcon(key.app.id, Sizes.barAppIcon, strength = logo) {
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
private fun BarWords(text: String, style: TextStyle, color: Color) =
    BasicText(
        text,
        Modifier.padding(horizontal = Sizes.besideBarName),
        style.copy(color = color, textAlign = TextAlign.Center),
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        autoSize = remember(style) { WholeWords(style.fontSize, Sizes.leastBarName) },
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
            .clip(RoundedCornerShape(Sizes.settingCorner, Sizes.settingCorner, under, under)),
        look.raised,
        corner = 0.dp,
        pressedCorner = 0.dp,
        onKey = { onTurn() },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = Sizes.settingSide, end = Sizes.switchEnd),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Words(name, Type.setting, look.ink, Modifier.weight(1f))
            Box(
                Modifier.size(Sizes.switchWidth, Sizes.switch).background(track, CircleShape),
                Alignment.CenterStart,
            ) {
                val gap = (Sizes.switch - Sizes.switchDot) / 2
                val from = lerp(gap, Sizes.switchWidth - Sizes.switchDot - gap, on)
                Box(Modifier.padding(start = from).size(Sizes.switchDot).background(dot, CircleShape))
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
                if (isChosen) color.fill else look.raised,
                corner = 0.dp,
                pressedCorner = 0.dp,
                onKey = { onPick(each) },
            ) {
                val style = if (isLast) Type.choice else Type.setting
                Words(word(each), style, if (isChosen) color.onFill else look.ink, lines = 2)
            }
        }
    }
}

/** The names with "and" before the last one. */
@Composable
private fun joined(names: List<String>) =
    if (names.size < 2) names.joinToString()
    else stringResource(R.string.and, names.dropLast(1).joinToString(), names.last())

/** What [MoveQuestion] asks. */
private class Question(val tv: Tv, val title: String, val text: String)

@Composable
private fun questionAbout(tv: Tv): Question {
    val replaced = tv.saved.replaced
    val movers = replaced.map { (code, _) -> stringResource(knownKey(code).name) }
    val keys = replaced.flatMap { (_, spot) -> listOfNotNull(spot.press, spot.long) }
    val names = keys.map { it.app?.name ?: stringResource(it.known.name) }
    val text = if (movers.size > 1) R.string.they_would_replace else R.string.it_would_replace
    return Question(tv, stringResource(R.string.move, joined(movers)), stringResource(text, joined(names)))
}

/** Asks in the middle of the screen whether Keyboard and Apps may replace the keys in their spots on [tv]'s remote. */
@Composable
fun MoveQuestion(tv: Tv?, remotes: Remotes) {
    val look = LocalLook.current
    var last by remember { mutableStateOf<Question?>(null) }
    if (tv != null) last = questionAbout(tv) // what it says while it goes away
    val question = last ?: return
    AnimatedVisibility(tv != null, enter = fadeIn(tween(200)), exit = fadeOut(tween(120))) {
        Box(
            Modifier.fillMaxSize()
                .background(look.underPopup)
                .semantics { paneTitle = question.title }
                .pointerInput(Unit) { detectTapGestures { remotes.closePanel() } },
            Alignment.Center,
        ) {
            val shape = RoundedCornerShape(Sizes.popupCorner)
            Column(
                Modifier.animateEnterExit(scaleIn(tween(300, easing = Settle), .94f))
                    .padding(horizontal = Sizes.popupSide)
                    .widthIn(max = Sizes.widest - Sizes.popupSide * 2)
                    .then(look.menuShadow?.let { Modifier.dropShadow(shape, it) } ?: Modifier)
                    .background(look.menu, shape)
                    .pointerInput(Unit) { detectTapGestures {} } // a touch beside the answers does not close it
                    .padding(horizontal = Sizes.popupInside)
                    .padding(top = Sizes.popupTop, bottom = Sizes.popupInside),
            ) {
                val beside = Modifier.padding(horizontal = Sizes.besideHeading)
                Words(question.title, Type.question, look.ink, beside, lines = Int.MAX_VALUE)
                Spacer(Modifier.height(Sizes.sheetTextGap))
                Words(question.text, Type.explanation, look.quiet, beside, lines = Int.MAX_VALUE)
                Spacer(Modifier.height(Sizes.aboveBoxes))
                Row(horizontalArrangement = Arrangement.spacedBy(Sizes.sheetGap)) {
                    val color = look.of(question.tv.saved)
                    Answer(R.string.do_not_move, look.pressedRow.compositeOver(look.menu), look.ink) {
                        remotes.showBar(question.tv, replaces = false)
                    }
                    Answer(R.string.do_move, color.fill, color.onFill) {
                        remotes.showBar(question.tv, replaces = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.Answer(word: Int, surface: Color, ink: Color, onPick: () -> Unit) {
    val name = stringResource(word)
    Key(
        name,
        Modifier.weight(1f).height(Sizes.answer),
        surface,
        LocalLook.current.pressedArrow.compositeOver(surface),
        onKey = { onPick() },
    ) {
        Words(name, Type.setting, ink)
    }
}
