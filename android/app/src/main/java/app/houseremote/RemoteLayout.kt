package app.houseremote

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import kotlin.math.sqrt

/** How far the keys shrink on a low screen before the D-pad does. */
private const val LEAST_KEYS = .6f

/**
 * Where everything under the top row of a remote stands, in a room of [width] and [height], with the favorites bar at
 * its [place] or without one. What is not said to be a size is how far from the top of that room it begins.
 */
class RemoteLayout(width: Dp, height: Dp, place: BarPlace?) {

    private val isOverDial = place == BarPlace.AboveDial
    private val widest = width * DialParts.SHARE
    private val allKeys = if (isOverDial) Sizes.home + Sizes.bar else Sizes.keys

    /** Where the line under the top row ends. */
    private val underLine = Sizes.toLine + Sizes.line

    /** The highest that the spots or the bar begin on a card, where the name comes further down than that line. */
    private val highest = CardParts.nameDown + Sizes.leastFromRow
    private val overBar = if (isOverDial) highest else 0.dp

    /** How much of their size the keys have. */
    val scale = ((height - widest - Sizes.aroundDial - overBar) / allKeys).coerceIn(LEAST_KEYS, 1f)

    private val barSize = Sizes.bar * scale

    /** Back, Home and Voice, and under them Keyboard and Apps when there is no bar. */
    val home = height - (if (place == null || place == BarPlace.Bottom) Sizes.keys else Sizes.home) * scale

    /** What is under the D-pad, and what is under the spots. The keys beside Home are lower than Home. */
    private val end = if (place == BarPlace.AboveHome) height - Sizes.keys * scale else home
    private val bottom = if (place == BarPlace.AboveHome) end else home + (Sizes.home - Sizes.back) / 2 * scale

    /**
     * The size of the D-pad. In a small part of a split screen there may be no room for it at all. Then it lies over
     * what is next to it.
     */
    val dialSize =
        min(widest, end - overBar - (if (isOverDial) barSize else 0.dp) - Sizes.aroundDial)
            .coerceAtLeast(Sizes.leastDial)

    /** From the middle of the D-pad to the outer side of the spots. */
    private val toSide = width / 2 - Sizes.besideSpot

    /** The bar, where it leaves room for the spots beside it. */
    val bar =
        when (place) {
            null,
            BarPlace.Bottom -> height - barSize
            BarPlace.AboveHome -> end
            BarPlace.AboveDial -> overDial()
        }

    /** What is above the D-pad and the spots. */
    private val top = if (isOverDial) bar + barSize else underLine

    /** Under the bar it is midway between the upper and the lower spots. */
    val dial =
        if (isOverDial) (top + bottom - dialSize) / 2 else ((end - dialSize) * Sizes.ABOVE_DIAL).coerceAtLeast(0.dp)

    /** The bar without spots beside it: midway between the D-pad and what is on its other side. */
    val barAlone =
        when (place) {
            BarPlace.AboveHome -> (dial + dialSize + home - barSize) / 2
            BarPlace.AboveDial -> (underLine + dial - barSize) / 2
            else -> bar
        }

    private val above = dial + dialSize / 2 - top
    private val below = bottom - dial - dialSize / 2
    private val leastAbove = if (isOverDial) Sizes.leastFromRow else highest - underLine

    /** The size of a spot. Two of them stand over each other, so with very little room they get smaller too. */
    val spotSize =
        min(Sizes.spot, min(above - leastAbove, below - Sizes.leastFromRow) - Sizes.leastFromRow / 2)
            .coerceAtLeast(0.dp)

    /** The spots above the D-pad, on the remote and on a card, and those under it. */
    val upperSpots = top + toRow(above)
    val upperOnCard = if (isOverDial) upperSpots else upperSpots.coerceAtLeast(highest)
    val lowerSpots = bottom - toRow(below) - spotSize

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
     * Where the bar over the D-pad begins: as far under the line as the spots are under the bar, and as the D-pad is
     * from those. Where the D-pad is small it stays higher, to leave the spots and the title of a video their room.
     */
    private fun overDial(): Dp {
        val free = bottom - underLine - barSize
        // When the bar goes down one step, the spots go down two and the middle of the D-pad half a step.
        val even = halfway(free / 2, Sizes.spot, steps = 1.5f)
        val forSpots = (free - Sizes.spot * 2) / 4
        val forVideo = free - dialSize - (Sizes.video + Sizes.leastFromRow * 2) * 2
        return (underLine + minOf(even, forSpots, forVideo)).coerceAtLeast(highest)
    }

    /**
     * How far a spot stands from the row on its side, when the middle of the D-pad is [room] away from that: halfway to
     * the D-pad. Beside a small one it stops at two thirds of the way to that middle, so that the upper and the lower
     * spot stay apart.
     */
    private fun toRow(room: Dp) =
        min(halfway(room, spotSize), (room - spotSize) * 2 / 3).coerceAtLeast(Sizes.leastFromRow)

    /**
     * How far a spot of [size] is from the row on its side when it is as far from the round edge of the D-pad, whose
     * middle is [room] away. With each step away from the row it gets this many [steps] nearer to the level of that
     * middle.
     */
    private fun halfway(room: Dp, size: Dp, steps: Float = 1f): Dp {
        val aside = (toSide - size / 2).value
        val up = (room - size / 2).value
        val touching = ((dialSize + size) / 2).value
        // The distance d solves (touching + d)² = aside² + (up - steps * d)².
        val half = touching + steps * up
        val rest = up * up + aside * aside - touching * touching
        // Below zero there is no such place, because the D-pad is too small to come that near. The others decide then.
        val root = sqrt((half * half - (steps * steps - 1) * rest).coerceAtLeast(0f))
        return (rest / (half + root)).dp
    }
}
