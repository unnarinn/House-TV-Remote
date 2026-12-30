package app.houseremote

import android.view.KeyEvent
import app.houseremote.protocol.HOUSE_TV_APPS
import app.houseremote.protocol.Press
import app.houseremote.protocol.TvApp
import app.houseremote.protocol.TvConnection
import app.houseremote.protocol.appLinks
import app.houseremote.tvapps.ListedApp
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

private const val ASKED = "housetvapps://list"

/** An app that only House TV Apps can open. */
private const val FILMS = "com.example.films"
private const val LAUNCHER = "com.google.android.apps.tv.launcherx"
private const val PLAY_STORE = "com.android.vending"

/** A home screen that is in the list, which Google's own is not. */
private const val OTHER_LAUNCHER = "com.example.launcher"

/** Longer than a TV may take to give its list. */
private const val GIVEN_UP_MS = 21_000L

/** The TV in the den is on screen. The one in the bedroom is a Google TV too. */
@OptIn(ExperimentalCoroutinesApi::class)
class GoogleTvAppsTest {

    private val denLink = FakeLink("Smart TV Pro")
    private val bedroomLink = FakeLink("Chromecast")
    private lateinit var den: Tv
    private lateinit var bedroom: Tv
    private lateinit var hand: Hand
    private lateinit var apps: GoogleTvApps

    private val panel = MutableStateFlow<Panel?>(null)
    private val lists = mutableMapOf<Tv, SavedApps>()
    private var isVisible = true

    private val known = appLinks.keys.take(2).map { TvApp(it, "Known") }
    private val linked = known.first().id
    private val byLink = Goal.App(linked)
    private val films = Goal.App(FILMS)
    private val given =
        listOf(
            ListedApp(linked, "Known"),
            ListedApp(FILMS, "Películas"),
            ListedApp(FILMS, "Películas again"),
            ListedApp(OTHER_LAUNCHER, "Launcher", is_home_screen = true),
        )
    private val list =
        listOf(
            TvApp(linked, "Known"),
            TvApp(FILMS, "Películas"),
            TvApp(OTHER_LAUNCHER, "Launcher"),
        )

    private fun TestScope.connected(key: String, link: FakeLink): Tv {
        lateinit var made: Tv
        val connection =
            TvConnection(
                backgroundScope,
                { currentTime },
                onApp = {
                    hand.shows(made, it)
                    apps.shows(made, it)
                },
                onRefused = { apps.refused(made, it) },
            ) {
                if (link.canOpen) link else throw IOException("away")
            }
        made = Tv(SavedTv(key, key, "", null, 0), connection, neverAsked(), "")
        connection.networkFound()
        connection.show()
        backgroundScope.launch {
            // A TV that is there never keeps quiet for longer.
            while (true) {
                delay(5_000)
                link.tv.heard(screenOn = null, volume = null)
            }
        }
        return made
    }

    private fun test(body: suspend TestScope.() -> Unit) = runTest {
        den = connected("den", denLink)
        bedroom = connected("bedroom", bedroomLink)
        hand = Hand(den) {}
        apps =
            GoogleTvApps(
                backgroundScope,
                { currentTime },
                hand,
                panel,
                { isVisible },
                { known },
                lists::get,
                { tv, new -> if (new == null) lists -= tv else lists[tv] = new.toSave() },
            )
        runCurrent()
        body()
    }

    /** What can come of asking a TV. */
    private enum class End {
        Given,
        Missing,
        Nothing,
    }

    private fun FakeLink.willAnswer(end: End) {
        onLink = { if (end == End.Missing) tv.refused(it) }
        answer = {
            delay(600)
            if (end == End.Given) given else awaitCancellation()
        }
    }

    /** The links that the TV got since this was asked before. The port and the key are new each time. */
    private fun FakeLink.links() = opened.map { it.substringBefore('?') }.also { opened.clear() }

    private fun TestScope.shows(tv: FakeLink, vararg names: String) {
        names.forEach(tv.tv::appShown)
        runCurrent()
    }

    private fun knownApps(tv: Tv, place: Place? = null) = Panel.Apps(tv, known, onlyKnown = true, place = place)

    private suspend fun TestScope.add(question: Panel.AddHouseTvApps, end: End, meanwhile: () -> Unit = {}) {
        (if (question.tv === den) denLink else bedroomLink).willAnswer(end)
        panel.value = question
        apps.add(question)
        meanwhile()
        advanceTimeBy(GIVEN_UP_MS)
    }

    @Test
    fun `wanted, House TV Apps is asked first, and its page only opens when it is missing`() = test {
        val page = "https://play.google.com/store/apps/details"
        for (question in listOf(Panel.AddHouseTvApps(den), Panel.AddHouseTvApps(den, knownApps(den)))) {
            add(question, End.Nothing)
            assertEquals(knownApps(den).copy(failed = true), panel.value)
            assertEquals(listOf(ASKED), denLink.links())

            add(question, End.Missing)
            assertEquals(null, panel.value)
            assertEquals(listOf(ASKED, page), denLink.links())

            add(question, End.Given)
            assertEquals(Panel.Apps(den, list), panel.value)
            assertEquals(listOf(ASKED), denLink.links())
            assertEquals(list, lists.remove(den)?.apps)
        }
    }

    @Test
    fun `nothing opens over what its user has gone on to`() = test {
        val gone =
            listOf(
                { hand.choose(bedroom) } to null,
                { panel.value = Panel.Cards } to Panel.Cards,
                { isVisible = false } to null,
            )
        for ((goOn, open) in gone) for (end in End.entries) {
            hand.choose(den)
            isVisible = true
            add(Panel.AddHouseTvApps(den), end, goOn)
            assertEquals(open, panel.value)
            assertEquals(list.takeIf { end == End.Given }, lists.remove(den)?.apps)
        }
    }

    @Test
    fun `while a place is being filled, the list comes into the open sheet`() = test {
        val sheet = knownApps(bedroom, Place.InSpot(den, 0))
        val question = Panel.AddHouseTvApps(bedroom, sheet)
        add(question, End.Nothing) { assertEquals(sheet, panel.value) }
        assertEquals(sheet.copy(failed = true), panel.value)
        add(question.copy(from = sheet.copy(failed = true)), End.Given) { assertEquals(sheet, panel.value) }
        assertEquals(sheet.copy(apps = list, onlyKnown = false), panel.value)
        assertSame(den, hand.tv.value)
    }

    @Test
    fun `it makes way for the remote that Install is pressed with`() = test {
        val question = Panel.AddHouseTvApps(bedroom, knownApps(bedroom, Place.InSpot(den, 0)))
        add(question, End.Missing) { panel.value = Panel.Cards }
        assertEquals(Panel.Cards, panel.value)
        assertSame(den, hand.tv.value)
        add(question, End.Missing)
        assertEquals(null, panel.value)
        assertSame(bedroom, hand.tv.value)
    }

    @Test
    fun `after a flip by a key, the remote stays with the TV that gets House TV Apps`() = test {
        hand.flipTo(bedroom)
        shows(bedroomLink, LAUNCHER)
        add(Panel.AddHouseTvApps(bedroom, touched = den), End.Missing)
        shows(bedroomLink, PLAY_STORE, LAUNCHER)
        assertSame(bedroom, hand.tv.value)
    }

    @Test
    fun `a list that comes answers the question that is open over the known apps`() = test {
        denLink.willAnswer(End.Given)
        panel.value = Panel.AddHouseTvApps(den, knownApps(den))
        shows(denLink, HOUSE_TV_APPS)
        advanceTimeBy(1_000)
        assertEquals(Panel.Apps(den, list), panel.value)
    }

    private fun TestScope.show(end: End, last: SavedApps?) {
        denLink.willAnswer(end)
        if (last != null) lists[den] = last
        backgroundScope.launch { apps.show(Panel.Apps(den, emptyList()), last, under = panel.value) }
        runCurrent()
    }

    @Test
    fun `apps that come after something else was opened stay away, and the TV is not asked`() = test {
        shows(denLink, LAUNCHER)
        panel.value = Panel.Cards
        apps.show(Panel.Apps(den, emptyList()), given.toSave(), under = null)
        assertEquals(Panel.Cards, panel.value)
        assertEquals(emptyList<String>(), denLink.links())
    }

    @Test
    fun `the list from last time is there at once, and then what has changed`() = test {
        val last = SavedApps(pass = null, listOf(TvApp("gone", "Gone")), homeScreens = emptySet())
        val before = Panel.Apps(den, last.apps)
        val after =
            mapOf(
                End.Given to Panel.Apps(den, list),
                End.Missing to knownApps(den),
                End.Nothing to before.copy(failed = true),
            )
        shows(denLink, LAUNCHER)
        for ((end, open) in after) {
            show(end, last)
            if (end != End.Missing) {
                assertEquals(before, panel.value)
                panel.value = null
                show(end, last) // opened again, it waits for the same answer
            }
            advanceTimeBy(GIVEN_UP_MS)
            assertEquals(listOf(ASKED), denLink.links())
            assertEquals(open, panel.value)
            assertEquals(open.apps.takeUnless { open.onlyKnown }, lists[den]?.apps)
        }
    }

    @Test
    fun `a TV is not asked while one of its apps is on the screen, as that would pause it`() = test {
        val last = (given + ListedApp(PLAY_STORE, "Play Store")).toSave()
        for ((app, asked) in
            listOf(
                FILMS to false,
                LAUNCHER to true,
                OTHER_LAUNCHER to true,
                PLAY_STORE to true,
                "new" to true,
                linked to false,
            )) {
            shows(denLink, app)
            show(End.Nothing, last)
            advanceTimeBy(GIVEN_UP_MS)
            assertEquals(app, if (asked) listOf(ASKED) else emptyList(), denLink.links())
            assertEquals(Panel.Apps(den, last.apps, failed = asked), panel.value)
        }
    }

    @Test
    fun `a TV is not asked before it has named the app on its screen`() = test {
        for ((app, asked) in listOf(FILMS to false, LAUNCHER to true)) {
            // Taken off the screen and put back, the TV has to name its app again.
            hand.choose(bedroom)
            hand.choose(den)
            show(End.Nothing, given.toSave())
            advanceTimeBy(500)
            assertEquals(emptyList<String>(), denLink.links())
            shows(denLink, app)
            assertEquals(app, if (asked) listOf(ASKED) else emptyList(), denLink.links())
        }
    }

    @Test
    fun `a TV that is not on screen is never asked, and the sheet only says when it is away`() = test {
        val last = given.toSave()
        val sheet = Panel.Apps(bedroom, last.apps, place = Place.InSpot(den, 0))
        for (isAway in listOf(false, true, false)) {
            bedroomLink.canOpen = !isAway
            if (isAway) {
                bedroomLink.tv.closed()
                advanceTimeBy(5_000) // the next try is half a minute away
            }
            apps.show(sheet, last, under = panel.value)
            assertEquals(sheet.copy(failed = isAway), panel.value)
            assertEquals(emptyList<String>(), bedroomLink.links())
        }
    }

    @Test
    fun `a TV that has not said which app is its home screen is asked over any of them`() = test {
        shows(denLink, FILMS)
        show(End.Given, SavedApps(pass = null, list))
        advanceTimeBy(1_000)
        assertEquals(listOf(ASKED), denLink.links())
        assertEquals(setOf(OTHER_LAUNCHER), lists[den]?.homeScreens)
    }

    @Test
    fun `a TV without a list is only asked when House TV Apps was wanted there, and nothing is said`() = test {
        show(End.Given, last = null)
        advanceTimeBy(GIVEN_UP_MS)
        assertEquals(knownApps(den), panel.value)
        assertEquals(emptyList<String>(), denLink.links())

        add(Panel.AddHouseTvApps(den), End.Missing)
        denLink.opened.clear()
        for (end in listOf(End.Missing, End.Nothing)) {
            show(end, last = null)
            advanceTimeBy(GIVEN_UP_MS)
            assertEquals(knownApps(den), panel.value)
            assertEquals(listOf(ASKED), denLink.links())
        }
        show(End.Given, last = null)
        advanceTimeBy(1_000)
        assertEquals(Panel.Apps(den, list), panel.value)
    }

    @Test
    fun `without a list, an app opens by its own link or a question comes up, and picture settings are tried`() = test {
        for (goal in listOf(films, byLink, Goal.PictureSettings, Goal.Settings)) apps.open(goal, den, hasList = true)
        for (goal in listOf(byLink, Goal.PictureSettings, Goal.Settings)) apps.open(goal, den, hasList = false)
        runCurrent()
        val opens = "housetvapps://open/"
        val picture = "housetvapps://settings/picture"
        val expected = listOf(opens + FILMS, opens + linked, picture, appLinks.getValue(linked), picture)
        assertEquals(expected, denLink.opened)
        // The settings of the TV have a key, which needs no list.
        assertEquals(List(2) { KeyEvent.KEYCODE_SETTINGS to Press.Tap }, denLink.sent)
        assertEquals(null, panel.value)
        denLink.opened.clear()
        apps.open(films, den, hasList = false, touched = bedroom)
        runCurrent()
        assertEquals(emptyList<String>(), denLink.opened)
        assertEquals(Panel.AddHouseTvApps(den, touched = bedroom), panel.value)
    }

    /** Refuses the first [count] links. */
    private fun FakeLink.refuses(count: Int) {
        var left = count
        onLink = { if (left-- > 0) tv.refused(it) }
    }

    @Test
    fun `refused, an app opens by its own link when it has one, else the question comes up`() = test {
        lists[den] = given.toSave()
        denLink.refuses(1)
        apps.open(byLink, den, hasList = true)
        runCurrent()
        assertEquals(appLinks.getValue(linked), denLink.opened.last())
        assertEquals(2, denLink.opened.size)
        assertEquals(null, lists[den])
        assertEquals(null, panel.value)

        val question = Panel.AddHouseTvApps(den, touched = bedroom)
        for ((goal, count) in listOf(byLink to 2, films to 1, Goal.PictureSettings to 1)) {
            panel.value = null
            denLink.refuses(count)
            apps.open(goal, den, hasList = true, touched = bedroom)
            runCurrent()
            assertEquals(question, panel.value)
        }
    }

    @Test
    fun `a refusal that is late, of an older touch or of another TV only forgets the list`() = test {
        val meanwhile =
            listOf<TestScope.() -> Unit>(
                { advanceTimeBy(6_000) },
                { hand.choose(bedroom) },
                { panel.value = Panel.Cards },
                { isVisible = false },
                { apps.open(byLink, bedroom, hasList = true) },
                { apps.open(byLink, den, hasList = false) },
            )
        for (goOn in meanwhile) for (goal in listOf(films, byLink)) {
            hand.choose(den)
            isVisible = true
            panel.value = null
            lists[den] = given.toSave()
            denLink.onLink = {}
            apps.open(goal, den, hasList = true)
            goOn()
            runCurrent()
            val open = panel.value
            denLink.opened.clear()
            apps.refused(den, HOUSE_TV_APPS)
            runCurrent()
            assertEquals(null, lists[den])
            assertEquals(open, panel.value)
            assertEquals(emptyList<String>(), denLink.opened)
        }
    }

    @Test
    fun `opened on the TV, House TV Apps is asked without a word`() = test {
        denLink.willAnswer(End.Given)
        shows(denLink, LAUNCHER)
        assertEquals(emptyList<String>(), denLink.links())
        shows(denLink, HOUSE_TV_APPS)
        advanceTimeBy(1_000)
        assertEquals(listOf(ASKED), denLink.links())
        assertEquals(list, lists[den]?.apps)
        assertEquals(null, panel.value)

        advanceTimeBy(60_000)
        shows(denLink, LAUNCHER, HOUSE_TV_APPS)
        assertEquals(emptyList<String>(), denLink.links()) // it is asked anyway when Apps is touched
    }

    @Test
    fun `without an answer, it is only asked again when it is opened again`() = test {
        repeat(2) {
            shows(denLink, LAUNCHER, HOUSE_TV_APPS)
            advanceTimeBy(60_000)
            shows(denLink, HOUSE_TV_APPS) // as when the TV is selected again
            advanceTimeBy(60_000)
            assertEquals(listOf(ASKED), denLink.links())
        }
    }

    @Test
    fun `a Shield is not asked`() = test {
        val shieldLink = FakeLink("SHIELD Android TV")
        val shield = connected("shield", shieldLink)
        hand.choose(shield)
        runCurrent()
        shows(shieldLink, LAUNCHER, HOUSE_TV_APPS)
        advanceTimeBy(1_000)
        assertEquals(emptyList<String>(), shieldLink.opened)
    }
}
