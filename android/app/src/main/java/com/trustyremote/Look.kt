package com.trustyremote

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The colours of everything on the screen. A pair is a gradient from top to bottom. */
class Look(
    val screen: Color,
    val dial: Pair<Color, Color>,
    val key: Pair<Color, Color>,
    val pill: Pair<Color, Color>,
    val topEdge: Color,
    val select: Pair<Color, Color>,
    val selectPressed: Pair<Color, Color>,
    val selectWaiting: Color,
    val loading: Color,
    val ink: Color,
    val quiet: Color,
    val waiting: Color,
    val chosen: Pair<Color, Color>,
    val onChosen: Color,
    val sheet: Color,
    val sheetEdge: Color,
    val pressed: Color,
    val glow: Color,
)

private val Dark =
    Look(
        screen = Color.Black,
        dial = Color(0xff1c1c1e) to Color(0xff141416),
        key = Color(0xff1a1a1c) to Color(0xff131315),
        pill = Color(0xff161618) to Color(0xff131315),
        topEdge = Color(0x12ffffff),
        select = Color(0xff5b5c61) to Color(0xff6a6b70),
        selectPressed = Color(0xff76787e) to Color(0xff8a8b92),
        selectWaiting = Color(0xff0a0a0b),
        loading = Color.White,
        ink = Color(0xfff1f2f4),
        quiet = Color(0xff9a9ca1),
        waiting = Color(0xff7d7f85),
        chosen = Color.White to Color(0xffececee),
        onChosen = Color(0xff17181a),
        sheet = Color(0xff0e0e10),
        sheetEdge = Color(0x12ffffff),
        pressed = Color(0x33ffffff),
        glow = Color(0x3dffffff),
    )

private val Light =
    Look(
        screen = Color.White,
        dial = Color(0xfff0f1f3) to Color(0xfff0f1f3),
        key = Color(0xfff0f1f3) to Color(0xfff0f1f3),
        pill = Color(0xfff0f1f3) to Color(0xfff0f1f3),
        topEdge = Color.Transparent,
        select = Color(0xffc5c9ce) to Color(0xffbbbfc5),
        selectPressed = Color(0xffb1b5b9) to Color(0xffa8acb1),
        selectWaiting = Color.White,
        loading = Color(0xff1b1c1f),
        ink = Color(0xff1b1c1f),
        quiet = Color(0xff61646b),
        waiting = Color(0xff85888f),
        chosen = Color(0xff1b1c1f) to Color(0xff1b1c1f),
        onChosen = Color.White,
        sheet = Color.White,
        sheetEdge = Color(0xffe3e5e8),
        pressed = Color(0xffdfe1e4),
        glow = Color(0x2114161a),
    )

val LocalLook = staticCompositionLocalOf<Look> { error("no look") }

@Composable fun lookOfThePhone() = if (isSystemInDarkTheme()) Dark else Light

private val Sans = FontFamily(listOf(550, 570, 600).map(::sans))

@OptIn(ExperimentalTextApi::class)
private fun sans(weight: Int) =
    Font(
        R.font.instrument_sans,
        FontWeight(weight),
        variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
    )

/** The text styles. */
object Type {
    val tvName = style(18, 600)
    val tvState = style(13, 550)
    val tvStateInList = style(14, 550)
    val button = style(17, 570)
    val codeKey = style(20, 570)
    val code = style(24, 600)

    private fun style(size: Int, weight: Int) =
        TextStyle(fontSize = size.sp, fontWeight = FontWeight(weight), fontFamily = Sans)
}

/** The sizes, for a screen 390 wide. */
object Sizes {
    val widest = 430.dp
    val side = 16.dp
    val top = 12.dp
    val gap = 8.dp
    val rowGap = 6.dp

    val button = 56.dp
    val row = 60.dp
    val rowText = 22.dp

    val outerCorner = 28.dp
    val innerCorner = 10.dp
    val sheetCorner = 36.dp

    /** The thin light line on top edges, and how far down it fades. */
    val edgeLine = 2.dp
    val edgeFade = 12.dp

    val topIcon = 27.dp
    val openIcon = 22.dp
    val keyIcon = 36.dp
    val volumeIcon = 38.dp
    val eraseIcon = 28.dp

    /** Room beside the TV's name for the arrow. */
    val besideName = 38.dp
    val aboveName = 4.dp

    /** The least room above and below the D-pad, together. */
    val aroundDial = 32.dp
    val lowestKeys = 136.dp
    val highestKeys = 210.dp

    val sheetTop = 18.dp
    val sheetTextSide = 4.dp
    val sheetText = 14.dp
    val sheetLoading = 30.dp
    val codeEdge = 1.5.dp
    val codeEdgeNext = 2.dp
}

/** The D-pad, in parts of its own width of [WIDTH]. */
object DialParts {
    const val WIDTH = 358f
    const val SELECT = 142
    const val SELECT_WITH_GAP = 150
    const val LOADING = 154
    const val LOADING_LINE = 5.5f
    const val ARROW = 42
    const val ARROW_TO_EDGE = 30
    const val ARROW_SPOKEN = 13
}
