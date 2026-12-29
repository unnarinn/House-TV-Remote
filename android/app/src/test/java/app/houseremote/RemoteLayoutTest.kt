package app.houseremote

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteLayoutTest {

    /**
     * In a lower window the D-pad stops at its least size and lies over what is next to it. In a narrower one the spots
     * lie over the D-pad.
     */
    @Test
    fun `nothing touches anything else on a phone or in half of its screen`() {
        val places = listOf(null) + BarPlace.entries
        for (width in 288..398 step 10) for (height in 200..900 step 10) for (place in places) {
            for ((what, room) in RemoteLayout(width.dp, height.dp, place).gaps(width.dp, place)) {
                assertTrue("$what are $room apart at $width x $height, bar $place", room > 0)
            }
        }
    }

    @Test
    fun `there is room for the title of a video on every phone`() {
        val places = listOf(null) + BarPlace.entries
        for (width in 288..398 step 10) for (height in 380..900 step 10) for (place in places) {
            assertTrue("$width x $height, bar $place", RemoteLayout(width.dp, height.dp, place).fitsVideo)
        }
    }

    /** On the narrowest phones there is too little room for that with the bar next to the D-pad. */
    @Test
    fun `the keys round the D-pad are halfway on every phone`() {
        val places = listOf(null) + BarPlace.entries
        for (width in 288..398 step 10) for (height in 480..900 step 10) for (place in places) {
            if (width < 328 && (place == BarPlace.AboveHome || place == BarPlace.AboveDial)) continue
            val gaps = RemoteLayout(width.dp, height.dp, place).gaps(width.dp, place)
            fun assertSame(one: String, other: String) =
                assertEquals("$one, $width x $height, bar $place", gaps.getValue(other), gaps.getValue(one), 1.5f)
            val under = if (place == BarPlace.AboveHome) "the lower spots and the bar" else "the lower spots and Back"
            assertSame("the lower spots and the D-pad", under)
            if (place == BarPlace.AboveDial) {
                assertSame("the upper spots and the D-pad", "the bar and the upper spots")
                assertSame("the line and the bar", "the bar and the upper spots")
                assertSame(under, "the bar and the upper spots")
            } else {
                assertSame("the upper spots and the D-pad", "the line and the upper spots")
            }
        }
    }

    private fun RemoteLayout.gaps(width: Dp, place: BarPlace?): Map<String, Float> {
        val aside = (width / 2 - Sizes.besideSpot - spotSize / 2).value
        val middle = dial + dialSize / 2
        fun toDial(spot: Dp) = hypot(aside, (spot + spotSize / 2 - middle).value) - (dialSize / 2 + spotSize / 2).value
        val upperEnd = upperSpots + spotSize
        val lowerEnd = lowerSpots + spotSize
        val dialEnd = dial + dialSize
        val barSize = Sizes.bar * scale
        // The name on a card comes further down than the top row.
        val name = CardParts.name * (1 - CardParts.NAME_UP) - Sizes.top * (1 - CardParts.NAME_UP)
        val line = Sizes.toLine + Sizes.line
        val videoEnd = video + Sizes.video
        return buildMap {
            if (fitsVideo) put("the title of a video and the D-pad", (dial - videoEnd).value)
            put("the upper spots and the D-pad", toDial(upperSpots))
            put("the upper spots and the D-pad on a card", toDial(upperOnCard))
            put("the lower spots and the D-pad", toDial(lowerSpots))
            put("the upper and the lower spots", (lowerSpots - upperEnd).value)
            put("the D-pad and Home", (home - dialEnd).value)
            if (place == BarPlace.AboveHome) {
                put("the lower spots and the bar", (bar - lowerEnd).value)
                put("the D-pad and the bar", (bar - dialEnd).value)
                put("the D-pad and the bar alone", (barAlone - dialEnd).value)
                put("the bar and Home", (home - bar - barSize).value)
            } else {
                put("the lower spots and Back", (home + (Sizes.home - Sizes.back) / 2 * scale - lowerEnd).value)
            }
            if (place == BarPlace.AboveDial) {
                put("the name and the bar", (bar - name).value)
                put("the line and the bar", (bar - line).value)
                put("the bar and the upper spots", (upperSpots - bar - barSize).value)
                if (fitsVideo) {
                    put("the bar and the title of a video", (video - bar - barSize).value)
                    put("the bar alone and the title of a video", (videoAlone - barAlone - barSize).value)
                    put("the title beside the bar alone and the D-pad", (dial - videoAlone - Sizes.video).value)
                }
                put("the bar alone and the D-pad", (dial - barAlone - barSize).value)
            } else {
                put("the name and the upper spots", (upperOnCard - name).value)
                put("the line and the upper spots", (upperSpots - line).value)
                put("the line and the D-pad", (dial - line).value)
            }
        }
    }
}
