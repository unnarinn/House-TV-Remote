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
    fun `an app, picture settings and Keyboard wait for the finger to lift, and volume does not`() {
        assertEquals(Hold.No, Spot(netflix).hold)
        assertEquals(Hold.No, Spot(OwnKey("tv", Code.PICTURE_SETTINGS)).hold)
        assertEquals(Hold.No, keyboard.hold)
        assertEquals(Hold.Repeat, Spot(OwnKey("tv", Code.LOUDER)).hold)
        assertEquals(Hold.Repeat, Spot(OwnKey("tv", Code.QUIETER)).hold)
    }

    private fun TestScope.tv(key: String, vararg spots: Spot) =
        Tv(
            SavedTv(key, key, "", null, 0, spots = spots.toList()),
            TvConnection(backgroundScope, { 0 }) { error("") },
            neverAsked(),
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
        reset.saved = reset.saved.copy(favorites = Favorites().with(netflix, 1))
        val new = tv("new", *reset.saved.spots.toTypedArray())
        new.saved = new.saved.copy(favorites = reset.saved.favorites)
        assertEquals(listOf(shield, new), listOf(shield, reset).with(new, inPlaceOf = reset))
        assertEquals(listOf(Spot(input.copy(tv = "new"), settings), Spot(netflix.copy(tv = "new"))), shield.saved.spots)
        assertEquals(listOf(Spot(input.copy(tv = "new"), settings)), new.saved.spots)
        assertEquals(Favorites().with(netflix.copy(tv = "new"), 1), new.saved.favorites)
    }

    private val keyboard = Spot(OwnKey("tv", Code.KEYBOARD))
    private val apps = Spot(OwnKey("tv", Code.APPS))

    private fun saved(vararg spots: Spot) = SavedTv("tv", "tv", "", null, 0, spots = spots.toList())

    @Test
    fun `Keyboard and Apps take the empty spots under the D-pad, and leave them with the favorites bar`() {
        val before = saved(Spot(input), Spot(), Spot(), Spot())
        val with = before.withBar(replaces = false)
        assertEquals(listOf(Spot(input), Spot(), keyboard, apps), with.spots)
        assertEquals(before.spots, with.withoutBar().spots)
    }

    /** One that has only a key for a long press looks filled too, and would lose that. */
    @Test
    fun `Keyboard and Apps replace a key only when they may`() {
        val before = saved(Spot(), Spot(), Spot(long = settings), Spot())
        assertEquals(listOf(Code.KEYBOARD to Spot(long = settings)), before.replaced)
        assertEquals(listOf(Spot(), Spot(), Spot(long = settings), apps), before.withBar(replaces = false).spots)
        assertEquals(listOf(Spot(), Spot(), keyboard, apps), before.withBar(replaces = true).spots)
    }

    @Test
    fun `a favorite that is put somewhere else changes places`() {
        val bar = Favorites().with(netflix, 0).with(input, 1)
        assertEquals(listOf(input, netflix, null, null, null), bar.with(netflix, 1).keys)
        assertEquals(listOf(null, input, netflix, null, null), bar.with(netflix, 2).keys)
    }

    /** A code that is missing or there twice would be hard to see among so many. */
    @Test
    fun `every key of the remote standard is offered once, and so are picture settings`() {
        val offered = KeyGroups.flatMap { group -> group.keys.map { it.code } }
        assertEquals(listOf(Code.PICTURE_SETTINGS) + (0..304), offered.sorted())
    }
}
