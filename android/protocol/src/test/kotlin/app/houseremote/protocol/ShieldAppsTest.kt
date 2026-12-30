package app.houseremote.protocol

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.cert.CertificateException
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** NVIDIA's service. It takes each read for one message. */
private class FakeShield(private val apps: List<ShieldListedApp>) : AutoCloseable {

    val identity = Identity.create()
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val known = CopyOnWriteArraySet<String>()
    private val codes = ArrayDeque(listOf("012345", "678901"))

    val address
        get() = InetSocketAddress("127.0.0.1", server.localPort)

    val started = CopyOnWriteArrayList<String>()

    /** Turns down an unknown certificate while encryption starts, instead of giving it no access. */
    @Volatile var strict = false

    /** What the right code gets instead of a key and a certificate that work. */
    @Volatile var insteadOfPass: CodeAnswer? = null

    init {
        thread(isDaemon = true) {
            try {
                while (true) {
                    val socket = server.accept()
                    thread(isDaemon = true) {
                        try {
                            serve(socket)
                            socket.close()
                        } catch (_: IOException) {
                            socket.closeAfterPhone()
                        }
                    }
                }
            } catch (_: IOException) {}
        }
    }

    fun forgetEveryone() = known.clear()

    override fun close() = server.close()

    private fun serve(socket: Socket) {
        var phone: String? = null
        val tls =
            serveTls(socket, identity) {
                phone = it.keyHash()
                if (strict && phone !in known) throw CertificateException("unknown phone")
            }
        tls.wantClientAuth = true
        tls.startHandshake()
        val full = phone in known
        var code = ""
        val chunk = ByteArray(2048)
        while (true) {
            val count = tls.inputStream.read(chunk)
            if (count < 0) return
            val message = Envelope.ADAPTER.decode(chunk.toByteString(0, count))
            val asked = if (message.service == 1) null else Command.ADAPTER.decode(message.payload)
            when (message.same_service to asked?.command) {
                1 to null -> {
                    tls.say(11, 2101)
                    tls.say(10, 1000, AccessLevel(if (full) 1000 else 1).encode())
                }
                10 to 1101 -> {
                    code = codes.removeFirst()
                    tls.say(10, 1103)
                }
                10 to 1105 -> {
                    val typed = TypedCode.ADAPTER.decode(asked!!.body)
                    val answer =
                        if (typed.code != code || typed.phone.isEmpty()) CodeAnswer(result = 2)
                        else insteadOfPass ?: newPass()
                    tls.say(10, 2101, answer.encode())
                }
                1009 to 0 -> if (full) tls.say(1009, 1, ShieldAppList(apps).encode()) else return
                1009 to 2 -> {
                    val id = StartApp.ADAPTER.decode(asked!!.body).id
                    started += id
                    tls.say(1009, 3, StartAnswer(if (apps.any { it.id == id }) 0 else 1).encode())
                }
            }
        }
    }

    private fun newPass(): CodeAnswer {
        val issued = Identity.create()
        known += issued.certificate.keyHash()
        return CodeAnswer(1, issued.keyBytes.toByteString(), issued.certificateBytes.toByteString())
    }

    private fun SSLSocket.say(service: Int, command: Int, body: ByteArray = ByteArray(0)) {
        val message = Envelope(service, Command(command, body.toByteString()).encodeByteString()).encode()
        if (message.size > 2048) outputStream.write(Envelope(size = message.size).encode())
        outputStream.write(message)
    }
}

class ShieldAppsTest {

    private val many = List(200) { ShieldListedApp("app.$it", "Name $it", on_home_screen = true) }
    private val shield =
        FakeShield(
            listOf(
                ShieldListedApp("tv.plex", "plex", on_home_screen = true),
                ShieldListedApp("tv.kodi", "Kodi", on_home_screen = true),
                ShieldListedApp("is.island", "Ísland", on_home_screen = true),
                ShieldListedApp("hidden", "A service", on_home_screen = false),
                ShieldListedApp("tv.plex", "Plex again", on_home_screen = true),
            ) + many,
        )

    @After fun stop() = shield.close()

    private fun <T> visit(pass: ShieldPass?, what: ShieldApps.(Boolean) -> T) =
        ShieldApps(Socket()).use { it.what(it.open(shield.address, "Phone", pass)) }

    private fun pairedPhone() =
        visit(null) {
            showCode()
            finish("012345", "phone")!!
        }

    @Test
    fun `after a wrong code the next one gives a pass that is let in`() {
        val pass =
            visit(null) { letIn ->
                assertFalse(letIn)
                showCode()
                assertNull(finish("999999", "phone"))
                showCode()
                finish("678901", "phone")!!
            }
        assertEquals(shield.identity.certificate.keyHash(), pass.shieldKey)
        assertTrue(visit(pass) { it })
    }

    @Test
    fun `a Shield that has forgotten the phone asks for a new code`() {
        val pass = pairedPhone()
        shield.forgetEveryone()
        assertFalse(visit(pass) { it })
        shield.strict = true
        assertFalse(visit(pass) { it })
    }

    @Test
    fun `another machine at the Shield's address is not let in on the Shield's pass`() {
        val other = ShieldPass(pairedPhone().identity, Identity.create().certificate.keyHash())
        assertThrows(IOException::class.java) { visit(other) {} }
    }

    @Test
    fun `a pass that cannot be read is an error like a broken connection`() {
        shield.insteadOfPass = CodeAnswer(1, "no key".encodeUtf8(), "no certificate".encodeUtf8())
        assertThrows(IOException::class.java) { pairedPhone() }
    }

    @Test
    fun `a right code for which the Shield cannot make a pass is not called wrong`() {
        shield.insteadOfPass = CodeAnswer(result = 3)
        assertThrows(IOException::class.java) { pairedPhone() }
    }

    @Test
    fun `lists each app of the home screen once, and starts one`() {
        visit(pairedPhone()) {
            val apps = list()
            assertEquals(listOf(TvApp("is.island", "Ísland"), TvApp("tv.kodi", "Kodi")), apps.take(2))
            assertEquals(TvApp("tv.plex", "plex"), apps.last())
            assertEquals(203, apps.size)
            assertTrue(start("tv.plex"))
            assertFalse(start("gone"))
        }
        assertEquals(listOf("tv.plex", "gone"), shield.started)
    }

    @Test
    fun `messages are found however they arrive`() {
        val short = Envelope(10, "ab".encodeUtf8(), 10)
        val long = Envelope(1009, ByteArray(5000) { 8 }.toByteString(), 1009)
        val bytes = short.encode() + short.encode() + Envelope(size = long.encode().size).encode() + long.encode()
        // A cut between two fields is left out: a short message comes in one piece, and nothing in it tells otherwise.
        for (cut in listOf(1, 3, 5, 8, 9, 12, 16, 18, 19, 20, 24, 3000)) {
            val pieces = listOf(bytes.copyOfRange(0, cut), bytes.copyOfRange(cut, bytes.size))
            val reader =
                EnvelopeReader(SequenceInputStream(Collections.enumeration(pieces.map(::ByteArrayInputStream))))
            assertEquals("cut at $cut", listOf(short, short, long), List(3) { reader.read() })
        }
    }

    @Test
    fun `a message that goes on forever is given up`() {
        val zeros =
            object : InputStream() {
                override fun read() = 0
            }
        val start = ByteArrayInputStream(Envelope(size = Int.MAX_VALUE).encode())
        assertThrows(IOException::class.java) { EnvelopeReader(SequenceInputStream(start, zeros)).read() }
    }
}
