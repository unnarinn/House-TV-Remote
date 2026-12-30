package app.houseremote

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.houseremote.protocol.TvApp

/** The TV of the key at [place] was touched, in the row that is at [row] on the screen. */
class Asked(val place: Place.InSpot, val row: Rect)

/** The list of TVs that lies over the sheet while one is [asked] for. */
class TvQuestion {
    var asked by mutableStateOf<Asked?>(null)
}

/** What lies under the list of TVs has only a part of its strength. */
@Composable
private fun Modifier.under(question: TvQuestion): Modifier {
    val strength by strengthUnder(question)
    return graphicsLayer { alpha = strength }
}

@Composable
private fun strengthUnder(question: TvQuestion) =
    animateFloatAsState(if (question.asked != null) Sizes.UNDER_LIST else 1f, tween(250), label = "under")

/** Lies between the cards and the sheet, and does the same to the cards. */
@Composable
fun CardsUnder(question: TvQuestion) {
    val strength by strengthUnder(question)
    val behind = LocalLook.current.behindCards
    Box(Modifier.fillMaxSize().drawBehind { drawRect(behind, alpha = 1 - strength) })
}

@Composable
@ReadOnlyComposable
fun Place.title() =
    stringResource(
        when (this) {
            is Place.InSpot -> if (isLong) R.string.long_press else R.string.single_press
            is Place.OnBar -> R.string.favorites_bar
        },
    )

/** The icon of a key, or its sign. */
@Composable
fun KeySign(key: TvKey, size: Dp, color: ColorProducer, signStyle: (String) -> TextStyle) {
    if (key.icon != null) return Icon(key.icon, size, color)
    val sign = stringResource(key.sign)
    Words(sign, signStyle(sign), color)
}

/** The icon of an [app], or the first letter of its name when it has none. */
@Composable
fun AppSign(
    app: TvApp,
    size: Dp,
    color: ColorProducer,
    signStyle: (String) -> TextStyle,
    modifier: Modifier = Modifier,
    strength: () -> Float = { 1f },
) =
    AppIcon(app.id, size, modifier, strength) {
        val letter = app.name.take(1)
        Words(letter, signStyle(letter), color)
    }

@Composable
private fun Title(text: String, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    Words(text, Type.heading, { look.quiet }, modifier.padding(start = Sizes.besideHeading))
}

/**
 * All keys, to put one at [place]. With [panel], the apps of its TV come first. Until it has any, "App" leads there.
 */
@Composable
fun ColumnScope.KeyList(place: Place, remotes: Remotes, panel: Panel.Apps? = null) {
    val look = LocalLook.current
    val search = retain { AppSearch() }
    val sought = search.sought
    val hasApps = panel != null && panel.apps.isNotEmpty()
    val resources = LocalResources.current
    val language = LocalConfiguration.current.locales
    val groups =
        remember(sought, language, hasApps) {
            KeyGroups.associateWith { group ->
                    group.keys.filter {
                        (it !== AnApp || !hasApps) && resources.getString(it.name).contains(sought, ignoreCase = true)
                    }
                }
                .filterValues { it.isNotEmpty() }
        }
    val apps = remember(sought, search.wantsAll, panel) { panel?.let(search::found).orEmpty() }
    val tvs by remotes.tvs.collectAsStateWithLifecycle()
    val chosen = place.key
    Title(place.title())
    Spacer(Modifier.height(Sizes.underHeading))
    SearchField(search.text)
    Spacer(Modifier.height(Sizes.aboveKeys))
    // About apps that the TV has listed before, it is only said when they were asked for.
    if (panel?.failed == true && (panel.onlyKnown || !hasApps)) NotAnswering()
    // Another search starts at its top, and so does the list when the apps come above the keys.
    TileGrid(remember(sought, hasApps) { LazyGridState() }, Modifier.weight(1f)) {
        fun heading(name: Int, isFirst: Boolean) =
            wholeRow("heading $name") {
                // The gap between the rows is there too.
                val above = if (isFirst) 0.dp else Sizes.aboveHeading - Sizes.sheetGap
                Title(
                    stringResource(name),
                    Modifier.padding(top = above, bottom = Sizes.underHeading - Sizes.sheetGap),
                )
            }
        if (panel != null && hasApps) {
            if (apps.isNotEmpty()) heading(R.string.apps, isFirst = true)
            appTiles(apps, panel, remotes)
            if (panel.onlyKnown) moreApps(search, panel, remotes)
        }
        // Whether nothing stands above the next heading.
        var isFirst = apps.isEmpty() && panel?.onlyKnown != true
        for ((group, keys) in groups) {
            val name = group.name ?: R.string.keys.takeIf { hasApps }
            if (name != null) heading(name, isFirst)
            isFirst = false
            items(keys, { it.code }, contentType = { "key" }) { key ->
                val isChosen = chosen != null && chosen.app == null && chosen.code == key.code
                KeyTile(key, if (isChosen) look.of(tvs.of(chosen)?.saved) else null) { remotes.pick(key.code) }
            }
        }
    }
}

@Composable
fun SearchField(text: TextFieldState) {
    val look = LocalLook.current
    val spoken = stringResource(R.string.search)
    val focus = LocalFocusManager.current
    BasicTextField(
        text,
        Modifier.fillMaxWidth()
            .height(Sizes.search)
            .background(look.raised, CircleShape)
            .padding(horizontal = Sizes.searchSide)
            .semantics { contentDescription = spoken },
        textStyle = Type.search.copy(color = look.ink),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        onKeyboardAction = { focus.clearFocus() },
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(look.ink),
        decorator = { letters ->
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Sizes.searchGap), Alignment.CenterVertically) {
                Icon(R.drawable.search, Sizes.searchIcon, { look.quiet })
                Box(Modifier.weight(1f)) {
                    if (text.text.isEmpty()) Words(spoken, Type.search, { look.quiet })
                    letters()
                }
            }
        },
    )
}

/** [chosen] is the colour of the TV that the key is for, when it is the one in the spot. */
@Composable
private fun KeyTile(key: TvKey, chosen: TvColor?, onPick: () -> Unit) {
    val look = LocalLook.current
    val name = stringResource(key.name)
    Key(
        name,
        Modifier.fillMaxWidth().height(Sizes.keyTile).semantics { selected = chosen != null },
        { chosen?.fill ?: look.raised },
        corner = Sizes.tileCorner,
        pressedCorner = Sizes.pressedTile,
        onKey = { onPick() },
    ) {
        Column(
            Modifier.padding(horizontal = Sizes.besideAppName),
            Arrangement.spacedBy(Sizes.underSign),
            Alignment.CenterHorizontally,
        ) {
            val ink = ColorProducer { chosen?.onFill ?: look.ink }
            if (key.isItsSign) {
                Words(name, Type.tileSign, ink, lines = 2)
            } else {
                KeySign(key, Sizes.tileIcon, { chosen?.onFill ?: look.connected.icon }) { Type.tileSign }
                Words(name, Type.tileName, ink, lines = 2)
            }
        }
    }
}

/** What the spot at [place] has for a single press and for a long one. */
@Composable
fun SpotKeys(place: Place.InSpot, remotes: Remotes, question: TvQuestion) {
    val tvs by remotes.tvs.collectAsStateWithLifecycle()
    Column(verticalArrangement = Arrangement.spacedBy(Sizes.betweenBlocks)) {
        for (isLong in listOf(false, true)) {
            val one = place.copy(isLong = isLong)
            if (isLong && one.spot.shown == null) continue
            val key = one.key
            Column {
                Title(one.title(), Modifier.under(question))
                Spacer(Modifier.height(Sizes.underHeading))
                when {
                    key != null ->
                        KeyAndTv(
                            one,
                            key.known,
                            key.app,
                            tvs.of(key).takeUnless { key.isPhones },
                            question,
                            { remotes.openKeys(one) },
                        ) {
                            remotes.empty(one)
                        }
                    isLong -> Usual(Modifier.under(question)) { remotes.openKeys(one) }
                    else -> AddKey(Modifier.under(question)) { remotes.openKeys(one) }
                }
            }
        }
    }
}

/** The apps of [panel]'s TV, to put one in its spot. */
@Composable
fun ColumnScope.AppsForSpot(panel: Panel.Apps, place: Place.InSpot, remotes: Remotes, question: TvQuestion) {
    Title(place.title(), Modifier.under(question))
    Spacer(Modifier.height(Sizes.underHeading))
    KeyAndTv(place, AnApp, null, panel.tv, question, { remotes.openKeys(place, panel.tv) })
    Spacer(Modifier.height(Sizes.aboveKeys))
    Column(Modifier.weight(1f).under(question)) { AppTiles(panel, remotes) }
}

/** A key, and the [tv] that it controls, if it does. With [onEmpty] it has a cross that takes the key away. */
@Composable
private fun KeyAndTv(
    place: Place.InSpot,
    key: TvKey,
    app: TvApp?,
    tv: Tv?,
    question: TvQuestion,
    onKey: () -> Unit,
    onEmpty: (() -> Unit)? = null,
) {
    val look = LocalLook.current
    val name = app?.name ?: stringResource(key.name)
    val under = if (tv != null) Sizes.innerCorner else Sizes.blockCorner
    val top = RoundedCornerShape(Sizes.blockCorner, Sizes.blockCorner, under, under)
    val bottom = RoundedCornerShape(Sizes.innerCorner, Sizes.innerCorner, Sizes.blockCorner, Sizes.blockCorner)
    Column(verticalArrangement = Arrangement.spacedBy(Sizes.blockGap)) {
        Box(Modifier.under(question)) {
            // The cross lies over the end of the row.
            val end = if (onEmpty != null) Sizes.besideCross else Sizes.blockSide
            BlockRow(name, Modifier.clip(top), onKey, end) {
                if (app != null || !key.isItsSign)
                    Box(Modifier.widthIn(min = Sizes.blockIcon)) {
                        if (app == null) KeySign(key, Sizes.blockIcon, { look.connected.icon }) { Type.ownKey }
                        else AppSign(app, Sizes.blockAppIcon, { look.connected.icon }, { Type.ownKey })
                    }
                Words(name, Type.ownKey, { look.ink }, Modifier.weight(1f))
            }
            if (onEmpty != null)
                Key(
                    stringResource(R.string.remove),
                    Modifier.align(Alignment.CenterEnd).padding(end = Sizes.crossSide).size(Sizes.cross),
                    { look.raised },
                    round = true,
                    onKey = { onEmpty() },
                ) {
                    Icon(R.drawable.close, Sizes.crossIcon, { look.quiet })
                }
        }
        if (tv != null) {
            val isAsked = question.asked?.place == place
            Controls(tv, isAsked, (if (isAsked) Modifier else Modifier.under(question)).clip(bottom)) {
                question.asked = Asked(place, it)
            }
        }
    }
}

@Composable
private fun Controls(tv: Tv, isAsked: Boolean, modifier: Modifier, onAsk: (Rect) -> Unit) {
    val look = LocalLook.current
    val color = look.of(tv.saved)
    val turn by animateFloatAsState(if (isAsked) 180f else 0f, tween(300, easing = Settle), label = "arrow")
    var row by remember { mutableStateOf(Rect.Zero) }
    val controls = stringResource(R.string.controls)
    Key(
        "$controls ${tv.name}",
        modifier.fillMaxWidth().height(Sizes.blockTv).onPlaced { row = it.boundsInRoot() },
        { color.fill },
        { look.pressedArrow.compositeOver(color.fill) },
        corner = 0.dp,
        pressedCorner = 0.dp,
        onKey = { onAsk(row) },
    ) {
        Box(Modifier.fillMaxWidth(), Alignment.Center) {
            Row(
                Modifier.padding(horizontal = Sizes.besideBlockTv),
                Arrangement.spacedBy(Sizes.controlsGap),
            ) {
                val quiet = ColorProducer { color.onFill.copy(alpha = CONTROLS_STRENGTH) }
                Words(controls, Type.controls, quiet, Modifier.alignByBaseline())
                Words(tv.name, Type.controlsTv, { color.onFill }, Modifier.alignByBaseline())
            }
            Icon(
                R.drawable.down,
                Sizes.blockIcon,
                { color.onFill },
                Modifier.align(Alignment.CenterEnd).padding(end = Sizes.besideBlockArrow).graphicsLayer {
                    rotationZ = turn
                },
            )
        }
    }
}

/** How strong "Controls" is beside the name of the TV. */
private const val CONTROLS_STRENGTH = .75f

@Composable
private fun AddKey(modifier: Modifier, onPick: () -> Unit) {
    val look = LocalLook.current
    val name = stringResource(R.string.add_key)
    BlockRow(name, modifier.clip(RoundedCornerShape(Sizes.blockCorner)), onPick) {
        Icon(R.drawable.add, Sizes.blockIcon, { look.quiet })
        Words(name, Type.ownKey, { look.quiet })
    }
}

/** The long press of a spot without a key for it: the TV gets a held key. */
@Composable
private fun Usual(modifier: Modifier, onPick: () -> Unit) {
    val look = LocalLook.current
    val name = stringResource(R.string.default_behavior)
    val custom = stringResource(R.string.custom)
    BlockRow("$name, $custom", modifier.clip(RoundedCornerShape(Sizes.blockCorner)), onPick, end = Sizes.crossSide) {
        Words(name, Type.ownKey, { look.quiet }, Modifier.weight(1f))
        Row(
            Modifier.height(Sizes.cross)
                .background(look.pressed, CircleShape)
                .padding(start = Sizes.beforeCustom, end = Sizes.afterCustom),
            Arrangement.spacedBy(Sizes.controlsGap),
            Alignment.CenterVertically,
        ) {
            Icon(R.drawable.add, Sizes.customIcon, { look.ink })
            Words(custom, Type.heading, { look.ink })
        }
    }
}

@Composable
private fun BlockRow(
    label: String,
    modifier: Modifier,
    onPick: () -> Unit,
    end: Dp = Sizes.blockSide,
    content: @Composable RowScope.() -> Unit,
) {
    val look = LocalLook.current
    Key(
        label,
        modifier.fillMaxWidth().height(Sizes.blockKey),
        { look.raised },
        corner = 0.dp,
        pressedCorner = 0.dp,
        onKey = { onPick() },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = Sizes.blockSide, end = end),
            Arrangement.spacedBy(Sizes.blockInnerGap),
            Alignment.CenterVertically,
            content,
        )
    }
}

/**
 * The paired TVs, to pick the one that a key is for. It looks like the menu of TVs. It stands over or under the row
 * that was touched, where there is more room, and scrolls when there are more TVs than fit. The one that the key is for
 * is in sight from the start. That is [chosen], unless the key is in its spot already.
 */
@Composable
fun WhichTv(question: TvQuestion, chosen: Tv?, remotes: Remotes) {
    val asked = question.asked
    val close = { question.asked = null }
    BackHandler(asked != null, close)
    var last by remember { mutableStateOf(asked) }
    if (asked != null) last = asked // where it is while it goes away
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // No row before the first question. AnimatedVisibility has to be there already, to move the list in.
        val row = last?.row ?: Rect.Zero
        val above = with(density) { row.top.toDp() } - Sizes.menuTop
        val below = maxHeight - with(density) { row.bottom.toDp() } - Sizes.menuTop
        val isAbove = above > below
        val rise = with(density) { Sizes.menuRise.roundToPx() } * if (isAbove) 1 else -1
        val from = TransformOrigin(.5f, if (isAbove) .9f else .1f)
        AnimatedVisibility(
            asked != null,
            enter =
                fadeIn(tween(200)) +
                    scaleIn(tween(400, easing = Settle), .94f, from) +
                    slideInVertically(tween(400, easing = Settle)) { rise },
            exit = fadeOut(tween(100)),
        ) {
            val tvs by remotes.tvs.collectAsStateWithLifecycle()
            val look = LocalLook.current
            val current = chosen ?: tvs.of(last?.place?.key)
            val shape = RoundedCornerShape(Sizes.menuCorner)
            val side = if (isAbove) WindowInsetsSides.Top else WindowInsetsSides.Bottom
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(Unit) { detectTapGestures { close() } }
                    .padding(
                        top = if (isAbove) 0.dp else maxHeight - below,
                        bottom = if (isAbove) maxHeight - above else 0.dp,
                    ),
                if (isAbove) Alignment.BottomCenter else Alignment.TopCenter,
            ) {
                Box(
                    Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(side))
                        .widthIn(max = Sizes.widest)
                        .padding(horizontal = Sizes.menuSide)
                        .heightIn(max = Sizes.highestList)
                        .then(look.menuShadow?.let { Modifier.dropShadow(shape, it) } ?: Modifier)
                        .pointerInput(Unit) { detectTapGestures {} }, // a touch beside the rows does not close it
                ) {
                    Block(Sizes.menuCorner, Sizes.menuCorner) {
                        val first = (tvs.indexOf(current) - 1).coerceAtLeast(0)
                        LazyColumn(state = rememberLazyListState(first)) {
                            items(tvs, key = { it.saved.key }) { tv ->
                                val color = look.of(tv.saved).plain
                                TvRow(tv.name, null, tv.name, R.drawable.tv, color, color.takeIf { tv === current }) {
                                    last?.let { remotes.move(it.place, tv) }
                                    close()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
