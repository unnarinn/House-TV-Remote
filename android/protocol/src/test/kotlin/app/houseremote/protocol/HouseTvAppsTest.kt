package app.houseremote.protocol

import app.houseremote.tvapps.ListedApp
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.measureTimeMillis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.ByteString.Companion.decodeHex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val loopback: InetAddress = InetAddress.getLoopbackAddress()

class HouseTvAppsTest {

    private val key = "c8c9cacbcccdcecfd0d1d2d3d4d5d6d7d8d9dadbdcdddedfe0e1e2e3e4e5e6e7".decodeHex()
    private val asked = ListApps(61001, key)

    /** By name. The answer has them the other way round. */
    private val apps =
        listOf(
            ListedApp("com.example.home", "Home", is_home_screen = true),
            ListedApp("com.example.news", "News"),
            ListedApp("com.example.films", "Películas", "010203".decodeHex()),
        )
    private val answer =
        ("000102030405060708090a0bd20575f860f429e2b39a57d42b86b5a7b3d367a09fe3b10d64576f6465fd3e001bbbb934e286" +
                "b893cbaa71f22b50221a339f48804cb8c407b58f2b4627adbbc9bfa251d029d41243baeef45070618ec581f44c55da1cadb7" +
                "39e6ac92a4e63c56f3cd10c2fc4d584258940a6b")
            .decodeHex()
            .toByteArray()

    /** DEVELOPERS.md of House TV Apps prints them, and its own test has them too. */
    @Test
    fun `the link and the answer stay as they were published`() {
        assertEquals("housetvapps://list?port=61001&key=yMnKy8zNzs_Q0dLT1NXW19jZ2tvc3d7f4OHi4-Tl5uc", asked.link)
        assertEquals(apps, asked.read(answer))
    }

    @Test
    fun `an answer to another link, a cut one, an altered one and one without a list are nothing`() {
        assertNull(ListApps().read(answer))
        // Locked with the same key. Inside is the start of a list that says it is longer than it is.
        val noList = "000102030405060708090a0bd22470a4a02bb652ce30520cd8f180446a4c".decodeHex().toByteArray()
        assertNull(asked.read(noList))
        for (size in listOf(0, 11, 12, answer.size - 1)) assertNull("$size bytes", asked.read(answer.copyOf(size)))
        assertNull(asked.read(answer.clone().also { it[20]++ }))
    }

    private val sockets = CopyOnWriteArrayList<Socket>()

    private fun newSocket() = Socket().also { sockets += it }

    private fun freePort() = ServerSocket(0, 50, loopback).use { it.localPort }

    /**
     * Opens the port of [asked] on this computer, a while after the link. It hangs up on the first [ignored] who come
     * and does [give] with the next.
     */
    private fun serveOnce(asked: ListApps, opensAfterMs: Long = 0, ignored: Int = 0, give: (Socket) -> Unit) =
        thread(isDaemon = true) {
            Thread.sleep(opensAfterMs)
            val phone =
                ServerSocket(asked.port, 50, loopback).use { server ->
                    repeat(ignored) { server.accept().close() }
                    server.accept()
                }
            phone.use(give)
        }

    private fun Socket.say(bytes: ByteArray) = getOutputStream().write(bytes)

    private fun pickUp(opensAfterMs: Long = 0, ignored: Int = 0, give: (Socket) -> Unit): List<ListedApp>? {
        val asked = ListApps(freePort(), key)
        serveOnce(asked, opensAfterMs, ignored, give)
        return runBlocking { withTimeout(5_000) { asked.pickUp(loopback, ::newSocket) } }
    }

    @Test
    fun `the list is picked up when it comes at once, late or in pieces`() {
        assertEquals(apps, pickUp { it.say(answer) })
        assertEquals("the port opens late", apps, pickUp(opensAfterMs = 300) { it.say(answer) })
        val slowly = pickUp { phone ->
            for (piece in listOf(0..4, 5..49, 50..answer.lastIndex)) {
                Thread.sleep(100)
                phone.say(answer.sliceArray(piece))
            }
        }
        assertEquals("in pieces", apps, slowly)
        assertTrue(sockets.all { it.isClosed })
    }

    /** Some VPNs let everybody in, also while the port on the TV is still closed. */
    @Test
    fun `who is let in and told nothing tries again after a pause`() {
        val ms = measureTimeMillis { assertEquals(apps, pickUp(ignored = 3) { it.say(answer) }) }
        assertTrue("$ms ms", ms >= 300)
    }

    /** What comes then is not the list, which is not the same as nobody being there. */
    @Test
    fun `a stranger at the port, or a TV that leaves halfway, is not waited for`() {
        val cut = pickUp {
            it.say(answer.copyOf(50))
            Thread.sleep(100) // Windows throws away what has not been read when the connection breaks
            it.setSoLinger(true, 0) // breaks the connection
        }
        assertNull("half", cut)
        var said = 0
        val endless = pickUp {
            try {
                while (true) {
                    it.say(ByteArray(1 shl 20))
                    said++
                }
            } catch (_: IOException) {}
        }
        assertNull("endless", endless)
        assertTrue("$said MB", said < 32)
        assertTrue(sockets.all { it.isClosed })
    }

    @Test
    fun `giving up hangs up`() {
        val asked = ListApps(freePort(), key)
        val came = CountDownLatch(1)
        val left = CountDownLatch(1)
        serveOnce(asked) { phone ->
            came.countDown()
            runCatching { phone.getInputStream().read() }
            left.countDown()
        }
        val picking = CoroutineScope(Dispatchers.Default).launch { asked.pickUp(loopback, ::newSocket) }
        assertTrue(came.await(3, TimeUnit.SECONDS))
        picking.cancel()
        assertTrue(left.await(3, TimeUnit.SECONDS))
        runBlocking { withTimeout(3_000) { picking.join() } }
    }
}
