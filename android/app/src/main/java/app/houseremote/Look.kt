package app.houseremote

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlendModeColorFilter
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import kotlin.math.cos
import kotlin.math.sin

/**
 * How much of the colour is left in the top row: in a TV's name, in Power, and in the line and the light while the name
 * is held. The line at rest has shades of its own.
 */
private const val TOP_ROW = .4f

/**
 * The colours of the remote itself. [dial] is a gradient from top to bottom. [homeLight] is the middle of the light
 * behind the icon of Home. [pressedRound] is also for the spots and the favorites bar, [pressedArrow] lies on top of
 * the D-pad, the first TV or a button with a colour of its own, and [pressedIcon] is for Select too. [line] is the one
 * under the top row. [red] is for removing something. [logo] is how much there is of the icons of apps, which have
 * colours of their own.
 */
class Greys(
    val dial: Pair<Color, Color>,
    val button: Color,
    val icon: Color,
    val line: Color,
    val red: Color,
    val homeLight: Color,
    val pressed: Color,
    val pressedRound: Color,
    val pressedArrow: Color,
    val pressedIcon: Color,
    val logo: Float,
)

/**
 * The [Greys] of a remote, which fade from [off] to [on] when its TV connects, and back when it drops. [lit] is how far
 * they are, from 0 to 1. Each is a function to call while drawing. Called while composing, it would have the remote
 * composed again for every frame of the fade.
 */
class FadingGreys(private val off: Greys, private val on: Greys, private val lit: () -> Float) {
    val dial = { listOf(now { it.dial.first }, now { it.dial.second }) }
    val button = ColorProducer { now(Greys::button) }
    val icon = ColorProducer { now(Greys::icon) }
    val line = ColorProducer { now(Greys::line) }
    val power = ColorProducer { lerp(now(Greys::icon), now(Greys::red), TOP_ROW) }
    val homeLight = ColorProducer { now(Greys::homeLight) }
    val pressed = ColorProducer { now(Greys::pressed) }
    val pressedRound = ColorProducer { now(Greys::pressedRound) }
    val pressedArrow = ColorProducer { now(Greys::pressedArrow) }
    val pressedIcon = ColorProducer { now(Greys::pressedIcon) }
    val logo = { lerp(off.logo, on.logo, lit()) }

    private inline fun now(color: (Greys) -> Color) = lerp(color(off), color(on), lit())
}

/**
 * Gives a drawing its colour while it is drawn, as [ColorFilter.tint] does. That makes a new filter each time, so this
 * keeps the last one until the colour is another.
 */
class Tint {
    private var last: BlendModeColorFilter? = null

    fun of(color: Color): ColorFilter =
        last?.takeIf { it.color == color } ?: BlendModeColorFilter(color, BlendMode.SrcIn).also { last = it }
}

/** A TV's hue as a colour of this lightness and chroma. */
class Shade(private val lightness: Float, private val chroma: Float) {
    /** The same, with only as much of the colour as the top row has. */
    fun inTopRow() = Shade(lightness, chroma * TOP_ROW)

    fun of(hue: Int): Color {
        val turned = Math.toRadians(hue.toDouble())
        val a = chroma * cos(turned).toFloat()
        val b = chroma * sin(turned).toFloat()
        return Color(lightness, a, b, colorSpace = ColorSpaces.Oklab).convert(ColorSpaces.Srgb)
    }
}

/**
 * One TV's colour. [fill] is a button in it, and [onFill] what is on that. [muted] is for signs of a TV that is not
 * connected. [line] goes round Voice on a TV that is off, and round the first TV. [held] spreads from the finger over
 * things that are held, and [edge] goes round the TV's card. [glow] is the light behind Select, and [rim] the line
 * round Voice while the TV listens.
 *
 * The top row has less of the colour. The TV's name is [name], and [nameOff] while it is not connected. The line under
 * it is [underName] or [underNameOff], and while the name is held [underHeld] or [nameOff], with [nameGlow] as its
 * light. While something is playing, [underName] is the played part and [underHeld] the dot at its end.
 */
class TvColor(
    val plain: Color,
    val fill: Color,
    val onFill: Color,
    val line: Color,
    val underName: Color,
    val underNameOff: Color,
    val muted: Color,
    val held: Color,
    val edge: Color,
    val glow: Color,
    val rim: Color,
    val name: Color,
    val nameOff: Color,
    val underHeld: Color,
    val nameGlow: Color,
)

/**
 * Blue, amber, green, purple, lime, teal, violet and rose, as in the string array "colours". The order never changes: a
 * TV's place in this list is saved.
 */
val TvHues = listOf(262, 75, 160, 320, 120, 205, 290, 350)

/** The colours of everything on the screen. */
class Look(
    val connected: Greys,
    val notConnected: Greys,
    val screen: Color,
    val behindCards: Color,
    val cardLine: Color,
    val sheet: Color,
    val raised: Color,
    val pressed: Color,
    val ink: Color,
    val quiet: Color,
    val waiting: Color,
    val underTvName: Color,
    /** The part of a paused video that was played, and the pause sign at its end. */
    val paused: Color,
    val pauseSign: Color,
    val menu: Color,
    val menuShadow: Shadow?,
    val currentRow: Color,
    val pressedRow: Color,
    val underPopup: Color,
    val emptySpot: Color,
    /** How much is left of the remote while something is open over it. */
    val faded: Float,
    plain: Shade,
    fill: Shade,
    onFill: Shade,
    line: Shade,
    underName: Shade,
    underNameOff: Shade,
    muted: Shade,
    held: Shade,
    edge: Shade,
    glow: Shade,
    rim: Shade,
) {
    val tvs = TvHues.map { hue ->
        TvColor(
            plain = plain.of(hue),
            fill = fill.of(hue),
            onFill = onFill.of(hue),
            line = line.of(hue),
            underName = underName.of(hue),
            underNameOff = underNameOff.of(hue),
            muted = muted.of(hue),
            held = held.of(hue),
            edge = edge.of(hue),
            glow = glow.of(hue),
            rim = rim.of(hue),
            name = onFill.inTopRow().of(hue),
            nameOff = muted.inTopRow().of(hue),
            underHeld = plain.inTopRow().of(hue),
            nameGlow = glow.inTopRow().of(hue),
        )
    }

    fun of(tv: SavedTv?) = tvs[tv?.color ?: 0]
}

private val Dark =
    Look(
        connected =
            Greys(
                dial = Color(0xff1e1e20) to Color(0xff161618),
                button = Color(0xff1a1b1d),
                icon = Color(0xffcdd0d6),
                line = Color(0x1affffff),
                red = Color(0xfff45a56),
                homeLight = Color(0x14cdd0d6),
                pressed = Color(0xff46484e),
                pressedRound = Color(0xff292a2e),
                pressedArrow = Color(0x12ffffff),
                pressedIcon = Color(0xfff2f3f5),
                logo = 1f,
            ),
        notConnected =
            Greys(
                dial = Color(0xff111113) to Color(0xff0f0f10),
                button = Color(0xff101012),
                icon = Color(0xff2a2c2f),
                line = Color(0x0dffffff),
                red = Color(0xff83312e),
                homeLight = Color(0x00cdd0d6),
                pressed = Color(0xff1e1f22),
                pressedRound = Color(0xff1a1b1d),
                pressedArrow = Color(0x0affffff),
                pressedIcon = Color(0xff3a3c41),
                logo = .2f,
            ),
        screen = Color(0xff080809),
        behindCards = Color.Black,
        cardLine = Color(0xff1f2023),
        sheet = Color(0xff1a1b1d),
        raised = Color(0xff292a2e),
        pressed = Color(0xff46484e),
        ink = Color(0xfff2f3f5),
        quiet = Color(0xffa2a5ac),
        waiting = Color(0xff74777f),
        underTvName = Color(0xff66696f),
        paused = Color(0xff696969),
        pauseSign = Color(0xffb1b1b1),
        menu = Color(0xff26272b),
        menuShadow = null,
        currentRow = Color(0x17ffffff),
        pressedRow = Color(0x24ffffff),
        underPopup = Color(0x8c000000),
        emptySpot = Color(0xff74777f),
        faded = .4f,
        plain = Shade(.8f, .1f),
        fill = Shade(.31f, .065f),
        onFill = Shade(.88f, .07f),
        line = Shade(.31f, .058f),
        underName = Shade(.52f, .046f),
        underNameOff = Shade(.35f, .028f),
        muted = Shade(.57f, .08f),
        held = Shade(.5f, .11f),
        edge = Shade(.52f, .1f),
        glow = Shade(.72f, .16f),
        rim = Shade(.93f, .06f),
    )

private val Light =
    Look(
        connected =
            Greys(
                dial = Color(0xfff0f1f3) to Color(0xfff0f1f3),
                button = Color(0xfff0f1f3),
                icon = Color(0xff74777f),
                line = Color(0x1f141820),
                red = Color(0xffd4302e),
                homeLight = Color(0xd1ffffff),
                pressed = Color(0xffd3d6db),
                pressedRound = Color(0xffe3e5e9),
                pressedArrow = Color(0x0d000000),
                pressedIcon = Color(0xff1b1c1f),
                logo = 1f,
            ),
        notConnected =
            Greys(
                dial = Color(0xfff9f9fa) to Color(0xfff9f9fa),
                button = Color(0xfff9f9fa),
                icon = Color(0xffdcdee1),
                line = Color(0x0f141820),
                red = Color(0xffef958b),
                homeLight = Color(0x00ffffff),
                pressed = Color(0xffeceef0),
                pressedRound = Color(0xfff0f1f3),
                pressedArrow = Color(0x08000000),
                pressedIcon = Color(0xffc6c9ce),
                logo = .25f,
            ),
        screen = Color.White,
        behindCards = Color(0xffe3e5e9),
        cardLine = Color(0xffd3d6db),
        sheet = Color(0xfff0f1f3),
        raised = Color(0xffe3e5e9),
        pressed = Color(0xffd3d6db),
        ink = Color(0xff1b1c1f),
        quiet = Color(0xff5d6067),
        waiting = Color(0xff8a8d94),
        underTvName = Color(0xff94979e),
        paused = Color(0xff9b9b9b),
        pauseSign = Color(0xff747474),
        menu = Color.White,
        menuShadow = Shadow(radius = 44.dp, color = Color(0x2e141820), offset = DpOffset(0.dp, 16.dp)),
        currentRow = Color(0x12141820),
        pressedRow = Color(0x1a141820),
        underPopup = Color(0x8c000000),
        emptySpot = Color(0xff94979e),
        faded = .28f,
        plain = Shade(.58f, .14f),
        fill = Shade(.91f, .05f),
        onFill = Shade(.36f, .1f),
        line = Shade(.89f, .045f),
        underName = Shade(.69f, .056f),
        underNameOff = Shade(.84f, .028f),
        muted = Shade(.65f, .095f),
        held = Shade(.8f, .09f),
        edge = Shade(.72f, .1f),
        glow = Shade(.62f, .15f),
        rim = Shade(.62f, .15f),
    )

val LocalLook = staticCompositionLocalOf<Look> { error("no look") }

@Composable @ReadOnlyComposable fun lookOfThePhone() = if (isSystemInDarkTheme()) Dark else Light

private val Sans = FontFamily(listOf(500, 600).map(::sans))

@OptIn(ExperimentalTextApi::class)
private fun sans(weight: Int) =
    Font(
        R.font.instrument_sans,
        FontWeight(weight),
        variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
    )

/** The text styles. */
object Type {
    const val TV_NAME = 20
    // Animated: scaled on their own, so they stay smooth instead of snapping to whole pixels.
    val tvName = style(TV_NAME, 600).copy(textMotion = TextMotion.Animated)
    val leastTvName = 14.sp
    val rowName = style(17, 600)
    val state = style(13, 500)
    val time = state.copy(fontFeatureSettings = "tnum", textMotion = TextMotion.Animated)
    val volume = style(15, 500).copy(fontFeatureSettings = "tnum")
    val volumeSign = style(22, 600)
    val sheetTitle = style(22, 600)
    val sheetText = style(16, 500)
    val codeKey = style(19, 500)
    val code = style(24, 600)
    val typed = style(18, 500)
    val remoteName = style(26, 600)
    val pageTitle = style(34, 600)
    val setting = style(17, 600)
    val answer = setting.copy(textAlign = TextAlign.Center)
    val appSettings = style(15, 600)
    val licence = style(13, 500)
    val heading = style(15, 600)
    val search = style(17, 500)
    val tileName = style(13, 600).copy(lineHeight = 15.sp, textAlign = TextAlign.Center)
    val tileSign = style(16, 600).copy(textAlign = TextAlign.Center)
    val ownKey = style(17, 600)
    val controls = style(15, 500)
    val controlsTv = style(18, 600)
    val choice = style(15, 600).copy(textAlign = TextAlign.Center)
    val question = style(22, 600).copy(lineHeight = 28.sp)
    val explanation = style(16, 500).copy(lineHeight = 21.sp)

    /** The sign in a spot, which is smaller when it is longer. */
    fun spotSign(sign: String) = if (sign.length < 3) shortSign else if (sign.length < 5) sign16 else longSign

    /** The same on the favorites bar, which is higher. */
    fun barSign(sign: String) = if (sign.length < 3) shortBarSign else if (sign.length < 5) barSign18 else longBarSign

    /** The name of an app on the favorites bar, by how many [places] that has. */
    fun barName(places: Int) = if (places < 4) wideBarName else narrowBarName

    private val wideBarName = style(17, 600)
    private val narrowBarName = style(14, 600)
    private val shortBarSign = style(23, 600)
    private val barSign18 = style(18, 600)
    private val longBarSign = style(15, 600)

    private val shortSign = style(21, 600)
    private val sign16 = style(16, 600)
    private val longSign = style(13, 600)

    private fun style(size: Int, weight: Int) =
        TextStyle(fontSize = size.sp, fontWeight = FontWeight(weight), fontFamily = Sans)
}

/** The sizes, for a screen 390 wide. */
object Sizes {
    val widest = 430.dp
    val side = 16.dp
    val edge = 12.dp

    val top = 56.dp
    val topGap = 12.dp
    val topIcon = 25.dp
    val line = 1.5.dp
    val light = 12.dp
    val lightInwards = 4.dp

    /** The line that runs round Voice, what it is thicker by where its ends meet, and how far its light reaches. */
    val run = 2.dp
    val runMore = 1.dp
    val runLight = 9.dp

    /** The line under the top row: how far down it is, how thick it gets while the name is held, and its light. */
    val toLine = 6.dp
    val litLine = 2.5.dp
    val lineLight = 10.dp
    val nameLight = 74.dp

    /** Between the TV's name and its arrow, and how much of the arrow's right side is empty. */
    val toArrow = 3.dp
    val arrowAir = 6.dp
    val lineGap = 2.dp

    const val BACK_WEIGHT = 98f
    const val HOME_WEIGHT = 134f
    val home = 108.dp
    val back = 90.dp
    val lowKey = 64.dp
    val keyGap = 14.dp
    val rowGap = 16.dp
    val keys = home + rowGap + lowKey
    val homeIcon = 52.dp
    val backIcon = 35.dp
    val lowIcon = 31.dp
    val pressedCorner = 26.dp

    /** How far outside a key a finger may go before it has left it. A key can shrink away from under it. */
    val slack = 8.dp

    /** The least room above and below the D-pad, together. A favorites bar above it can take a little of that. */
    val aroundDial = 64.dp

    val leastDial = 40.dp

    /** How much of the free height round the D-pad is above it, unless the favorites bar is there. */
    const val ABOVE_DIAL = .62f

    /** The text field on top of the phone's keyboard, and the least room above and below the D-pad meanwhile. */
    val typing = 56.dp
    val aroundTyping = 12.dp
    val besideTyped = 22.dp
    val aroundSmallDial = 32.dp

    val volume = 44.dp
    val volumeSide = 74.dp
    val volumeGap = 14.dp
    val volumeLine = 8.dp
    val volumeIcon = 24.dp

    /** How soft it is when it is gone. */
    val volumeBlur = 8.5.dp

    val menuTop = 10.dp
    val menuSide = 44.dp
    val menuGap = 4.dp
    val menuSpace = 6.dp
    val menuCorner = 28.dp
    val menuInnerCorner = 10.dp
    val menuRise = 12.dp

    val menuBelow = 60.dp
    val row = 56.dp
    val rowCorner = 22.dp
    val rowSide = 16.dp
    val rowInnerGap = 14.dp
    val rowIcon = 25.dp

    /** The line of the circle that turns in the menu until a TV is found. */
    val loadingLine = 2.dp

    /** The light that goes round new TVs: the line, and each of the soft dots that make it. */
    val thinLine = 1.dp
    val lightDot = 104.dp

    val sheetSide = 20.dp
    val sheetCorner = 32.dp
    val gripWidth = 36.dp
    val grip = 4.dp
    val underGrip = 18.dp
    val underNotAnswering = 18.dp
    val sheetTextGap = 4.dp

    /** Between the text at the top of a sheet or a question and what is under it. */
    val underText = 20.dp

    val box = 60.dp
    val boxCorner = 16.dp
    val boxLine = 2.dp
    val underBoxes = 18.dp
    val sheetGap = 8.dp
    val codeKey = 52.dp
    val pressedCodeKey = 12.dp
    val eraseIcon = 24.dp
    val answer = 56.dp

    /** How much of the screen the sheet with the apps covers at most. */
    const val HIGHEST_SHEET = .72f

    /** From the top of a sheet with a search field to the end of the first row that was found. */
    val overKeyboard = 256.dp
    val tileCorner = 20.dp
    val pressedTile = 12.dp

    /** How round the icons of apps are, in percent, which is what Google Play does to them. */
    const val ICON_CORNER = 20
    val besideAppName = 6.dp

    val nameSide = 8.dp
    val underName = 16.dp
    val setting = 64.dp
    val settingCorner = 24.dp
    val settingSide = 20.dp
    val settingGap = 16.dp
    val settingIcon = 25.dp
    val swatches = 14.dp
    val swatch = 28.dp
    val chosenSwatch = 20.dp
    val swatchRing = 2.dp
    val swatchToRing = 3.dp
    val aboveTitle = 34.dp
    val underTitle = 22.dp
    val licenceGap = 32.dp

    /** The keys of your own round the D-pad. */
    val spot = 56.dp
    val spotIcon = 25.dp
    val spotAppIcon = 32.dp
    val appRing = 1.5.dp
    val toAppRing = 4.dp
    val besideSpot = 10.dp

    /** The line under the top row while something is playing. It is as wide as the room between the spots. */
    val besideSeek = besideSpot + spot
    val seekStart = 15.dp
    val dot = 8.dp
    val dotLight = 60.dp
    val pauseBar = 2.5.dp
    val pauseHeight = 10.dp
    val pauseGap = 3.dp

    /** The title of the video under it, and how much further down a finger can still pull the line. */
    val toVideo = 18.dp
    val video = 20.dp
    val besideVideo = besideSeek + 6.dp
    val videoFades = 36.dp
    val underVideo = 4.dp

    /** The least that the spots and the favorites bar stand from what is next to them. */
    val leastFromRow = 4.dp
    val spotRing = 2.6.dp
    val spotDash = 5.6.dp
    val betweenDashes = 4.8.dp

    /** A new key grows from this part of its size. */
    const val NEW_KEY = .4f

    /** The favorites bar. */
    val bar = 64.dp
    val barGap = 3.dp
    val barCorner = 32.dp
    val innerBarCorner = 2.dp
    val barIcon = 31.dp
    val barAppIcon = 42.dp
    val emptyBarIcon = 25.dp
    val besideBarName = 5.dp

    /**
     * The smallest that text on the bar, the times of a video and the words about a text field get, whatever text size
     * the phone is set to.
     */
    val leastWords = 10.dp

    /** Its settings, which are cut as the bar is. */
    val choice = 56.dp
    val switchWidth = 52.dp
    val switch = 32.dp
    val switchDot = 22.dp
    val switchEnd = 16.dp

    /** A question in the middle of the screen. */
    val popupSide = 32.dp
    val popupCorner = 32.dp
    val popupInside = 20.dp
    val popupTop = 26.dp

    /** How much wider "Open Play Store" is than the answer beside it. */
    const val LONG_ANSWER = 1.5f

    /** The list of keys. */
    val besideHeading = 4.dp
    val underHeading = 10.dp
    val aboveHeading = 22.dp
    val search = 52.dp
    val searchSide = 18.dp
    val searchGap = 12.dp
    val searchIcon = 23.dp
    val aboveKeys = 14.dp
    val keyTile = 76.dp
    val appTile = 92.dp
    val tileAppIcon = 40.dp
    val underAppIcon = 6.dp
    val tileIcon = 25.dp
    val underSign = 7.dp

    /** The blocks that say what is in a spot. */
    val betweenBlocks = 20.dp
    val blockGap = 4.dp
    val blockCorner = 28.dp
    val innerCorner = 10.dp
    val blockKey = 60.dp
    val blockTv = 56.dp
    val blockSide = 20.dp
    val blockAppIcon = 32.dp
    val blockInnerGap = 16.dp
    val blockIcon = 25.dp
    val cross = 44.dp
    val crossSide = 8.dp
    val crossIcon = 22.dp
    val besideCross = 60.dp
    val besideBlockTv = 52.dp
    val besideBlockArrow = 16.dp
    val controlsGap = 6.dp
    val customIcon = 20.dp
    val beforeCustom = 12.dp
    val afterCustom = 18.dp

    /** The list of TVs over the sheet, and how much is left of everything else meanwhile. */
    val highestList = 520.dp
    const val UNDER_LIST = .4f

    /** How far down the sheet is pulled before it closes. */
    val pullToClose = 80.dp
}

/** The remotes side by side. What is part of a card is as big as before it is made smaller. */
object CardParts {
    /** How much of its size is left of a remote that is held, and of one that is a card. */
    const val HELD = .92f
    const val SIZE = .62f

    /** How far the cards stand above the middle, and how much further over a sheet. Parts of the screen's height. */
    const val UP = .055f
    const val UP_MORE = .084f

    /** The least room between a spot that is being filled and the sheet, as a part of the screen's height too. */
    const val OVER_SHEET = .016f
    val gap = 16.dp

    /** The gap while a remote still fills the screen, wide enough to keep the next one out of sight. */
    val farGap = 40.dp
    val corner = 56.dp

    /** As thick as 2 on the finished card. */
    val line = 2.dp / SIZE

    /** The selector on a card. [side] is what is left to the keys under it. */
    val side = 8.dp
    val name = 78.dp
    val besideName = 20.dp

    /** How much bigger the name is than on the remote, which makes it 28. */
    const val NAME_SIZE = 28f / Type.TV_NAME

    /** How much of the higher selector goes upwards. */
    const val NAME_UP = .32f

    /** How much further down the name comes on a card than on the remote. The line under it ends there too. */
    val nameDown = (name - Sizes.top) * (1 - NAME_UP)
    val toLine = nameDown - Sizes.line

    const val STRENGTH = .6f
    const val STRENGTH_UNDER_SHEET = .15f

    val appSettings = 48.dp
    val appSettingsIcon = 21.dp
    val appSettingsGap = 10.dp
    val sliders = 64.dp
    val slidersIcon = 27.dp

    /** The top of the button with the sliders, as a part of the screen's height. */
    const val SLIDERS_TOP = .84f
}

/** Before the first TV, the selector is a TV in the middle of an empty screen. */
object FirstTvParts {
    val width = 260.dp
    val height = 156.dp
    val corner = 24.dp

    /** Where its middle is, as a part of the height. */
    const val MIDDLE = .465f
    val plus = 34.dp
    val underPlus = 4.dp
    val lightDot = 130.dp
    val toFoot = 12.dp
    val footWidth = 84.dp
    val foot = 3.dp

    /**
     * The light on its screen, from the middle to the edge. Where it is, and how far it reaches, are parts of the TV.
     */
    const val LIT = .2f
    const val LIT_EDGE = .04f
    const val LIT_MIDDLE = .42f
    const val LIT_WIDTH = .75f
    const val LIT_HEIGHT = .85f

    /** The light under it, how far down its middle is, and how much is left of it when it is weakest. */
    const val FLOOR = .2f
    const val LEAST_FLOOR = .45f
    val floorWidth = 300.dp
    val floorHeight = 76.dp
    val toFloor = 22.dp
}

/** The D-pad, in parts of its own width of [WIDTH]. */
object DialParts {
    const val WIDTH = 346f

    /** Its share of the width between the sides of a screen 390 wide. */
    val SHARE = WIDTH / (390 - 2 * Sizes.side.value)
    const val SELECT = 142
    const val SELECT_WITH_GAP = 148
    const val LOADING_LINE = 3.5f
    const val ARROW = 58
    const val ARROW_TO_EDGE = 19
}

/** How long the colours take to change when a TV comes or goes. */
const val COLORS_MS = 300

/** Quick at first, then coming to rest. */
val Settle = CubicBezierEasing(.2f, .9f, .25f, 1f)

/** Goes a little too far and comes back. */
val Bounce = CubicBezierEasing(.3f, 1.5f, .5f, 1f)

/** The remote on its way to being a card and back. */
val Zoom = CubicBezierEasing(.3f, 0f, .1f, 1f)

/** The remote that sinks back while its name is held, and what lights up or spreads meanwhile. */
val Sink = CubicBezierEasing(.4f, 0f, .6f, 1f)
val Spread = CubicBezierEasing(.35f, .1f, .7f, 1f)

private val Breath = CubicBezierEasing(.35f, 0f, .25f, 1f)

/** The D-pad and the keys when the TV is turned on. Like the two below, it starts at [now], where the last one was. */
fun breathIn(now: Float) = keyframes {
    durationMillis = 550
    now at 0 using Breath
    .97f at 165 using Breath
    1.006f at 396 using Breath
}

/** The same when the TV is turned off. */
fun breathOut(now: Float) = keyframes {
    durationMillis = 550
    now at 0 using Breath
    .965f at 250 using Breath
}

/** How bright half of the volume bar stays after a step, when the TV does not know how loud it is. */
const val STEP_AFTERGLOW = .45f

/** How strong the light on the edge of Power is, after a press. */
fun pulse(now: Float) = keyframes {
    durationMillis = 700
    now at 0 using EaseOut
    .6f at 154 using EaseOut
}
