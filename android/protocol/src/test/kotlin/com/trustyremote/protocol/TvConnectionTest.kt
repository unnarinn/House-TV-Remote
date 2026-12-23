package com.trustyremote.protocol

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
private const val F12 = 142

private class FakeLink(override val screenOn: Boolean = true) : Link {
    val sent = mutableListOf<Pair<Int, Press>>()
    var isClosed = false
    lateinit var tv: LinkListener

    override fun listen(listener: LinkListener) {
        tv = listener
    }

    override fun send(keyCode: Int, press: Press) {
        sent += keyCode to press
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

    private fun TestScope.start(): TvConnection {
        val tv =
            TvConnection(backgroundScope, { currentTime }) {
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
    fun `a silent link that speaks again is kept and the replacement dropped`() = runTest {
        val tv = start()
        val link = ready()
        wait(7_000)
        tv.press(UP, Press.Tap)
        link.tv.heard(null)
        runCurrent()
        assertEquals(listOf(UP to Press.Tap), link.sent)
        wait(5_000)
        assertFalse(link.isClosed)
        assertEquals(2, attempts.size)
    }

    @Test
    fun `a silent link without a replacement is given up`() = runTest {
        start()
        val link = ready()
        wait(7_000)
        fail()
        wait(4_900)
        assertFalse(link.isClosed)
        wait(100)
        assertTrue(link.isClosed)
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

    @Test
    fun `an answer from an attempt that was given up is dropped`() = runTest {
        val tv = start()
        val slow = attempts.last()
        tv.networkFound()
        runCurrent()
        val good = ready()
        val late = FakeLink()
        slow.complete(late)
        runCurrent()
        tv.press(OK, Press.Tap)
        runCurrent()
        assertEquals(listOf(OK to Press.Tap), good.sent)
        assertTrue(late.sent.isEmpty())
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
        fun failFor(ms: Long) =
            repeat((ms / 10).toInt()) {
                if (!attempts.last().isCompleted) fail()
                wait(10)
            }
        failFor(14_000)
        assertEquals(listOf(0L, 0L, 250L, 500L, 1_000L, 2_000L, 5_000L, 5_000L), gaps())
        tv.select(false)
        startedAt.clear()
        failFor(70_000)
        assertEquals(30_000L, gaps().last())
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
        wait(6_000)
        tv.press(UP, Press.Down)
        runCurrent()
        first.tv.closed()
        tv.press(OK, Press.Tap)
        runCurrent()
        val second = ready()
        assertEquals(listOf(F12 to Press.Tap, OK to Press.Tap), second.sent)
        tv.press(UP, Press.Up)
        runCurrent()
        assertEquals(2, second.sent.size)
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

    /** What a finger or the phone's button does: a step at once, and "down" when it stays. */
    private fun TvConnection.holdKey(keyCode: Int) {
        press(keyCode, Press.Tap)
        press(keyCode, Press.Down)
    }

    @Test
    fun `volume up is one step however long it is held`() = runTest {
        val tv = start()
        val link = ready()
        tv.holdKey(LOUDER)
        wait(5_000)
        assertEquals(listOf(LOUDER to Press.Tap), link.sent)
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
        tv.press(LOUDER, Press.Tap)
        tv.press(QUIETER, Press.Tap)
        runCurrent()
        assertEquals(listOf(QUIETER to Press.Tap), link.sent)
    }

    @Test
    fun `power asked for during a break is not sent when the TV already did it`() = runTest {
        val tv = start()
        val first = ready()
        wait(6_000)
        first.tv.closed()
        tv.power()
        runCurrent()
        assertTrue(ready(FakeLink(screenOn = false)).sent.isEmpty())
    }

    @Test
    fun `power asked for during a break is sent when the TV has not done it`() = runTest {
        val tv = start()
        val first = ready()
        wait(6_000)
        first.tv.closed()
        tv.power()
        runCurrent()
        assertEquals(listOf(POWER to Press.Tap), ready().sent)
    }

    @Test
    fun `off is only what the TV itself says`() = runTest {
        val tv = start()
        val link = ready()
        link.tv.heard(false)
        runCurrent()
        assertEquals(Status.Off, tv.status.value)
        link.tv.heard(true)
        runCurrent()
        assertEquals(Status.Connected, tv.status.value)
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
        tv.paired()
        runCurrent()
        ready()
        assertEquals(Status.Connected, tv.status.value)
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
        link.tv.heard(null)
        tv.hide()
        wait(4_000)
        assertTrue(link.isClosed)
        wait(60_000)
        assertEquals(1, attempts.size)
    }

    @Test
    fun `a new address interrupts a hopeless attempt`() = runTest {
        val tv = start()
        tv.addressFound()
        runCurrent()
        assertEquals(2, attempts.size)
    }

    @Test
    fun `the first press after the phone slept notices the silence`() = runTest {
        var slept = 0L
        val tv =
            TvConnection(backgroundScope, { currentTime + slept }) {
                CompletableDeferred<Link>().also { attempts += it }.await()
            }
        tv.networkFound()
        tv.show()
        runCurrent()
        val stale = ready()
        slept = 60_000
        tv.press(OK, Press.Tap)
        runCurrent()
        assertTrue(stale.sent.isEmpty())
        assertEquals(listOf(OK to Press.Tap), ready().sent)
    }
}
