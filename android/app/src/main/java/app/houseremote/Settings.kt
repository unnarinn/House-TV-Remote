package app.houseremote

import androidx.annotation.RawRes
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.lerp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext

/** Where the row of colours begins on the colour wheel. */
private const val FIRST_HUE = 200

/** The places in [TvHues] in the order of that row. */
private val HuesInARow = TvHues.indices.sortedBy { (TvHues[it] - FIRST_HUE).mod(360) }

/** The part of the way in which a page that grows out of its button becomes solid. */
private const val SOLID_AFTER = .2f

/** What can be changed about the remote of [tv]: its name, its colour, its bar, and whether it is there at all. */
@Composable
fun ColumnScope.RemoteSettings(tv: Tv, remotes: Remotes) {
    val look = LocalLook.current
    NameField(tv, remotes)
    Spacer(Modifier.height(Sizes.underName))
    Row(
        Modifier.fillMaxWidth()
            .height(Sizes.setting)
            .background(look.raised, RoundedCornerShape(Sizes.settingCorner))
            .padding(horizontal = Sizes.swatches),
    ) {
        val names = stringArrayResource(R.array.colours)
        for (color in HuesInARow) Swatch(
            names[color],
            look.tvs[color].plain,
            isChosen = color == tv.saved.color,
        ) {
            remotes.recolor(tv, color)
        }
    }
    Spacer(Modifier.height(Sizes.sheetGap))
    BarSettings(tv, remotes)
    Spacer(Modifier.height(Sizes.sheetGap))
    Setting(R.drawable.remove, stringResource(R.string.remove), look.connected.red, look.raised) {
        remotes.remove(tv)
    }
}

/** On its own, because a text field has to be composed again for every frame in which its colour changes. */
@Composable
private fun NameField(tv: Tv, remotes: Remotes) {
    val tint by animateColorAsState(LocalLook.current.of(tv.saved).plain, tween(300), label = "tint")
    val name = remember(tv) { TextFieldState(tv.name) }
    LaunchedEffect(tv) { snapshotFlow { name.text.toString() }.drop(1).collect { remotes.rename(tv, it) } }
    val spokenName = stringResource(R.string.name)
    val focus = LocalFocusManager.current
    BasicTextField(
        name,
        Modifier.fillMaxWidth().padding(horizontal = Sizes.nameSide).semantics { contentDescription = spokenName },
        textStyle = Type.remoteName.copy(color = tint),
        keyboardOptions = KeyboardOptions(KeyboardCapitalization.Words, imeAction = ImeAction.Done),
        onKeyboardAction = { focus.clearFocus() },
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(tint),
    )
}

@Composable
private fun RowScope.Swatch(name: String, color: Color, isChosen: Boolean, onPick: () -> Unit) {
    val chosen by animateFloatAsState(if (isChosen) 1f else 0f, tween(300, easing = Bounce), label = "swatch")
    Key(
        name,
        Modifier.weight(1f).fillMaxHeight().semantics { selected = isChosen },
        NoColor,
        NoColor,
        round = true,
        onKey = { onPick() },
    ) {
        Box(
            Modifier.size(Sizes.swatch).drawBehind {
                val radius = lerp(Sizes.swatch, Sizes.chosenSwatch, chosen).toPx() / 2
                drawCircle(color, radius)
                val ring = Sizes.swatchRing.toPx()
                val ringRadius = radius + Sizes.swatchToRing.toPx() + ring / 2
                drawCircle(color, ringRadius, alpha = chosen.coerceIn(0f, 1f), style = Stroke(ring))
            },
        )
    }
}

@Composable
private fun Setting(
    icon: Int,
    name: String,
    color: Color,
    surface: Color,
    leadsOn: Boolean = false,
    onPick: () -> Unit,
) {
    val look = LocalLook.current
    Key(
        name,
        Modifier.fillMaxWidth().height(Sizes.setting),
        { surface },
        corner = Sizes.settingCorner,
        pressedCorner = Sizes.settingCorner,
        onKey = { onPick() },
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Sizes.settingSide),
            Arrangement.spacedBy(Sizes.settingGap),
            Alignment.CenterVertically,
        ) {
            Icon(icon, Sizes.settingIcon, { color })
            Words(name, Type.setting, { color }, Modifier.weight(1f))
            if (leadsOn) Icon(R.drawable.right, Sizes.settingIcon, { look.quiet })
        }
    }
}

/** The app's own settings, on a page that grows out of the [button] that opens it. */
@Composable
fun AppSettings(panel: Panel.AppSettings?, button: Rect, remotes: Remotes) {
    val look = LocalLook.current
    val open by animateFloatAsState(if (panel != null) 1f else 0f, tween(450, easing = Zoom), label = "page")
    val isGone by remember { derivedStateOf { open == 0f } }
    if (isGone && panel == null) return
    var last by remember { mutableStateOf(Panel.AppSettings()) }
    if (panel != null) last = panel // what is on the page while it closes
    val spoken = stringResource(R.string.app_settings)
    Box(
        Modifier.fillMaxSize()
            .graphicsLayer {
                shape = Opening(button, open)
                clip = open < 1f
                alpha = (open / SOLID_AFTER).coerceAtMost(1f)
            }
            .background(look.screen)
            .semantics { paneTitle = spoken }
            .pointerInput(Unit) { detectTapGestures {} }, // what is behind the page gets no touches
        Alignment.TopCenter,
    ) {
        Crossfade(last.licences, Modifier.insideTheBars(), tween(200), label = "licences") { licences ->
            Column(Modifier.fillMaxSize().padding(horizontal = Sizes.side, vertical = Sizes.edge)) {
                val close = stringResource(if (licences) R.string.back else R.string.close)
                Key(
                    close,
                    Modifier.size(Sizes.top),
                    { look.connected.button },
                    { look.raised },
                    round = true,
                    onKey = { remotes.closePanel() },
                ) {
                    Icon(if (licences) R.drawable.back else R.drawable.close, Sizes.topIcon, { look.connected.icon })
                }
                Spacer(Modifier.height(Sizes.aboveTitle))
                val title = stringResource(if (licences) R.string.licences else R.string.app_settings)
                Words(title, Type.pageTitle, { look.ink }, Modifier.padding(horizontal = Sizes.nameSide))
                Spacer(Modifier.height(Sizes.underTitle))
                if (licences) Licences()
                else
                    Setting(
                        R.drawable.licences,
                        stringResource(R.string.licences),
                        look.connected.icon,
                        look.connected.button,
                        leadsOn = true,
                    ) {
                        remotes.openAppSettings(licences = true)
                    }
            }
        }
    }
}

/** What each licence covers, and the file with its text. */
private val LicenceFiles =
    mapOf(
        R.string.licence_apache to R.raw.apache,
        R.string.licence_bouncy_castle to R.raw.bouncy_castle,
        R.string.licence_ofl to R.raw.ofl,
    )

/** The files are not read on the main thread, so the page is empty for a moment as it fades in. */
@Composable
private fun ColumnScope.Licences() {
    val resources = LocalResources.current
    fun read(@RawRes file: Int) = resources.openRawResource(file).bufferedReader().use { it.readText() }.unwrapped()
    val texts by
        produceState(emptyMap<Int, String>()) {
            value = withContext(Dispatchers.IO) { LicenceFiles.mapValues { read(it.value) } }
        }
    if (texts.isEmpty()) return // an empty column would forget how far it was scrolled before the screen was made anew
    Column(
        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Sizes.nameSide),
        Arrangement.spacedBy(Sizes.licenceGap),
    ) {
        for ((covers, text) in texts) Licence(stringResource(covers), text)
    }
}

@Composable
private fun Licence(covers: String, text: String) {
    val look = LocalLook.current
    Column(verticalArrangement = Arrangement.spacedBy(Sizes.underName)) {
        Words(covers, Type.setting, { look.ink }, lines = Int.MAX_VALUE)
        Words(text, Type.licence, { look.quiet }, lines = Int.MAX_VALUE)
    }
}

private val EmptyLines = Regex("""\n\s*\n""")
private val DrawnLine = Regex("-{5,}")
private val LineBreak = Regex("""\s*\n\s*""")

/** The files break their lines for a wide screen. Only the empty lines between their parts are kept. */
private fun String.unwrapped() =
    split(EmptyLines).joinToString("\n\n") { part -> part.replace(DrawnLine, "").trim().replace(LineBreak, " ") }

/** A part of the way from [button] to the whole screen. */
private class Opening(private val button: Rect, private val part: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val now = lerp(button, Rect(0f, 0f, size.width, size.height), part)
        return Outline.Rounded(RoundRect(now, CornerRadius(button.height / 2 * (1 - part))))
    }
}
