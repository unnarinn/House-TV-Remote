package app.houseremote.protocol

import app.houseremote.tvapps.ListedApp
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val UP = 19
private const val OK = 23
private const val LOUDER = 24
private const val QUIETER = 25
private const val POWER = 26
private const val MUTE = 164
private const val F12 = 142

private class FakeLink(
    override val screenOn: Boolean = true,
    override val volume: Volume? = null,
    override val canListen: Boolean = true,
) : Link {
    override val model = ""
    val opened = mutableListOf<OpenLink>()

    /** The lists that the phone tries to pick up, by the link that asked for them. The test gives them. */
    val lists = mutableMapOf<String, CompletableDeferred<List<ListedApp>?>>()
    var asksWhetherOn = 0
    val sent = mutableListOf<Pair<Int, Press>>()
    val voice = mutableListOf<String>()
    val typed = mutableListOf<String>()
    var isClosed = false
    lateinit var tv: LinkListener

    override fun listen(listener: LinkListener) {
        tv = listener
    }

    override fun send(keyCode: Int, press: Press) {
        sent += keyCode to press
    }

    override fun startVoice(session: Int) {
        voice += "start $session"
    }

    override fun sendVoice(samples: ByteArray) {
        voice += "sound ${samples.toList()}"
    }

    override fun stopVoice(session: Int?) {
        voice += "stop $session"
    }

    override fun setTyping(on: Boolean) {
        typed += if (on) "on" else "off"
    }

    override fun write(field: Int, counter: Int, change: Change) {
        typed += "$field/$counter ${change.start}-${change.end} ${change.text}"
    }

    override fun enter(field: Int, counter: Int, action: Int) {
        typed += "$field/$counter enter $action"
    }

    override fun open(link: OpenLink) {
        opened += link
    }

    override suspend fun pickUp(asked: ListApps): List<ListedApp>? {
        val list = CompletableDeferred<List<ListedApp>?>()
        lists[asked.link] = list
        try {
            return list.await()
        } finally {
            lists -= asked.link
        }
    }

    /** The test answers. */
    override fun askWhetherOn() {
        asksWhetherOn++
    }

    override fun close() {
        isClosed = true
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TvConnectionTest {

    /** Every attempt waits here until the test answers it. */
    private val attempts = mutableListOf<CompletableDeferred<Link>>()
    private val startedAt = mutableListOf<Long>()
    private val apps = mutableListOf<String>()
    private val refused = mutableListOf<String>()

    private fun TestScope.start(): TvConnection {
        val tv =
            TvConnection(backgroundScope, { currentTime }, onApp = { apps += it }, onRefused = { refused += it }) {
                startedAt += currentTime
                CompletableDeferred<Link>().also { attempts += it }.await()
            }
        tv.networkFound()
        tv.select(true)
        tv.show()
        runCurrent()
        return tv
    }

    private fun TestScope.ready(link: FakeLink = FakeLink()) = link.also {
        attempts.last().complete(it)
        runCurrent()
    }

    private fun TestScope.fail(cause: Exception = IOException()) {
        attempts.last().completeExceptionally(cause)
        runCurrent()
    }

    private fun TestScope.wait(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    /** For this long, every attempt fails right after it has started. */
    private fun TestScope.failFor(ms: Long) =
        repeat((ms / 10).toInt()) {
            if (!attempts.last().isCompleted) fail()
            wait(10)
        }

    @Test
    fun `a broken link is replaced at once, and the user sees nothing`() = runTest {
        val tv = start()
        val first = ready()
        wait(6_000)
        first.tv.closed()
        runCurrent()
        assertEquals(2, attempts.size)
        wait(900)
        ready()
        assertEquals(Status.Connected, tv.status.value)
        wait(200)
        assertEquals(Status.Connected, tv.status.value)
    }

    @Test
    fun `trouble is shown after a second and gone when the TV is back`() = runTest {
        val tv = start()
        wait(999)
        assertEquals(Status.Connected, tv.status.value)
        wait(1)
        assertEquals(Status.Reconnecting, tv.status.value)
        ready()
        assertEquals(Status.Connected, tv.status.value)
    }

    @Test
    fun `trouble says whether it is the phone that has no Wi-Fi, also when that changes`() = runTest {
        val tv = start()
        ready()
        tv.networkLost()
        wait(999)
        assertEquals(Status.Connected, tv.status.value)
        wait(1)
        assertEquals(Status.NoWifi, tv.status.value)
        tv.networkFound()
        runCurrent()
        assertEquals(Status.Reconnecting, tv.status.value)
        tv.networkLost()
        runCurrent()
        assertEquals(Status.NoWifi, tv.status.value)
    }

    @Test
    fun `losing the Wi-Fi and finding it again does not hide that a TV has to be paired again`() = runTest {
        val tv = start()
        repeat(2) { fail(NotPairedException(IOException())) }
        for (change in listOf(tv::networkLost, tv::networkFound)) {
            change()
            wait(1_000)
            assertEquals(Status.NotPaired, tv.status.value)
        }
    }

    @Test
    fun `a link that goes silent without closing is replaced`() = runTest {
        start()
        val silent = ready()
        wait(6_999)
        assertEquals(1, attempts.size)
        wait(1)
        assertEquals(2, attempts.size)
        assertFalse(silent.isClosed)
        ready()
        assertTrue(silent.isClosed)
    }

    @Test
    fun `a TV that hears keys, letters or a voice is not taken for silent`() = runTest {
        val tv = start()
        val link = ready()
        repeat(10) {
            tv.press(OK, Press.Tap)
            wait(1_000)
        }
        val field = openField(tv, link)!!
        repeat(10) {
            tv.write(field, "a".repeat(it + 1))
            wait(1_000)
        }
        tv.voice()
        repeat(10) {
            tv.say(byteArrayOf(1))
            wait(1_000)
        }
        assertTrue(tv.listening.value)
        assertEquals(1, attempts.size)
        wait(6_000)
        assertEquals(2, attempts.size)
    }

    @Test
    fun `a silent link that speaks again is kept and the replacement dropped`() = runTest {
        val tv = start()
        val link = ready()
        val field = openField(tv, link)!!
        wait(7_000)
        tv.press(UP, Press.Tap)
        tv.write(field, "d")
        runCurrent()
        assertEquals(listOf("on"), link.typed)
        link.tv.heard(null, null)
        runCurrent()
        assertEquals(listOf(UP to Press.Tap), link.sent)
        assertEquals(listOf("on", "1/4 0-0 d"), link.typed)
        wait(5_000)
        assertFalse(link.isClosed)
        assertEquals(2, attempts.size)
        // It goes silent again, and speaks while the next try waits.
        wait(2_000)
        repeat(2) { fail() }
        link.tv.heard(null, null)
        wait(5_000)
        assertFalse(link.isClosed)
        assertEquals(4, attempts.size)
    }

    @Test
    fun `the app on the TV's screen is known only while the TV is heard`() = runTest {
        val tv = start()
        val link = ready()
        link.tv.appShown("stremio")
        runCurrent()
        wait(7_000) // it goes silent
        assertEquals(null, tv.onScreen.value)
        link.tv.heard(null, null)
        runCurrent()
        assertEquals("stremio", tv.onScreen.value)
        // Somebody may open another app on the TV while this one is not on the phone's screen.
        tv.hide()
        wait(4_000)
        tv.show()
        runCurrent()
        assertEquals(null, tv.onScreen.value)
        ready()
        assertEquals(null, tv.onScreen.value)
    }

    /** An attempt to replace it is running then, or the next one waits. */
    @Test
    fun `a silent link without a replacement is given up, and the search goes on`() = runTest {
        for (failsAtOnce in listOf(false, true)) {
            val tv = start()
            val link = ready()
            wait(7_000)
            if (failsAtOnce) failFor(4_900) else wait(4_900)
            assertFalse(link.isClosed)
            wait(100)
            assertTrue(link.isClosed)
            val before = attempts.size
            wait(5_000)
            assertTrue("fails at once: $failsAtOnce", attempts.size > before)
            tv.close()
        }
    }

    @Test
    fun `the old link closing when its replacement arrives does not start a third`() = runTest {
        start()
        val old = ready()
        wait(7_000)
        old.tv.closed()
        runCurrent()
        assertEquals(2, attempts.size)
        ready()
        old.tv.closed()
        runCurrent()
        assertEquals(2, attempts.size)
    }

    /** The link opens just as the network changes or the TV is removed. */
    @Test
    fun `an answer from an attempt that was given up is dropped`() = runTest {
        for (isRemoved in listOf(false, true)) {
            val late = FakeLink()
            var calls = 0
            lateinit var tv: TvConnection
            tv =
                TvConnection(backgroundScope, { currentTime }) {
                    if (calls++ > 0) awaitCancellation()
                    if (isRemoved) tv.close() else tv.networkFound()
                    late
                }
            tv.networkFound()
            tv.show()
            runCurrent()
            assertEquals(if (isRemoved) 1 else 2, calls)
            assertTrue(late.isClosed)
            tv.press(OK, Press.Tap)
            runCurrent()
            assertTrue(late.sent.isEmpty())
        }
    }

    /** Taken for the attempt that runs now, it would start another one beside that. */
    @Test
    fun `a failure of an attempt that was given up is dropped`() = runTest {
        val ways =
            listOf<Pair<Long, suspend () -> Link>>(
                0L to { throw NotPairedException(IOException()) },
                4_000L to { awaitCancellation() }, // until its time is over
            )
        for ((after, end) in ways) {
            var calls = 0
            lateinit var tv: TvConnection
            tv =
                TvConnection(backgroundScope, { currentTime }) {
                    if (calls++ > 0) awaitCancellation()
                    try {
                        end()
                    } finally {
                        tv.networkFound()
                    }
                }
            tv.networkFound()
            tv.show()
            wait(after + 3_000)
            assertEquals("after $after ms", 2, calls)
        }
    }

    @Test
    fun `an attempt that hangs is given up after four seconds`() = runTest {
        start()
        wait(4_000)
        assertEquals(2, attempts.size)
    }

    @Test
    fun `retries slow down, and more so for a TV that is not on screen`() = runTest {
        val tv = start()
        failFor(14_000)
        assertEquals(listOf(0L, 0L, 250L, 500L, 1_000L, 2_000L, 5_000L, 5_000L), gaps())
        tv.select(false)
        startedAt.clear()
        failFor(70_000)
        assertEquals(30_000L, gaps().last())
        startedAt.clear()
        tv.networkFound()
        runCurrent()
        failFor(1_000)
        assertEquals("on another network", listOf(0L, 0L, 250L, 500L), gaps())
    }

    @Test
    fun `a TV that waits for its next try is tried at once when it is needed`() = runTest {
        val needs =
            listOf<TvConnection.() -> Unit>(
                { select(true) },
                { press(OK, Press.Tap) },
                { press(POWER, Press.Tap) },
                { voice() },
                { openAppByHouseTvApps("app") },
                { openHouseTvAppsPage() },
                { backgroundScope.launch { listApps() } },
                { reach() },
                { addressFound() },
                {
                    hide()
                    show()
                },
            )
        for (isSilent in listOf(true, false)) for ((i, need) in needs.withIndex()) {
            val tv = start()
            tv.select(false)
            if (isSilent) {
                ready()
                wait(7_000)
            }
            repeat(4) {
                fail()
                wait(500)
            }
            val before = attempts.size
            tv.need()
            runCurrent()
            assertEquals("need $i of a TV that is silent: $isSilent", before + 1, attempts.size)
            tv.close()
        }
    }

    /** Time between the attempts, to the nearest 50 ms. The first is measured from its own start. */
    private fun gaps() = startedAt.mapIndexed { i, at -> (at - startedAt[maxOf(i - 1, 0)]) / 50 * 50 }

    @Test
    fun `a link that breaks right after opening is not reopened in a tight loop`() = runTest {
        start()
        repeat(300) {
            if (!attempts.last().isCompleted) {
                ready().tv.closed()
                runCurrent()
            }
            wait(10)
        }
        assertEquals(listOf(0L, 0L, 250L, 500L, 1_000L), gaps())
    }

    @Test
    fun `a press during a short break is sent once when the TV is back`() = runTest {
        val tv = start()
        val first = ready()
        tv.press(UP, Press.Tap)
        wait(6_000)
        first.tv.closed()
        tv.press(OK, Press.Tap)
        for (press in listOf(Press.Down, Press.Up)) tv.press(POWER, press) // a held key is not kept
        wait(900)
        val second = ready()
        assertEquals(listOf(OK to Press.Tap), second.sent)
    }

    @Test
    fun `a press older than a second is dropped`() = runTest {
        val tv = start()
        tv.press(OK, Press.Tap)
        wait(1_000)
        assertTrue(ready().sent.isEmpty())
    }

    @Test
    fun `at most five presses wait`() = runTest {
        val tv = start()
        repeat(7) { tv.press(UP, Press.Tap) }
        assertEquals(5, ready().sent.size)
    }

    @Test
    fun `a key that was down when the link broke is stopped first`() = runTest {
        val tv = start()
        val first = ready()
        tv.press(UP, Press.Down)
        repeat(10) {
            wait(6_000)
            first.tv.heard(null, null)
        }
        first.tv.closed()
        tv.press(OK, Press.Tap)
        runCurrent()
        val second = ready()
        assertEquals(listOf(F12 to Press.Tap, OK to Press.Tap), second.sent)
        tv.press(UP, Press.Up)
        runCurrent()
        assertEquals(2, second.sent.size)
    }

    /** What the TV says right after a release may be older than that, so it does not tell that the release arrived. */
    @Test
    fun `a release that the TV may have missed is followed by a stop on a new link, but not for long`() = runTest {
        for ((messages, expected) in listOf(1 to listOf(F12 to Press.Tap), 10 to emptyList())) {
            val tv = start()
            val first = ready()
            tv.press(UP, Press.Down)
            tv.press(UP, Press.Up)
            runCurrent()
            repeat(messages) {
                first.tv.heard(null, null)
                wait(6_000)
            }
            first.tv.closed()
            runCurrent()
            assertEquals("after $messages messages", expected, ready().sent)
            tv.close()
            runCurrent()
        }
    }

    @Test
    fun `a key from before the app was left is stopped when it is opened again soon, and not later`() = runTest {
        for ((away, expected) in listOf(4_000L to listOf(F12 to Press.Tap), 60_000L to emptyList())) {
            val tv = start()
            val first = ready()
            wait(6_000)
            tv.press(UP, Press.Down)
            runCurrent()
            first.tv.closed()
            tv.press(UP, Press.Up)
            tv.hide()
            wait(away)
            tv.show()
            runCurrent()
            assertEquals("away for $away ms", expected, ready().sent)
            tv.close()
            runCurrent()
        }
    }

    @Test
    fun `a key that is let go while the TV is silent is released when it speaks again`() = runTest {
        val tv = start()
        val link = ready()
        tv.press(UP, Press.Down)
        wait(7_000)
        tv.press(UP, Press.Up)
        runCurrent()
        link.tv.heard(null, null)
        runCurrent()
        assertEquals(listOf(UP to Press.Down, UP to Press.Up), link.sent)
    }

    @Test
    fun `during a break, Mute and Power are meant once, and other keys as often as they are pressed`() = runTest {
        val tv = start()
        repeat(2) {
            tv.press(MUTE, Press.Tap)
            tv.press(POWER, Press.Tap)
            tv.press(UP, Press.Tap)
        }
        assertEquals(listOf(UP, MUTE, POWER, UP), ready().sent.map { it.first })
        tv.close()
    }

    @Test
    fun `an app that is touched during a short break opens when the TV is back, and never later`() = runTest {
        val app: TvConnection.() -> Unit = { openAppByHouseTvApps("app") }
        val page: TvConnection.() -> Unit = { openHouseTvAppsPage() }
        val cases =
            listOf(
                Triple(app, 999L, listOf(opensApp)),
                Triple(app, 1_000L, emptyList()),
                Triple(page, 4_999L, listOf(opensPage)),
                Triple(page, 5_000L, emptyList()),
            )
        for ((touch, after, expected) in cases) {
            val tv = start()
            tv.touch()
            wait(after)
            assertEquals("after $after ms", expected, ready().opened)
            tv.close()
        }
    }

    private val opensApp = OpenLink("housetvapps://open/app")
    private val opensPictureSettings = OpenLink("housetvapps://settings/picture")
    private val opensYouTube = OpenLink("https://www.youtube.com", "com.google.android.youtube.tv", true)
    private val opensPage =
        OpenLink("https://play.google.com/store/apps/details?id=app.houseremote.tvapps", "com.android.vending")

    /** One that has no link of its own is not opened at all. */
    @Test
    fun `an app that the TV refuses to open is named, and nothing is sent for it again`() = runTest {
        val tv = start()
        val link = ready()
        tv.openApp("com.google.android.youtube.tv")
        tv.openApp("app")
        tv.openAppByHouseTvApps("app")
        tv.openPictureSettings()
        runCurrent()
        assertEquals(listOf(opensYouTube, opensApp, opensPictureSettings), link.opened)
        for (one in listOf(opensYouTube, opensApp, opensPictureSettings, opensPage)) link.tv.refused(one)
        link.tv.closed()
        runCurrent()
        val next = ready()
        link.tv.refused(opensYouTube)
        runCurrent()
        val houseTvApps = "app.houseremote.tvapps"
        assertEquals(listOf("com.google.android.youtube.tv", houseTvApps, houseTvApps), refused)
        assertEquals(emptyList<Any>(), next.opened)
    }

    /**
     * What is sent to a TV that is about to hang up is lost. Of what is touched meanwhile, only the last one is meant.
     */
    @Test
    fun `after a refusal, links wait until the TV speaks again or is back, and then go once`() = runTest {
        val app: TvConnection.() -> Unit = { openApp("com.google.android.youtube.tv") }
        val page: TvConnection.() -> Unit = { openHouseTvAppsPage() }
        val cases =
            listOf(
                Triple(true, listOf(page, app, app), opensYouTube),
                Triple(true, listOf(app, page, page), opensPage),
                Triple(false, listOf(page, app, app), opensYouTube),
                Triple(false, listOf(app, page, page), opensPage),
            )
        for ((hangsUp, touches, meant) in cases) {
            val tv = start()
            val link = ready()
            link.tv.refused(opensApp)
            for (touch in touches) tv.touch()
            val listing = asks(tv)
            assertEquals(emptyList<Any>(), link.opened)
            assertEquals("the TV is made to speak", 1, link.asksWhetherOn)
            val last =
                if (hangsUp) {
                    link.tv.closed()
                    runCurrent()
                    ready()
                } else {
                    repeat(2) { link.tv.heard(null, null) }
                    runCurrent()
                    link
                }
            val asked = OpenLink(last.lists.keys.single())
            assertEquals("hangs up: $hangsUp", listOf(meant, asked), last.opened)
            tv.openAppByHouseTvApps("app")
            runCurrent()
            assertEquals("the next one goes at once", opensApp, last.opened.last())
            listing.cancel()
            tv.close()
        }
    }

    private val list = listOf(ListedApp("com.example.films", "Films"))

    private fun TestScope.asks(tv: TvConnection) = async { tv.listApps() }.also { runCurrent() }

    private fun TestScope.idle(link: FakeLink, seconds: Int) =
        repeat(seconds) {
            wait(1_000)
            link.tv.heard(null, null)
        }

    /** Answers the only question that is open. */
    private fun TestScope.give(link: FakeLink, list: List<ListedApp>?) {
        link.lists.values.single().complete(list)
        runCurrent()
    }

    @Test
    fun `asking for the apps ends with the list, with a refusal or after ten seconds, and keys go on`() = runTest {
        val tv = start()
        val link = ready()
        val ways =
            listOf<Pair<() -> Unit, Listing>>(
                { give(link, list) } to Listing.Apps(list),
                {
                    link.tv.refused(link.opened.last())
                    link.tv.heard(true, null)
                } to Listing.Missing,
                { wait(1) } to Listing.NoAnswer,
            )
        for ((end, expected) in ways) {
            val listing = asks(tv)
            assertEquals(OpenLink(link.lists.keys.single()), link.opened.last())
            repeat(3) {
                wait(3_333)
                tv.press(OK, Press.Tap)
            }
            runCurrent()
            assertTrue(listing.isActive)
            end()
            runCurrent()
            assertEquals(expected, listing.getCompleted())
            assertTrue("it is not waited for any more", link.lists.isEmpty())
        }
        assertEquals("each question is a new one", 3, link.opened.distinct().size)
        assertEquals(9, link.sent.size)
        assertEquals("only what was opened is named", emptyList<String>(), refused)
    }

    @Test
    fun `the TV is asked once more when something else than the list comes`() = runTest {
        val tv = start()
        val link = ready()
        for ((second, expected) in listOf(list to Listing.Apps(list), null to Listing.NoAnswer)) {
            link.opened.clear()
            val listing = asks(tv)
            idle(link, seconds = 9)
            give(link, null)
            idle(link, seconds = 9)
            give(link, second)
            assertEquals(expected, listing.getCompleted())
            assertEquals(2, link.opened.distinct().size)
        }
    }

    @Test
    fun `a late refusal of one question ends neither the next nor one beside it`() = runTest {
        val tv = start()
        val link = ready()
        val first = asks(tv)
        val old = link.opened.single()
        first.cancel()
        val next = asks(tv)
        val beside = asks(tv)
        link.tv.refused(old)
        runCurrent()
        assertTrue(next.isActive && beside.isActive)
        link.tv.refused(link.opened.last())
        runCurrent()
        assertEquals(Listing.Missing, beside.getCompleted())
        give(link, list)
        assertEquals(Listing.Apps(list), next.getCompleted())
        assertEquals(emptyList<String>(), refused)
    }

    @Test
    fun `a TV that is not connected is asked when it is back within a second and the list is still wanted`() = runTest {
        for ((after, isWanted, isAsked) in
            listOf(Triple(999L, true, true), Triple(1_000L, true, false), Triple(500L, false, false))) {
            val tv = start()
            val listing = asks(tv)
            if (!isWanted) listing.cancel()
            wait(after)
            assertEquals(if (isAsked) 1 else 0, ready().opened.size)
            assertEquals("after $after ms", isAsked, listing.isActive)
            tv.close()
        }
    }

    /** The first link may have gone into a connection that was already dead. */
    @Test
    fun `while the list is awaited, its link goes once over each new connection, also when another TV is chosen`() =
        runTest {
            val tv = start()
            val first = ready()
            val listing = asks(tv)
            tv.select(false)
            wait(6_000)
            fun next(link: FakeLink): FakeLink {
                link.tv.closed()
                runCurrent()
                return ready()
            }
            val second = next(first)
            idle(second, seconds = 3)
            assertEquals(first.opened, second.opened)
            assertEquals(1, second.opened.size)
            give(first, list)
            assertEquals(Listing.Apps(list), listing.getCompleted())
            wait(5_000)
            assertEquals("nobody waits for it any more", emptyList<Any>(), next(second).opened)
        }

    @Test
    fun `nothing is waited for any more when the app is left or the TV removed`() = runTest {
        for (leave in listOf<TvConnection.() -> Unit>({ hide() }, { close() })) {
            val tv = start()
            val link = ready()
            val listing = asks(tv)
            tv.leave()
            wait(4_000)
            assertEquals(Listing.NoAnswer, listing.getCompleted())
            assertTrue(link.lists.isEmpty())
        }
    }

    @Test
    fun `tapping another key does not lose the release of a held one`() = runTest {
        val tv = start()
        val link = ready()
        tv.press(UP, Press.Down)
        tv.press(OK, Press.Tap)
        tv.press(UP, Press.Up)
        runCurrent()
        assertEquals(listOf(UP to Press.Down, OK to Press.Tap, UP to Press.Up), link.sent)
    }

    @Test
    fun `holding a second key releases the first`() = runTest {
        val tv = start()
        val link = ready()
        tv.press(UP, Press.Down)
        tv.press(OK, Press.Down)
        runCurrent()
        assertEquals(listOf(UP to Press.Down, UP to Press.Up, OK to Press.Down), link.sent)
    }

    @Test
    fun `a key held while flipping to another TV is released on this one`() = runTest {
        val tv = start()
        val link = ready()
        tv.press(UP, Press.Down)
        tv.select(false)
        runCurrent()
        assertEquals(listOf(UP to Press.Down, UP to Press.Up), link.sent)
    }

    /** What Android says about a volume button that is held for seconds. */
    private fun TvConnection.holdKey(keyCode: Int) = repeat(50) { volumeButton(keyCode, repeat = it) }

    @Test
    fun `volume up held goes on until it is let go, and each step waits for the TV's answer to the one before`() =
        runTest {
            val tv = start()
            val link = ready()
            fun answered() {
                link.tv.heard(screenOn = true, volume = null)
                runCurrent()
            }
            tv.holdKey(LOUDER)
            wait(2_000)
            assertEquals("while the TV is silent", 1, link.sent.size)
            answered()
            assertEquals("the answer comes late", 2, link.sent.size)
            answered()
            wait(249)
            assertEquals("the answer comes at once", 2, link.sent.size)
            wait(1)
            assertEquals(3, link.sent.size)
            tv.press(LOUDER, Press.Up)
            answered()
            wait(2_000)
            assertEquals(List(3) { LOUDER to Press.Tap }, link.sent)
        }

    @Test
    fun `volume up held stops when the TV goes off, and does not go on when it is back`() = runTest {
        val tv = start()
        val link = ready()
        tv.holdKey(LOUDER)
        runCurrent()
        for (on in listOf(false, true)) {
            link.tv.heard(on, volume = null)
            wait(1_000)
        }
        assertEquals(1, link.sent.size)
    }

    @Test
    fun `volume down held goes on in single steps until it is let go`() = runTest {
        val tv = start()
        val link = ready()
        tv.holdKey(QUIETER)
        wait(2_400)
        tv.press(QUIETER, Press.Up)
        wait(3_000)
        assertEquals(List(11) { QUIETER to Press.Tap }, link.sent)
    }

    /** The next step is already on its way through the queue when the button is let go. */
    @Test
    fun `volume down stops when it is let go just as a step is due`() = runTest {
        val tv = start()
        val link = ready()
        tv.holdKey(QUIETER)
        runCurrent()
        advanceTimeBy(250)
        tv.press(QUIETER, Press.Up)
        wait(3_000)
        assertEquals(2, link.sent.size)
    }

    @Test
    fun `held volume stops when the link breaks and does not go on over the next one`() = runTest {
        val tv = start()
        val first = ready()
        wait(6_000)
        tv.holdKey(QUIETER)
        runCurrent()
        first.tv.closed()
        runCurrent()
        val second = ready()
        wait(3_000)
        assertEquals(2, first.sent.size)
        assertTrue(second.sent.isEmpty())
    }

    @Test
    fun `held volume stops when another TV is chosen or the app is left`() = runTest {
        for (leave in listOf<TvConnection.() -> Unit>({ select(false) }, { hide() })) {
            val tv = start()
            val link = ready()
            tv.holdKey(QUIETER)
            tv.leave()
            wait(3_000)
            assertEquals(2, link.sent.size)
        }
    }

    @Test
    fun `volume up pressed during a break is dropped, volume down is kept`() = runTest {
        val tv = start()
        tv.press(LOUDER, Press.Tap)
        tv.press(QUIETER, Press.Tap)
        runCurrent()
        assertEquals(listOf(QUIETER to Press.Tap), ready().sent)
    }

    @Test
    fun `a TV that is off is not turned up`() = runTest {
        val tv = start()
        val link = ready(FakeLink(screenOn = false))
        tv.press(QUIETER, Press.Tap)
        runCurrent()
        assertEquals(false, tv.volumeStep.value?.louder)
        tv.press(LOUDER, Press.Tap)
        runCurrent()
        assertEquals("a step that was not sent is not shown", null, tv.volumeStep.value)
        assertEquals(listOf(QUIETER to Press.Tap), link.sent)
    }

    @Test
    fun `a removed TV is hung up on and never called again`() = runTest {
        val tv = start()
        val link = ready()
        wait(7_000)
        assertEquals(2, attempts.size) // the link is silent and a replacement is on its way
        tv.close()
        runCurrent()
        assertTrue(link.isClosed)
        tv.show()
        tv.networkFound()
        tv.addressFound()
        tv.press(OK, Press.Tap)
        wait(60_000)
        assertEquals(2, attempts.size)
    }

    @Test
    fun `the TV listens from the first press to the second`() = runTest {
        val tv = start()
        tv.voice()
        tv.say(byteArrayOf(1))
        runCurrent()
        assertFalse(tv.listening.value)
        val link = ready()
        tv.say(byteArrayOf(2))
        runCurrent()
        assertTrue(tv.listening.value)
        tv.voice()
        tv.say(byteArrayOf(3))
        runCurrent()
        assertFalse(tv.listening.value)
        assertEquals(listOf("start -1", "sound [2]", "stop -1"), link.voice)
    }

    @Test
    fun `a TV does not start to listen by surprise, or when it cannot`() = runTest {
        val ways =
            listOf<TestScope.(TvConnection) -> Unit>(
                { it.voice() },
                { it.select(false) },
                { it.hide() },
                { wait(1_000) },
                {},
            )
        for ((i, change) in ways.withIndex()) {
            val tv = start()
            tv.voice()
            change(tv)
            runCurrent()
            val link = ready(FakeLink(canListen = i != ways.lastIndex))
            assertFalse("way $i", tv.listening.value)
            assertEquals("way $i", emptyList<String>(), link.voice)
            tv.close()
        }
    }

    @Test
    fun `the TV can stop listening, but only to what it is hearing now`() = runTest {
        val tv = start()
        val link = ready()
        for ((ended, stops) in listOf(-1 to true, -1 to false, null to true)) {
            if (!tv.listening.value) tv.voice()
            link.tv.voiceEnded(ended)
            runCurrent()
            assertEquals("$ended", stops, !tv.listening.value)
        }
        assertEquals(listOf("start -1", "stop null", "start -2", "stop null"), link.voice)
    }

    @Test
    fun `the TV stops listening when another TV is chosen, the app is left or the link breaks`() = runTest {
        val ways =
            listOf<TvConnection.(FakeLink) -> Unit>(
                { select(false) },
                { hide() },
                { it.tv.closed() },
                { networkLost() },
            )
        for (stop in ways) {
            val tv = start()
            val link = ready()
            tv.voice()
            runCurrent()
            tv.stop(link)
            tv.say(byteArrayOf(1))
            runCurrent()
            assertFalse(tv.listening.value)
            assertFalse(link.voice.any { it.startsWith("sound") })
        }
    }

    private fun search(text: String = "", counter: Int = 4, action: Int = 3, id: Int = 1) =
        TvField(id, counter, text, "Search", action, Writing.Words, isSecret = false)

    private fun TestScope.openField(tv: TvConnection, link: FakeLink, field: TvField? = search()): TvField? {
        link.tv.fieldOpened(field)
        runCurrent()
        return tv.field.value
    }

    @Test
    fun `letters are sent one after the other, and Enter does what the field asks for`() = runTest {
        val tv = start()
        val link = ready()
        val field = openField(tv, link)!!
        tv.write(field, "d")
        tv.write(field, "du")
        runCurrent()
        link.tv.textChanged(6, "d", byPhone = true)
        tv.write(field, "dune")
        tv.enter(field)
        runCurrent()
        assertEquals(listOf("on", "1/4 0-0 d", "1/4 1-1 u", "1/6 2-2 ne", "1/6 enter 3"), link.typed)
        assertTrue("the letters on the phone stay as they are", field === tv.field.value)
        assertEquals(emptyList<Any>(), link.sent)
        tv.enter(openField(tv, link, search(action = 0, id = 2))!!)
        runCurrent()
        assertEquals(listOf(66 to Press.Tap), link.sent)
    }

    @Test
    fun `the phone's keyboard comes each time the TV's own does, and never without a field`() = runTest {
        val tv = start()
        val link = ready()
        fun after(what: () -> Unit): Boolean {
            what()
            runCurrent()
            return tv.wantsKeyboard.value
        }
        assertFalse("somebody passes a field", after { link.tv.fieldOpened(search()) })
        assertTrue("Select is pressed on it", after { link.tv.keyboardMoved(true) })
        assertFalse("put away on the phone", after { tv.showKeyboard(false) })
        assertTrue("Select on the same field", after { link.tv.keyboardMoved(true) })
        assertTrue("on to the next field", after { link.tv.fieldOpened(search(id = 2)) })
        assertFalse("Back on the TV", after { link.tv.keyboardMoved(false) })
        assertTrue("Keyboard is touched", after { tv.showKeyboard(true) })
        assertFalse("the field closes", after { link.tv.fieldOpened(null) })
        assertFalse("Keyboard without a field", after { tv.showKeyboard(true) })
        assertFalse("somebody passes another field", after { link.tv.fieldOpened(search(id = 3)) })
        assertFalse(
            "that one closes at once, and somebody passes the next",
            after {
                link.tv.keyboardMoved(true)
                link.tv.fieldOpened(null)
                link.tv.fieldOpened(search(id = 4))
            },
        )
        link.tv.keyboardMoved(true)
        tv.hide()
        wait(1_000)
        assertTrue("Android builds the screen anew", after { tv.show() })
        tv.hide()
        wait(5_000)
        assertFalse("the app was left", after { tv.show() })
    }

    @Test
    fun `text that the TV changes itself replaces what was typed`() = runTest {
        val tv = start()
        val link = ready()
        val before = openField(tv, link)!!
        tv.write(before, "dune")
        link.tv.textChanged(9, "", byPhone = false)
        tv.write(before, "dune!") // was on its way when the TV emptied the field
        runCurrent()
        val after = tv.field.value!!
        assertEquals("", after.text)
        assertEquals("", tv.typed)
        tv.write(after, "x")
        runCurrent()
        assertEquals(listOf("on", "1/4 0-0 dune", "1/9 0-0 x"), link.typed)
    }

    @Test
    fun `what is typed during a break reaches the same field, and never another one`() = runTest {
        for ((next, after, expected) in
            listOf(
                Triple(search("du", counter = 5), 999L, listOf("on", "1/5 2-2 ne", "1/5 enter 3")),
                Triple(search("du", counter = 5), 1_000L, listOf("on", "1/5 2-2 ne")), // too late for Enter
                // The last letter was lost with the link.
                Triple(search("d", counter = 5), 999L, listOf("on", "1/5 1-1 une", "1/5 enter 3")),
                Triple(search("du", counter = 5).copy(isSecret = true), 999L, listOf("on")),
                Triple(search("", id = 2), 999L, listOf("on")),
                Triple(null, 999L, listOf("on")),
            )) {
            val tv = start()
            val old = ready()
            val field = openField(tv, old)!!
            tv.write(field, "du")
            runCurrent()
            wait(10_000) // the old link goes silent
            tv.write(field, "dun")
            runCurrent()
            tv.write(field, "dune")
            tv.enter(field)
            val fresh = ready()
            wait(after)
            openField(tv, fresh, next)
            assertEquals("$next", expected, fresh.typed)
            assertEquals("$next", listOf("on", "1/4 0-0 du"), old.typed)
            assertEquals("$next", if (expected.size > 1) "dune" else next?.text.orEmpty(), tv.typed)
            tv.close()
        }
    }

    @Test
    fun `only the TV on screen tells about its fields and its apps`() = runTest {
        val tv = start()
        val link = ready()
        val field = openField(tv, link)!!
        link.tv.appShown("before")
        runCurrent()
        assertEquals("before", tv.onScreen.value)
        tv.select(false)
        tv.write(field, "d")
        link.tv.appShown("after")
        runCurrent()
        assertEquals(null, tv.field.value)
        assertEquals(null, openField(tv, link))
        assertEquals(listOf("before"), apps)
        assertEquals(null, tv.onScreen.value)
        assertEquals(listOf("on", "off"), link.typed)
    }

    @Test
    fun `power asked for during a break is not sent when the TV already did it`() = runTest {
        val tv = start()
        val first = ready()
        wait(6_000)
        first.tv.closed()
        tv.press(POWER, Press.Tap)
        runCurrent()
        assertTrue(ready(FakeLink(screenOn = false)).sent.isEmpty())
    }

    @Test
    fun `power asked for during a break is sent when the TV has not done it`() = runTest {
        val tv = start()
        val first = ready()
        wait(6_000)
        first.tv.closed()
        tv.press(POWER, Press.Tap)
        runCurrent()
        assertEquals(listOf(POWER to Press.Tap), ready().sent)
    }

    /** As when the app is opened, or the phone unlocked, to turn on a TV that somebody else turned off. */
    @Test
    fun `power is sent when the phone does not know how the TV is`() = runTest {
        var slept = 0L
        for (wasConnected in listOf(false, true)) for (isOn in listOf(false, true)) {
            val tv =
                TvConnection(backgroundScope, { currentTime + slept }) {
                    CompletableDeferred<Link>().also { attempts += it }.await()
                }
            tv.networkFound()
            tv.show()
            runCurrent()
            if (wasConnected) ready()
            slept += 60_000
            tv.press(POWER, Press.Tap)
            runCurrent()
            assertEquals(listOf(POWER to Press.Tap), ready(FakeLink(screenOn = isOn)).sent)
            tv.close()
        }
    }

    @Test
    fun `off is only what the TV itself says`() = runTest {
        val tv = start()
        val link = ready()
        link.tv.heard(false, null)
        runCurrent()
        assertEquals(Status.Off, tv.status.value)
        link.tv.heard(true, null)
        runCurrent()
        assertEquals(Status.Connected, tv.status.value)
    }

    @Test
    fun `the volume is what the current link says`() = runTest {
        val tv = start()
        val first = ready(FakeLink(volume = Volume(3, 15, false)))
        assertEquals(3, tv.volume.value?.level)
        first.tv.heard(null, Volume(4, 15, false))
        first.tv.heard(null, null)
        runCurrent()
        assertEquals(4, tv.volume.value?.level)
        wait(6_000)
        first.tv.closed()
        runCurrent()
        val second = ready()
        assertEquals("until the TV says it again", 4, tv.volume.value?.level)
        second.tv.heard(null, Volume(9, 15, false))
        first.tv.heard(null, Volume(1, 15, false))
        runCurrent()
        assertEquals(9, tv.volume.value?.level)
    }

    @Test
    fun `pairing is asked for after two refusals in a row, not after one`() = runTest {
        val tv = start()
        fail(NotPairedException(IOException()))
        wait(0)
        fail()
        wait(250)
        fail(NotPairedException(IOException()))
        wait(500)
        assertNotEquals(Status.NotPaired, tv.status.value)
        fail(NotPairedException(IOException()))
        assertEquals(Status.NotPaired, tv.status.value)
        val before = attempts.size
        wait(60_000)
        assertEquals(before, attempts.size)
        tv.addressFound()
        runCurrent()
        assertEquals("the refusal may have come from another TV", before + 1, attempts.size)
        fail(NotPairedException(IOException()))
        assertEquals(Status.NotPaired, tv.status.value)
        tv.paired()
        runCurrent()
        repeat(2) { // with a link that works between the refusals
            val link = ready()
            wait(6_000)
            link.tv.closed()
            runCurrent()
            fail(NotPairedException(IOException()))
            assertEquals(Status.Connected, tv.status.value)
        }
    }

    @Test
    fun `without a network nothing is tried, and a new network is tried at once`() = runTest {
        val tv = start()
        val link = ready()
        tv.networkLost()
        runCurrent()
        assertTrue(link.isClosed)
        wait(60_000)
        assertEquals(1, attempts.size)
        tv.networkFound()
        runCurrent()
        assertEquals(2, attempts.size)
    }

    @Test
    fun `the link outlives a quick look at another app but not a longer one`() = runTest {
        val tv = start()
        val link = ready()
        tv.hide()
        wait(3_900)
        tv.show()
        wait(200)
        assertFalse(link.isClosed)
        link.tv.heard(null, null)
        tv.hide()
        wait(4_000)
        assertTrue(link.isClosed)
        wait(60_000)
        assertEquals(1, attempts.size)
        tv.show()
        runCurrent()
        assertEquals(2, attempts.size)
    }

    @Test
    fun `a new address interrupts a hopeless attempt, and never a link that works`() = runTest {
        val tv = start()
        tv.addressFound()
        runCurrent()
        assertEquals(2, attempts.size)
        ready()
        tv.addressFound()
        runCurrent()
        assertEquals(2, attempts.size)
    }

    @Test
    fun `the silence is noticed after the phone slept, before the first press when the app was left`() = runTest {
        var slept = 0L
        val tv =
            TvConnection(backgroundScope, { currentTime + slept }) {
                CompletableDeferred<Link>().also { attempts += it }.await()
            }
        tv.networkFound()
        tv.show()
        runCurrent()
        val touches =
            listOf<TvConnection.() -> Unit>(
                { press(OK, Press.Tap) },
                { openHouseTvAppsPage() },
                { backgroundScope.launch { listApps() } },
            )
        var link = ready()
        for ((i, touch) in touches.withIndex()) {
            slept += 60_000
            tv.touch()
            runCurrent()
            assertEquals("touch $i", 0, link.sent.size + link.opened.size)
            link = ready()
            assertEquals("touch $i", 1, link.sent.size + link.opened.size)
            link.sent.clear()
            link.opened.clear()
        }
        val before = attempts.size
        tv.hide()
        slept += 60_000
        tv.show()
        runCurrent()
        assertEquals(before + 1, attempts.size)
    }
}
