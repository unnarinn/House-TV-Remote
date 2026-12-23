package com.trustyremote.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.math.BigInteger
import java.net.Socket
import java.security.KeyFactory
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Framing, pairing and one connection, over real sockets and real encryption. */
class WireTest {

    private val tv = FakeTv(pingMs = 200)

    @After fun stop() = tv.close()

    private fun pairedPhone() = phone.also { me ->
        Pairing(me, "Phone", Socket()).use {
            it.start(tv.pairingAddress)
            assertEquals(tv.keyHash, it.finish(tv.code!!))
        }
    }

    private suspend fun open(me: Identity, key: String = tv.keyHash) =
        TlsLink.open(Socket(), tv.remoteAddress, me, key, DeviceInfo(app = "test"))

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
        assertThrows(IOException::class.java) { ByteArrayInputStream(byteArrayOf(-1, -1, -1, 7)).readFrame() }
        assertThrows(IOException::class.java) { ByteArrayInputStream(ByteArray(9) { -1 }).readFrame() }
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
            assertNull(it.finish(typo))
            assertNotNull(it.finish(code))
        }
    }

    @Test
    fun `a TV that makes new pairings wait is not reported as missing`() {
        tv.makesPairingWait = true
        assertThrows(TooManyAttemptsException::class.java) {
            Pairing(phone, "Phone", Socket()).use { it.start(tv.pairingAddress) }
        }
    }

    @Test
    fun `a paired phone sends keys, answers pings and hears the power state`() = runBlocking {
        val link = open(Identity.load(pairedPhone().keyBytes, phone.certificateBytes))
        assertTrue(link.screenOn)
        val power = CopyOnWriteArrayList<Boolean>()
        val closed = CountDownLatch(1)
        link.listen(
            object : LinkListener {
                override fun heard(screenOn: Boolean?) {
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

    @Test
    fun `a phone the TV does not know is told so`() {
        assertThrows(NotPairedException::class.java) { runBlocking { open(phone) } }
    }

    @Test
    fun `another TV at the same address is refused, and that does not count as not paired`() {
        val me = pairedPhone()
        val error = assertThrows(Exception::class.java) { runBlocking { open(me, key = "00") } }
        assertFalse(error is NotPairedException)
    }

    @Test
    fun `giving up closes the socket of a TV that never answers`() = runBlocking {
        val me = pairedPhone()
        tv.silent = true
        val socket = Socket()
        val attempt =
            async(Dispatchers.Default) {
                TlsLink.open(socket, tv.remoteAddress, me, tv.keyHash, DeviceInfo())
            }
        delay(500)
        attempt.cancel()
        assertThrows(CancellationException::class.java) { runBlocking { attempt.await() } }
        assertTrue(socket.isClosed)
    }

    private companion object {
        /** Making a key takes a while, so the tests share one phone. */
        val phone = Identity.create()
    }
}
