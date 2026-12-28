package app.houseremote

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min

/** How far the keys shrink on a low screen before the D-pad does. */
private const val LEAST_KEYS = .6f

/**
 * Where everything under the top row of a remote stands, in a room of [width] and [height], with the favorites bar at
 * its [place] or without one. What is not said to be a size is how far from the top of that room it begins.
 */
class RemoteLayout(width: Dp, height: Dp, place: BarPlace?) {

    private val isOverDial = place == BarPlace.AboveDial
    private val widest = width * DialParts.SHARE
    private val allKeys = if (isOverDial) Sizes.home + Sizes.fromRow + Sizes.bar else Sizes.keys

    /** How much of their size the keys have. */
    val scale = ((height - widest - Sizes.aroundDial) / allKeys).coerceIn(LEAST_KEYS, 1f)

    private val barSize = Sizes.bar * scale

    /** Back, Home and Voice, and under them Keyboard and Apps when there is no bar. */
    val home = height - (if (place == null || place == BarPlace.Bottom) Sizes.keys else Sizes.home) * scale

    /** The bar, where it leaves room for the spots beside it. */
    val bar =
        when (place) {
            null,
            BarPlace.Bottom -> height - barSize
            BarPlace.AboveHome -> height - Sizes.keys * scale
            BarPlace.AboveDial -> max(Sizes.fromRow * scale, CardParts.nameDown + Sizes.leastFromRow)
        }

    /** What the D-pad and the spots stand between. The keys beside Home are lower than Home. */
    private val top = if (isOverDial) bar + barSize else 0.dp
    private val end = if (place == BarPlace.AboveHome) bar else home
    private val bottom = if (place == BarPlace.AboveHome) bar else home + (Sizes.home - Sizes.back) / 2 * scale

    /** The size of the D-pad. In a small part of a split screen there may be no room for it at all. */
    val dialSize = min(widest, end - top - Sizes.aroundDial).coerceAtLeast(Sizes.leastDial)

    /** Under the bar it is midway between the upper and the lower spots. */
    val dial =
        if (isOverDial) (top + bottom - dialSize) / 2 else ((end - dialSize) * Sizes.ABOVE_DIAL).coerceAtLeast(0.dp)

    /** The bar without spots beside it: midway between the D-pad and what is on its other side. */
    val barAlone =
        when (place) {
            BarPlace.AboveHome -> (dial + dialSize + home - barSize) / 2
            BarPlace.AboveDial -> (dial - barSize) / 2
            else -> bar
        }

    private val above = dial + dialSize / 2 - top
    private val below = bottom - dial - dialSize / 2
    private val leastAbove = if (isOverDial) Sizes.leastFromRow else CardParts.nameDown + Sizes.leastFromRow

    /** The size of a spot. Two of them stand over each other, so with very little room they get smaller too. */
    val spotSize =
        min(Sizes.spot, min(above - leastAbove, below - Sizes.leastFromRow) - Sizes.leastFromRow / 2)
            .coerceAtLeast(0.dp)

    /** The spots above the D-pad, and those under it. */
    val upperSpots = top + toRow(above, leastAbove, width)
    val lowerSpots = bottom - toRow(below, Sizes.leastFromRow, width) - spotSize

    /** The title of what is playing: right under the line, or level with the upper spots when the bar is there. */
    val video =
        if (isOverDial) min(upperSpots + (spotSize - Sizes.video) / 2, dial - Sizes.video - Sizes.leastFromRow)
        else Sizes.toVideo

    /** The same without spots beside the bar: midway between the bar and the D-pad. */
    val videoAlone = if (isOverDial) (barAlone + barSize + dial - Sizes.video) / 2 else video

    /** Whether there is room for it, which a low part of a split screen does not have. */
    val fitsVideo =
        video + Sizes.video < dial && (!isOverDial || (video > bar + barSize && videoAlone > barAlone + barSize))

    /** How far down a finger can pull that line. */
    val seekEnd = if (isOverDial) min(bar, barAlone) else min(video + Sizes.video + Sizes.underVideo, dial)

    /**
     * How far a spot stands from the row on its side, when the middle of the D-pad is [room] away from that. On a low
     * screen it is less, so that the spot does not come nearer to the D-pad than to the row.
     */
    private fun toRow(room: Dp, least: Dp, width: Dp): Dp {
        val aside = (width / 2 - Sizes.besideSpot - spotSize / 2).value
        val up = (room - spotSize / 2).value
        val touching = (dialSize / 2 + spotSize / 2).value
        val same = ((up * up + aside * aside - touching * touching) / (2 * (up + touching))).dp
        return min(min(Sizes.fromRow, same), room - spotSize - Sizes.leastFromRow / 2).coerceAtLeast(least)
    }
}
