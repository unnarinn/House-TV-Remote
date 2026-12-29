package app.houseremote.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLProtocolException
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.toByteString
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hears everything and does nothing. */
private open class Ears : LinkListener {
    override fun heard(screenOn: Boolean?, volume: Volume?) = Unit

    override fun voiceEnded(session: Int?) = Unit

    override fun fieldOpened(field: TvField?) = Unit

    override fun appShown(app: String) = Unit

    override fun keyboardMoved(isUp: Boolean) = Unit

    override fun textChanged(counter: Int, text: String, byPhone: Boolean) = Unit

    override fun refused(link: OpenLink) = Unit

    override fun closed() = Unit
}

/** Framing, pairing and one connection, over real sockets and real encryption. */
class WireTest {

    private var tv = FakeTv(pingMs = 200)

    @After fun stop() = tv.close()

    private fun pairedPhone() = phone.also { me ->
        Pairing(me, "Phone", Socket()).use {
            it.start(tv.pairingAddress)
            assertTrue(it.send(tv.code!!))
            assertEquals(tv.keyHash, it.answer())
        }
    }

    private suspend fun open(me: Identity, key: String = tv.keyHash, newSocket: () -> Socket = ::Socket) =
        TlsLink.open(newSocket, tv.remoteAddress, me, key, DeviceInfo(app = "test"))

    private fun until(what: () -> Boolean) {
        val end = System.nanoTime() + 3_000_000_000
        while (!what()) {
            assertTrue("took more than 3 s", System.nanoTime() < end)
            Thread.sleep(5)
        }
    }

    @Test
    fun `a message that arrives one byte at a time is read whole`() {
        val long = ByteArray(300) { it.toByte() }
        val out =
            ByteArrayOutputStream().apply {
                writeFrame(long)
                writeFrame(byteArrayOf(7))
            }
        val slow =
            object : InputStream() {
                val bytes = ByteArrayInputStream(out.toByteArray())

                override fun read() = bytes.read()

                override fun read(b: ByteArray, off: Int, len: Int) = bytes.read(b, off, 1)
            }
        assertArrayEquals(long, slow.readFrame())
        assertArrayEquals(byteArrayOf(7), slow.readFrame())
        assertNull(slow.readFrame())
    }

    @Test
    fun `a message that is cut off or absurdly long is an error`() {
        assertThrows(EOFException::class.java) { ByteArrayInputStream(byteArrayOf(5, 1, 2)).readFrame() }
        assertThrows(EOFException::class.java) { ByteArrayInputStream(byteArrayOf(-1)).readFrame() }
        for (long in listOf(byteArrayOf(-1, -1, -1, 7), ByteArray(9) { -1 })) {
            val error = assertThrows(IOException::class.java) { ByteArrayInputStream(long).readFrame() }
            assertFalse("only its end stopped it", error is EOFException)
        }
    }

    /** The expected values were computed separately, with Python's hashlib. */
    @Test
    fun `the pairing secret is the one the TV expects`() {
        fun key(modulus: String) =
            KeyFactory.getInstance("RSA")
                .generatePublic(RSAPublicKeySpec(BigInteger(modulus, 16), BigInteger.valueOf(65537))) as RSAPublicKey
        val phone =
            key(
                "C336F67581E74EF5E8E25D940ED904759531985D5D9DC9F81818E811892F902BD23F0824128B2F330C5C7FD0A6A3A4506513270E269E0D37F2A74DE452E6B439",
            )
        val tv =
            key(
                "9DA170B339263059F28C105D1FB17C2390C192CFD3AC94AF0F21DDB66CAD4A268D116ECE1738F7D93D9C172411E20B8F6B0D549B6F03675A1600A35A099950D9",
            )
        val secret = pairingSecret(phone, tv, "5E5AF0")
        assertEquals(
            "5e02c37a4a614023ca0a14afd00936c0b2a65d05d4504563f785b8768d835ddc",
            secret?.joinToString("") { "%02x".format(it) },
        )
        assertNull(pairingSecret(phone, tv, "5F5AF0"))
    }

    @Test
    fun `a typo can be corrected without a new code`() {
        Pairing(phone, "Phone", Socket()).use {
            it.start(tv.pairingAddress)
            val code = tv.code!!
            val typo = "%02X".format(code.take(2).toInt(16) xor 1) + code.drop(2)
            assertFalse(it.send(typo))
            assertTrue(it.send(code))
            assertEquals(tv.keyHash, it.answer())
        }
    }

    /** One wrong code in 256 has the right check value. */
    @Test
    fun `a wrong code that only the TV can tell from the right one does not pair`() {
        Pairing(phone, "Phone", Socket()).use { pairing ->
            pairing.start(tv.pairingAddress)
            val codes = (0..0xffffff).asSequence().map { "%06X".format(it) }
            assertTrue(codes.any { it != tv.code && pairing.send(it) })
            assertThrows(IOException::class.java) { pairing.answer() }
        }
    }

    /** The proof of the code is made from RSA keys, which all real TVs have. */
    @Test
    fun `a device with another kind of key is turned away before it shows a code`() {
        val pair = KeyPairGenerator.getInstance("EC").generateKeyPair()
        val name = X500Name("CN=atvremote/1")
        val now = Date()
        val certificate =
            JcaX509v3CertificateBuilder(name, BigInteger.ONE, now, now, name, pair.public)
                .build(JcaContentSignerBuilder("SHA256withECDSA").build(pair.private))
        tv.close()
        tv = FakeTv(pingMs = 200, Identity(pair.private, JcaX509CertificateConverter().getCertificate(certificate)))
        assertThrows(IOException::class.java) {
            Pairing(phone, "Phone", Socket()).use { it.start(tv.pairingAddress) }
        }
        assertTrue("was asked for a code", tv.heard.isEmpty())
    }

    /** The bytes are from people who read them off real TVs, except for the features, which this app chooses. */
    @Test
    fun `pairing and keys are written as real TVs read them`() = runBlocking {
        val link = open(pairedPhone())
        link.listen(Ears())
        link.send(24, Press.Down)
        until { tv.keys.isNotEmpty() }
        val expected =
            listOf(
                listOf(8, 2, 16, 200, 1, 162, 1, 8, 10, 4, 8, 3, 16, 6, 24, 1),
                listOf(8, 2, 16, 200, 1, 242, 1, 8, 10, 4, 8, 3, 16, 6, 16, 1),
                listOf(82, 4, 8, 24, 16, 1),
                listOf(18, 3, 8, 227, 4), // 611: pings, keys, power, volume and links, and not yet typing or voice
            )
        for (message in expected) assertTrue("$message", message.map { it.toByte() } in tv.heard)
    }

    @Test
    fun `a TV that makes new pairings wait is not reported as missing`() {
        tv.makesPairingWait = true
        // The 4 s that the app gives the TV are 0.2 s here.
        val impatient =
            object : Socket() {
                override fun setSoTimeout(timeout: Int) = super.setSoTimeout(timeout / 20)
            }
        assertThrows(TooManyAttemptsException::class.java) {
            Pairing(phone, "Phone", impatient).use { it.start(tv.pairingAddress) }
        }
    }

    @Test
    fun `a paired phone sends keys, answers pings and hears the power state`() = runBlocking {
        val link = open(Identity.load(pairedPhone().keyBytes, phone.certificateBytes))
        assertTrue(link.screenOn)
        assertEquals("Fake TV", link.model)
        val power = CopyOnWriteArrayList<Boolean>()
        val closed = CountDownLatch(1)
        link.listen(
            object : Ears() {
                override fun heard(screenOn: Boolean?, volume: Volume?) {
                    screenOn?.let { power += it }
                }

                override fun closed() = closed.countDown()
            },
        )
        link.send(26, Press.Tap)
        link.send(19, Press.Down)
        link.send(19, Press.Up)
        until { tv.keys.size == 3 && tv.pongs.size >= 2 && power.isNotEmpty() }
        assertEquals(listOf(26 to 3, 19 to 1, 19 to 2), tv.keys)
        assertEquals(listOf(1, 2), tv.pongs.take(2))
        assertEquals(listOf(false), power)
        tv.hangUp()
        assertTrue(closed.await(3, TimeUnit.SECONDS))
    }

    /** This also stops a key that the TV still repeats. */
    @Test
    fun `closing a link hangs up on the TV`() = runBlocking {
        val link = open(pairedPhone())
        link.listen(Ears())
        link.close()
        until { !tv.isConnected }
    }

    @Test
    fun `the TV's volume is known from the start and after each change`() = runBlocking {
        val link = open(pairedPhone())
        assertEquals(Volume(level = 5, max = 15, muted = false), link.volume)
        val heard = CopyOnWriteArrayList<Volume>()
        link.listen(
            object : Ears() {
                override fun heard(screenOn: Boolean?, volume: Volume?) {
                    volume?.let { heard += it }
                }
            },
        )
        link.send(25, Press.Tap)
        until { heard.isNotEmpty() }
        assertEquals(listOf(Volume(level = 4, max = 15, muted = false)), heard)
    }

    /** The TV must have the key by the time it answers, because that answer lets the next step up go. */
    @Test
    fun `a TV that is asked whether it is on answers after the key before, every time`() = runBlocking {
        val link = open(pairedPhone())
        val keysByAnswer = CopyOnWriteArrayList<Int>()
        link.listen(
            object : Ears() {
                override fun heard(screenOn: Boolean?, volume: Volume?) {
                    if (screenOn == true) keysByAnswer += tv.keys.size
                }
            },
        )
        for (step in 1..2) {
            link.send(24, Press.Tap)
            link.askWhetherOn()
            until { keysByAnswer.size == step }
        }
        assertEquals(listOf(1, 2), keysByAnswer)
    }

    @Test
    fun `a level from a TV that does not know it is not believed`() = runBlocking {
        tv.volume = VolumeState(control = 1, max = 100, level = 40)
        assertEquals(0, open(pairedPhone()).volume?.max)
    }

    @Test
    fun `what is said reaches the TV unchanged, and the TV listens only then`() = runBlocking {
        val link = open(pairedPhone())
        val ended = CopyOnWriteArrayList<Int?>()
        link.listen(
            object : Ears() {
                override fun voiceEnded(session: Int?) {
                    ended += session
                }
            },
        )
        assertFalse(tv.listens)
        val samples = byteArrayOf(8, 1, 0, -128)
        link.startVoice(-1)
        link.sendVoice(samples)
        until { tv.voice.size == 2 }
        assertTrue(tv.listens)
        link.stopVoice(-1)
        until { ended.isNotEmpty() && !tv.listens }
        assertEquals(listOf(VoiceBegin(-1, 16_000, 16, 2), samples.toByteString(), VoiceEnd(-1)), tv.voice)
        assertEquals(listOf(-1), ended)
    }

    /** The numbers are what Stremio's search said on Google's TV emulator. */
    @Test
    fun `a text field is read, written and entered, also after something was said`() = runBlocking {
        tv.field = FieldReport(Editor(1, 0x10001, 0x10000003, "Search"), TextState(4, "du"))
        tv.keyboardUp = true
        val link = open(pairedPhone())
        val fields = CopyOnWriteArrayList<TvField?>()
        val keyboard = CopyOnWriteArrayList<Boolean>()
        link.listen(
            object : Ears() {
                override fun fieldOpened(field: TvField?) {
                    fields += field
                }

                override fun keyboardMoved(isUp: Boolean) {
                    keyboard += isUp
                }
            },
        )
        assertFalse(tv.takesText)
        link.setTyping(true)
        until { keyboard.isNotEmpty() }
        assertEquals(listOf(true), keyboard)
        assertEquals(TvField(1, 4, "du", "Search", action = 3, Writing.Words, isSecret = false), fields.single())
        link.startVoice(-1)
        link.stopVoice(-1)
        link.write(1, 4, Change(2, 2, "ne"))
        link.enter(1, 4, 3)
        until { tv.edits.size == 2 }
        assertTrue(tv.takesText)
        val sent = listOf(Edit(change = Change(2, 2, "ne")), Edit(action = FieldAction(3)))
        assertEquals(sent.map { TextEdit(1, 4, listOf(it)) }, tv.edits)
        link.setTyping(false)
        until { !tv.takesText }
    }

    /** What a TCL says while it shows an HDMI input. */
    @Test
    fun `the app on the screen is named, also when it has no text field`() = runBlocking {
        tv.field = FieldReport(Editor(app = "com.tcl.tv"))
        val link = open(pairedPhone())
        val apps = CopyOnWriteArrayList<String>()
        link.listen(
            object : Ears() {
                override fun appShown(app: String) {
                    apps += app
                }
            },
        )
        link.setTyping(true)
        until { apps.isNotEmpty() }
        assertEquals(listOf("com.tcl.tv"), apps)
    }

    /** The first is the hardware of TCLs whose addresses are known. */
    @Test
    fun `an HDMI input is opened by its address only on the TV that it was tried on`() = runBlocking {
        for ((hardware, isKnown) in listOf("G08_4K_GB/G08/Smart TV Pro" to true, "G10/G10/Smart TV Pro" to false)) {
            tv.close()
            tv = FakeTv(pingMs = 200, Identity.create("2.5.4.46=$hardware,CN=atvremote/1"))
            val link = open(pairedPhone())
            link.listen(Ears())
            for (press in listOf(Press.Tap, Press.Down, Press.Up)) link.send(244, press)
            link.send(19, Press.Tap)
            until { (19 to 3) in tv.keys }
            val address = "content://android.media.tv/passthrough/com.tcl.tvinput%2F.TvPassThroughService%2FHW16"
            assertEquals(if (isKnown) List(2) { OpenLink(address) } else emptyList(), tv.links)
            assertEquals(if (isKnown) emptyList() else listOf(244 to 3, 244 to 1, 244 to 2), tv.keys - (19 to 3))
        }
    }

    /** A TV that gets a package or the flag for the store with the first one takes it to its Play Store. */
    @Test
    fun `a link goes with nothing else, or with the app that it is for`() = runBlocking {
        val link = open(pairedPhone())
        link.listen(Ears())
        link.open(OpenLink("a://b"))
        link.open(OpenLink("a://b", "c.d", true))
        link.send(19, Press.Tap)
        until { tv.keys.isNotEmpty() }
        val text = "a://b".map { it.code }
        val bare = listOf(210, 5, 7, 10, 5) + text
        val named = listOf(210, 5, 14, 10, 5) + text + listOf(18, 3) + "c.d".map { it.code } + listOf(24, 1)
        assertEquals(listOf(bare, named).map { it.map(Int::toByte) }, tv.heard.filter { it[0] == bare[0].toByte() })
    }

    /** Any other socket can end up on mobile data, where the TV cannot be reached. */
    @Test
    fun `the list is picked up over the same kind of socket as everything else`() = runBlocking {
        val sockets = CopyOnWriteArrayList<Socket>()
        val link = open(pairedPhone()) { Socket().also { sockets += it } }
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) { server.accept().use { it.getOutputStream().write(1) } }
            assertNull(link.pickUp(ListApps(server.localPort, ByteArray(32).toByteString())))
            assertEquals(listOf(tv.remoteAddress.port, server.localPort), sockets.map { it.port })
        }
    }

    /** The clock stands still, so that nothing that waits for the TV is too old when this computer is slow. */
    @Test
    fun `a TV without House TV Apps says so, and then opens its page once`() = runBlocking {
        val me = pairedPhone()
        val scope = CoroutineScope(Dispatchers.Default)
        for (hangsUp in listOf(true, false)) {
            tv.refusesLinks = true
            tv.hangsUp = hangsUp
            tv.links.clear()
            val connection = TvConnection(scope, now = { 0 }) { open(me) }
            connection.networkFound()
            connection.show()
            until { connection.model.value != null }
            assertEquals(Listing.Missing, connection.listApps())
            tv.refusesLinks = false
            connection.openHouseTvAppsPage()
            until { tv.links.size == 2 }
            connection.press(19, Press.Tap)
            until { tv.keys.isNotEmpty() }
            assertEquals("hangs up: $hangsUp", houseTvAppsPage, tv.links.last())
            assertEquals(2, tv.links.size)
            tv.keys.clear()
            connection.close()
        }
        scope.cancel()
    }

    @Test
    fun `a TV that cannot listen ends it, and the connection stays`() = runBlocking {
        val link = open(pairedPhone())
        assertTrue(link.canListen)
        val heard = CopyOnWriteArrayList<String>()
        link.listen(
            object : Ears() {
                override fun voiceEnded(session: Int?) {
                    heard += "ended $session"
                }

                override fun closed() {
                    heard += "closed"
                }
            },
        )
        tv.refusesVoice = true
        link.startVoice(-1)
        until { heard.isNotEmpty() }
        link.send(19, Press.Tap)
        until { tv.keys.isNotEmpty() }
        assertEquals(listOf("ended null"), heard)
    }

    /** 615 is what TVs without voice say. */
    @Test
    fun `a TV that does not offer to listen is known by that`() = runBlocking {
        tv.features = 615
        assertFalse(open(pairedPhone()).canListen)
    }

    @Test
    fun `a phone the TV does not know is told so`() {
        assertThrows(NotPairedException::class.java) { runBlocking { open(phone) } }
    }

    /** The words are Android's own. The computer that runs the other tests says it differently. */
    @Test
    fun `a refusal is recognised in what Android says, also inside another error`() {
        val refusal = SSLProtocolException("Read error: SSLV3_ALERT_CERTIFICATE_UNKNOWN (external/boringssl)")
        val handshake = SSLHandshakeException("Handshake failed").initCause(refusal)
        val other = SSLHandshakeException("Failure in SSL library: SSLV3_ALERT_HANDSHAKE_FAILURE")
        assertEquals(
            listOf(true, true, false),
            listOf(refusal, handshake, other).map { it.isRejectedCertificate() },
        )
    }

    @Test
    fun `another TV at the same address is refused, and that does not count as not paired`() {
        val me = pairedPhone()
        assertThrows(WrongTvException::class.java) { runBlocking { open(me, key = "00") } }
    }

    @Test
    fun `giving up closes the socket of a TV that never answers`() = runBlocking {
        val me = pairedPhone()
        tv.silent = true
        val socket = Socket()
        val attempt =
            async(Dispatchers.Default) {
                TlsLink.open({ socket }, tv.remoteAddress, me, tv.keyHash, DeviceInfo())
            }
        until { tv.isConnected }
        attempt.cancel()
        assertThrows(CancellationException::class.java) { runBlocking { attempt.await() } }
        assertTrue(socket.isClosed)
    }

    @Test
    fun `giving up a pairing hangs up, and does not count as a failure`() = runBlocking {
        val socket = Socket()
        val attempt =
            async(Dispatchers.IO) {
                Pairing(phone, "Phone", socket).useUntilCancelled {
                    it.start(tv.pairingAddress)
                    it.answer()
                }
            }
        until { tv.code != null }
        attempt.cancel()
        assertThrows(CancellationException::class.java) { runBlocking { attempt.await() } }
        assertTrue(socket.isClosed)
    }

    private companion object {
        /** Making a key takes a while, so the tests share one phone. */
        val phone = Identity.create()
    }
}
