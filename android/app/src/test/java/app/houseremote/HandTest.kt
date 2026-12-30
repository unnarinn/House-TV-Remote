package app.houseremote

import android.view.KeyEvent
import app.houseremote.protocol.Press
import app.houseremote.protocol.TvApp
import app.houseremote.protocol.TvConnection
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SHIELD_PICTURE = "com.tcl.tv"
private const val INPUT_BAR = "com.tcl.suspension"
private const val NETFLIX = "com.netflix.ninja"

/** The Shield's remote is in the hand, and has keys for the Google TV that shows its picture. */
@OptIn(ExperimentalCoroutinesApi::class)
class HandTest {

    private val shieldLink = FakeLink("SHIELD Android TV")
    private val googleLink = FakeLink("Smart TV Pro")
    private lateinit var shield: Tv
    private lateinit var google: Tv
    private lateinit var hand: Hand
    private var saves = 0

    private fun TestScope.connected(key: String, link: FakeLink): Tv {
        lateinit var made: Tv
        val connection =
            TvConnection(backgroundScope, { currentTime }, onApp = { hand.shows(made, it) }) {
                if (link.canOpen) link else throw IOException("away")
            }
        made = Tv(SavedTv(key, key, "", null, 0), connection, neverAsked(), "")
        connection.networkFound()
        connection.show()
        return made
    }

    private fun test(body: suspend TestScope.() -> Unit) = runTest {
        shield = connected("shield", shieldLink)
        google = connected("google", googleLink)
        hand = Hand(shield) { saves++ }
        runCurrent()
        body()
    }

    private fun TestScope.touch(code: Int, vararg presses: Press = arrayOf(Press.Tap)): Rest? {
        val rest = presses.map { hand.touch(Spot(OwnKey("google", code)), listOf(shield, google), it) }
        runCurrent()
        return rest.last()
    }

    private fun TestScope.googleShows(vararg apps: String) {
        apps.forEach(googleLink.tv::appShown)
        runCurrent()
    }

    @Test
    fun `a key for another TV goes there and nowhere else, and the remote stays`() = test {
        val codes =
            listOf(
                KeyEvent.KEYCODE_VOLUME_MUTE,
                KeyEvent.KEYCODE_VOLUME_UP,
                KeyEvent.KEYCODE_POWER,
                KeyEvent.KEYCODE_CHANNEL_UP,
                KeyEvent.KEYCODE_TV_INPUT_HDMI_1,
            )
        for (code in codes) touch(code)
        assertEquals(codes.map { it to Press.Tap }, googleLink.sent)
        assertEquals(emptyList<Any>(), shieldLink.sent)
        assertSame(shield, hand.tv.value)
    }

    @Test
    fun `a key that opens something to move around in flips the remote at once`() = test {
        for (code in
            listOf(
                KeyEvent.KEYCODE_TV_INPUT,
                KeyEvent.KEYCODE_SETTINGS,
                KeyEvent.KEYCODE_HOME,
                KeyEvent.KEYCODE_ALL_APPS,
                KeyEvent.KEYCODE_GUIDE,
                KeyEvent.KEYCODE_MENU,
            )) {
            hand.choose(shield)
            touch(code)
            assertSame(google, hand.tv.value)
            assertEquals(code to Press.Tap, googleLink.sent.last())
        }
    }

    @Test
    fun `an app in a spot is opened once and on its own TV, and flips to that`() = test {
        val app = TvApp(NETFLIX, "Netflix")
        val spot = Spot(OwnKey("shield", KeyEvent.KEYCODE_VOLUME_MUTE), long = OwnKey("google", NotKeys.APP, app))
        val opened = listOf(Press.Down, Press.Up).map { hand.touch(spot, listOf(shield, google), it) }
        assertEquals(listOf(Rest.Open(google, Goal.App(NETFLIX)), null), opened)
        assertSame(google, hand.tv.value)
        googleShows(SHIELD_PICTURE, NETFLIX)
        assertSame(google, hand.tv.value)
        googleShows(SHIELD_PICTURE)
        assertSame(shield, hand.tv.value)
        assertEquals(emptyList<Any>(), shieldLink.sent + googleLink.sent)
    }

    /** A TCL names its settings for half a second, and shows the menu for as long as it is used. */
    @Test
    fun `picture settings flip to their TV for good, and are not sent as a key`() = test {
        assertEquals(Rest.Open(google, Goal.PictureSettings), touch(NotKeys.PICTURE_SETTINGS))
        googleShows(SHIELD_PICTURE, "com.android.tv.settings", SHIELD_PICTURE)
        assertSame(google, hand.tv.value)
        assertEquals(emptyList<Any>(), shieldLink.sent + googleLink.sent)
    }

    /** A Shield ignores the key, and before it is connected nobody knows that it is one. */
    @Test
    fun `settings are not sent as a key to a Shield, nor to a TV that is not connected yet`() = test {
        val new = connected("new", FakeLink("SHIELD Android TV").apply { canOpen = false })
        for (tv in listOf(shield, new)) {
            hand.choose(tv)
            val spot = Spot(OwnKey(tv.saved.key, KeyEvent.KEYCODE_SETTINGS))
            val opened = listOf(Press.Tap, Press.Down, Press.Up).map { hand.touch(spot, listOf(shield, new), it) }
            val settings = Rest.Open(tv, Goal.Settings)
            assertEquals(listOf(settings, settings, null), opened)
        }
        runCurrent()
        assertEquals(emptyList<Any>(), shieldLink.sent)
    }

    @Test
    fun `a key does not flip to a TV that cannot be reached, which is tried once more at once`() = test {
        googleLink.canOpen = false
        googleLink.tv.closed()
        advanceTimeBy(5_000) // the next try is half a minute away
        val app = TvApp(NETFLIX, "Netflix")
        val spot = Spot(OwnKey("google", NotKeys.APP, app), long = OwnKey("google", KeyEvent.KEYCODE_HOME))
        for (press in listOf(Press.Tap, Press.Down)) assertEquals(
            Rest.Reach(google, Press.Tap),
            hand.touch(spot, listOf(shield, google), press),
        )
        assertEquals(Rest.Reach(google, Press.Tap), touch(NotKeys.PICTURE_SETTINGS))
        assertEquals(Rest.Reach(google, Press.Down), touch(KeyEvent.KEYCODE_HOME, Press.Down))
        assertEquals(null, touch(KeyEvent.KEYCODE_HOME, Press.Up))
        assertEquals(null, touch(KeyEvent.KEYCODE_VOLUME_MUTE))
        assertSame(shield, hand.tv.value)
        assertEquals(false, google.comesBack())

        advanceTimeBy(5_000)
        googleLink.canOpen = true
        val before = currentTime
        assertEquals(true, google.comesBack())
        assertEquals(before, currentTime)
        assertEquals(emptyList<Any>(), googleLink.sent)
        assertEquals(null, touch(KeyEvent.KEYCODE_TV_INPUT))
        assertSame(google, hand.tv.value)
    }

    /** The phone's screen says nothing about it during the first second. */
    @Test
    fun `a key does not flip to a TV that has not connected, has broken or has gone silent`() = test {
        val silentLink = FakeLink("Smart TV Pro")
        val silent = connected("silent", silentLink)
        runCurrent()
        silentLink.canOpen = false
        advanceTimeBy(7_000) // without a word for so long, a link is replaced, and this one cannot be
        runCurrent()

        googleLink.canOpen = false
        googleLink.tv.closed()
        val fresh = connected("fresh", googleLink)
        runCurrent()
        for (away in listOf(google, fresh, silent)) {
            val spot = Spot(OwnKey(away.saved.key, KeyEvent.KEYCODE_HOME))
            val rest = hand.touch(spot, listOf(shield, google, fresh, silent), Press.Tap)
            assertEquals(Rest.Reach(away, Press.Tap), rest)
        }
        assertSame(shield, hand.tv.value)
    }

    @Test
    fun `held, it flips when the finger lifts, and back all the same`() = test {
        touch(KeyEvent.KEYCODE_HOME, Press.Down)
        assertSame(shield, hand.tv.value)
        googleShows(SHIELD_PICTURE, INPUT_BAR)
        touch(KeyEvent.KEYCODE_HOME, Press.Up)
        assertSame(google, hand.tv.value)
        assertEquals(listOf(KeyEvent.KEYCODE_HOME to Press.Down, KeyEvent.KEYCODE_HOME to Press.Up), googleLink.sent)
        googleShows(SHIELD_PICTURE)
        assertSame(shield, hand.tv.value)
    }

    @Test
    fun `it flips back when the TV shows again what it showed before`() = test {
        touch(KeyEvent.KEYCODE_TV_INPUT)
        googleShows(SHIELD_PICTURE, SHIELD_PICTURE, INPUT_BAR)
        assertSame(google, hand.tv.value)
        googleShows(SHIELD_PICTURE)
        assertSame(shield, hand.tv.value)
    }

    @Test
    fun `it stays while something else is opened there`() = test {
        touch(KeyEvent.KEYCODE_HOME)
        googleShows(SHIELD_PICTURE, "launcher", NETFLIX)
        assertSame(google, hand.tv.value)
        googleShows(SHIELD_PICTURE)
        assertSame(shield, hand.tv.value)
    }

    /** The input bar closes by itself after 15 s, also while an app is being picked on the phone. */
    @Test
    fun `it does not flip back under something that is open on the phone`() = test {
        touch(KeyEvent.KEYCODE_TV_INPUT)
        googleShows(SHIELD_PICTURE, INPUT_BAR)
        hand.cover(true)
        googleShows(SHIELD_PICTURE)
        assertSame(google, hand.tv.value)
        hand.opensMore()
        hand.cover(false)
        assertSame(google, hand.tv.value)
        googleShows(NETFLIX, SHIELD_PICTURE)
        assertSame(shield, hand.tv.value)
    }

    @Test
    fun `choosing a TV by hand cancels the flip back, also when it is the same one`() = test {
        touch(KeyEvent.KEYCODE_TV_INPUT)
        googleShows(SHIELD_PICTURE, INPUT_BAR)
        hand.choose(google)
        googleShows(SHIELD_PICTURE)
        assertSame(google, hand.tv.value)
    }

    /** So that the app does not start with the other TV when it is closed in between. */
    @Test
    fun `the TV to go back to is the one that is saved`() = test {
        touch(KeyEvent.KEYCODE_TV_INPUT)
        assertSame(shield, hand.last)
        assertEquals(0, saves)
        hand.choose(google)
        assertSame(google, hand.last)
        assertEquals(1, saves)
    }

    @Test
    fun `held volume for another TV goes on in single steps until it is let go`() = test {
        for (code in listOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN)) {
            googleLink.sent.clear()
            touch(code, Press.Tap, Press.Down)
            advanceTimeBy(1_100)
            touch(code, Press.Up)
            val steps = googleLink.sent.size
            assertTrue("$steps steps", steps > 2)
            advanceTimeBy(2_000)
            assertEquals(List(steps) { code to Press.Tap }, googleLink.sent)
        }
    }

    @Test
    fun `a volume button of the phone changes one TV until it is let go, and no other when the remote flips`() = test {
        touch(KeyEvent.KEYCODE_TV_INPUT)
        googleShows(SHIELD_PICTURE, INPUT_BAR)
        googleLink.sent.clear()
        repeat(2) { hand.volumeButton(KeyEvent.KEYCODE_VOLUME_UP, repeat = it) }
        advanceTimeBy(1_000)
        hand.letVolumeGo(KeyEvent.KEYCODE_VOLUME_UP)
        runCurrent()
        val steps = googleLink.sent.size
        assertEquals(true, steps > 2)
        advanceTimeBy(2_000)
        assertEquals(steps, googleLink.sent.size)

        googleLink.sent.clear()
        hand.volumeButton(KeyEvent.KEYCODE_VOLUME_UP, repeat = 0)
        googleShows(SHIELD_PICTURE)
        assertSame(shield, hand.tv.value)
        hand.volumeButton(KeyEvent.KEYCODE_VOLUME_UP, repeat = 1)
        advanceTimeBy(2_000)
        assertEquals(listOf(KeyEvent.KEYCODE_VOLUME_UP to Press.Tap), googleLink.sent)
        assertEquals(emptyList<Any>(), shieldLink.sent)
    }

    @Test
    fun `nothing goes on on another TV when the connection breaks or another remote is taken`() = test {
        touch(KeyEvent.KEYCODE_VOLUME_DOWN, Press.Tap, Press.Down)
        google.connection.networkLost()
        runCurrent()
        googleLink.sent.clear()
        google.connection.networkFound()
        advanceTimeBy(2_000)
        assertEquals(emptyList<Any>(), googleLink.sent)

        touch(KeyEvent.KEYCODE_VOLUME_DOWN, Press.Tap, Press.Down)
        hand.choose(shield)
        runCurrent()
        googleLink.sent.clear()
        advanceTimeBy(2_000)
        assertEquals(emptyList<Any>(), googleLink.sent)

        touch(KeyEvent.KEYCODE_BACK, Press.Down)
        hand.choose(shield)
        runCurrent()
        assertEquals(listOf(KeyEvent.KEYCODE_BACK to Press.Down, KeyEvent.KEYCODE_BACK to Press.Up), googleLink.sent)
    }
}
