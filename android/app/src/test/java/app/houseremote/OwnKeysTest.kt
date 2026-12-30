package app.houseremote

import android.view.KeyEvent
import app.houseremote.protocol.Press
import app.houseremote.protocol.TvApp
import org.junit.Assert.assertEquals
import org.junit.Test

class OwnKeysTest {

    private val input = OwnKey("tv", KeyEvent.KEYCODE_TV_INPUT)
    private val settings = OwnKey("shield", KeyEvent.KEYCODE_SETTINGS)
    private val netflix = OwnKey("tv", NotKeys.APP, TvApp("com.netflix.ninja", "Netflix"))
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
        assertEquals(Hold.No, Spot(OwnKey("tv", NotKeys.PICTURE_SETTINGS)).hold)
        assertEquals(Hold.No, keyboard.hold)
        assertEquals(Hold.Repeat, Spot(OwnKey("tv", KeyEvent.KEYCODE_VOLUME_UP)).hold)
        assertEquals(Hold.Repeat, Spot(OwnKey("tv", KeyEvent.KEYCODE_VOLUME_DOWN)).hold)
    }

    private fun saved(vararg spots: Spot) = SavedTv("tv", "tv", "", null, 0, spots = spots.toList())

    @Test
    fun `the keys for a TV leave with it, and those for others stay`() {
        val before = saved(Spot(input, settings), Spot(netflix)).copy(favorites = Favorites().with(netflix, 1))
        val after = before.withoutKeysFor("tv")
        assertEquals(listOf(Spot(long = settings), Spot()), after.spots)
        assertEquals(Favorites(), after.favorites)
    }

    @Test
    fun `the keys for a TV that was reset are for it again, also on its own remote, and those for others stay`() {
        val before = saved(Spot(input, settings), Spot(netflix)).copy(favorites = Favorites().with(netflix, 1))
        val after = before.afterReset(key = "new", host = "")
        assertEquals("new", after.key)
        assertEquals(listOf(Spot(input.copy(tv = "new"), settings), Spot(netflix.copy(tv = "new"))), after.spots)
        assertEquals(Favorites().with(netflix.copy(tv = "new"), 1), after.favorites)
    }

    private val keyboard = Spot(OwnKey("tv", NotKeys.KEYBOARD))
    private val apps = Spot(OwnKey("tv", NotKeys.APPS))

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
        assertEquals(listOf(NotKeys.KEYBOARD to Spot(long = settings)), before.replaced)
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
        assertEquals(listOf(NotKeys.PICTURE_SETTINGS) + (0..304), offered.sorted())
    }
}
