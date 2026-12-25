package app.houseremote

import app.houseremote.protocol.Press
import app.houseremote.protocol.TvApp
import app.houseremote.protocol.TvConnection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OwnKeysTest {

    private val input = OwnKey("tv", Code.INPUT)
    private val settings = OwnKey("shield", Code.SETTINGS)
    private val netflix = OwnKey("tv", Code.APP, TvApp("com.netflix.ninja", "Netflix"))
    private val held = listOf(Press.Down, Press.Up)

    private fun Spot.doesAll(touches: List<Press>) = touches.mapNotNull(::does)

    @Test
    fun `held, a spot with a key for that does it once, and not the single press`() {
        val spot = Spot(input, settings)
        assertEquals(Hold.Open, spot.hold)
        assertEquals(listOf(settings to Press.Tap), spot.doesAll(held))
        assertEquals(listOf(input to Press.Tap), spot.doesAll(listOf(Press.Tap)))
        assertEquals(emptyList<Any>(), Spot(long = settings).doesAll(listOf(Press.Tap)))
    }

    @Test
    fun `held, a spot without one gives the TV a real long press`() {
        val spot = Spot(settings)
        assertEquals(Hold.LongPress, spot.hold)
        assertEquals(listOf(settings to Press.Down, settings to Press.Up), spot.doesAll(held))
    }

    @Test
    fun `an app waits for the finger to lift, and volume does not`() {
        assertEquals(Hold.No, Spot(netflix).hold)
        assertEquals(Hold.Repeat, Spot(OwnKey("tv", Code.LOUDER)).hold)
        assertEquals(Hold.Repeat, Spot(OwnKey("tv", Code.QUIETER)).hold)
    }

    private fun TestScope.tv(key: String, vararg spots: Spot) =
        Tv(
            SavedTv(key, key, "", null, 0, spots = spots.toList()),
            TvConnection(backgroundScope, { 0 }) { error("") },
            "",
        )

    @Test
    fun `the keys for a TV leave with it`() = runTest {
        val shield = tv("shield", Spot(input, settings), Spot(netflix))
        val gone = tv("tv")
        assertEquals(listOf(shield), listOf(shield, gone).without(gone))
        assertEquals(listOf(Spot(long = settings), Spot()), shield.saved.spots)
    }

    @Test
    fun `the keys for a TV that was reset are for it again, also those on its own remote`() = runTest {
        val shield = tv("shield", Spot(input, settings), Spot(netflix))
        val reset = tv("tv", Spot(input, settings))
        val new = tv("new", *reset.saved.spots.toTypedArray())
        assertEquals(listOf(shield, new), listOf(shield, reset).with(new, inPlaceOf = reset))
        assertEquals(listOf(Spot(input.copy(tv = "new"), settings), Spot(netflix.copy(tv = "new"))), shield.saved.spots)
        assertEquals(listOf(Spot(input.copy(tv = "new"), settings)), new.saved.spots)
    }

    /** A code that is missing or there twice would be hard to see among so many. */
    @Test
    fun `every key of the remote standard is offered once`() {
        assertEquals((0..304).toList(), KeyGroups.flatMap { group -> group.keys.map { it.code } }.sorted())
    }
}
