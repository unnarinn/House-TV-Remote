package app.houseremote.protocol

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.GeneralSecurityException
import java.text.Collator
import javax.net.ssl.SSLSocket
import okio.Buffer
import okio.ByteString

const val SHIELD_APPS_PORT = 8987

private const val HELLO = 1
private const val ACCESS = 10
private const val APPS = 1009

private const val SHOW_LEVEL = 1000
private const val SHOW_CODE = 1101
private const val CODE_SHOWN = 1103
private const val TRY_CODE = 1105
private const val CODE_TRIED = 2101

private const val ASK_LIST = 0
private const val LIST = 1
private const val START = 2
private const val STARTED = 3

private const val FULL_ACCESS = 1000

private const val PAIRED = 1
private const val WRONG_CODE = 2
private const val TOO_LATE = 4
private const val REPLACED = 5

/** Host details 64, size before a long message 128, says when a code is too old 512, echo 1024, apps 8192. */
private const val FEATURES = 64 or 128 or 512 or 1024 or 8192

private const val ANSWER_MS = 10_000

/** [id] is its package name. */
data class TvApp(val id: String, val name: String)

/** In the order of the phone's language, which has Í near I and not after Z. */
internal fun <T> List<T>.byName(name: (T) -> String) = sortedWith(compareBy(Collator.getInstance(), name))

/** What a Shield gives a phone that has typed its code: [identity] to be let in with, and [shieldKey] to know it by. */
class ShieldPass(val identity: Identity, val shieldKey: String)

/**
 * NVIDIA's own service on a Shield, which can list and start its apps. It is a second pairing beside the one for the
 * keys, and is open only while it is needed. All calls block; closing [socket] stops them.
 */
class ShieldApps(private val socket: Socket) : AutoCloseable {

    private lateinit var tls: SSLSocket
    private lateinit var messages: EnvelopeReader

    /**
     * False when the Shield does not know the [pass], or there is none. Only without one can it then be asked to show a
     * code, because it may have hung up on a [pass] that it does not know.
     */
    fun open(address: InetSocketAddress, name: String, pass: ShieldPass?): Boolean {
        try {
            tls = openTls(socket, address, pass?.identity, pass?.shieldKey)
            tls.soTimeout = ANSWER_MS
            messages = EnvelopeReader(tls.inputStream)
            send(HELLO, Hello(command = 1, name = name, platform = 1, features = FEATURES).encodeByteString())
            return AccessLevel.ADAPTER.decode(answer(ACCESS, SHOW_LEVEL)).level == FULL_ACCESS
        } catch (e: IOException) {
            if (pass != null && e.isRejectedCertificate()) return false else throw e
        }
    }

    /** Returns once the Shield shows a code. */
    fun showCode() {
        ask(ACCESS, SHOW_CODE)
        answer(ACCESS, CODE_SHOWN)
    }

    /** Null for a wrong or too old code. Then [showCode] is needed again. */
    fun finish(code: String, phone: String): ShieldPass? {
        ask(ACCESS, TRY_CODE, TypedCode(code, phone).encodeByteString())
        val tried = CodeAnswer.ADAPTER.decode(answer(ACCESS, CODE_TRIED))
        when (tried.result) {
            PAIRED -> {}
            WRONG_CODE,
            TOO_LATE,
            REPLACED -> return null
            else -> throw IOException("the Shield could not pair: ${tried.result}")
        }
        val identity =
            try {
                Identity.load(tried.private_key.toByteArray(), tried.certificate.toByteArray())
            } catch (e: GeneralSecurityException) {
                throw IOException("the Shield gave a key that cannot be read", e)
            }
        return ShieldPass(identity, tls.peerCertificate.keyHash())
    }

    /** The apps on the Shield's home screen, by name. It lists some of them twice. */
    fun list(): List<TvApp> {
        ask(APPS, ASK_LIST)
        return ShieldAppList.ADAPTER.decode(answer(APPS, LIST))
            .apps
            .filter { it.on_home_screen }
            .map { TvApp(it.id, it.name) }
            .distinctBy { it.id }
            .byName { it.name }
    }

    /** False when the Shield no longer has the app. */
    fun start(id: String): Boolean {
        ask(APPS, START, StartApp(id).encodeByteString())
        return StartAnswer.ADAPTER.decode(answer(APPS, STARTED)).result == 0
    }

    private fun ask(service: Int, command: Int, body: ByteString = ByteString.EMPTY) =
        send(service, Command(command, body).encodeByteString())

    /** The Shield takes each write for one message. */
    private fun send(service: Int, payload: ByteString) =
        tls.outputStream.write(Envelope(service, payload, service).encode())

    /** The Shield also tells what nobody asked for. That is passed over. */
    private fun answer(service: Int, command: Int): ByteString {
        while (true) {
            val message = messages.read()
            if (message.service != service) continue
            val answer = Command.ADAPTER.decode(message.payload)
            if (answer.command == command) return answer.body
        }
    }

    override fun close() = socket.close()
}

/** The number of the field with the size. */
private const val SIZE = 4L

/**
 * Finds the messages in what NVIDIA's service sends. They have no length in front. The fields of one come in rising
 * order, so it ends where the order starts again or where nothing more has arrived. A long one is announced by a
 * message with only its size, which therefore also ends the one before it.
 */
internal class EnvelopeReader(private val input: InputStream) {
    private val arrived = Buffer()
    private val chunk = ByteArray(8192)

    fun read(): Envelope {
        val first = decode(waitFor { end() })
        return if (first.size == 0) first else decode(waitFor { first.size.toLong().takeIf { it <= arrived.size } })
    }

    private fun waitFor(length: () -> Long?): Long {
        while (true) {
            length()?.let { if (it > 0) return it }
            if (arrived.size > MAX_MESSAGE) throw IOException("no end in ${arrived.size} bytes")
            val count = input.read(chunk)
            if (count < 0) throw IOException("the Shield closed the connection")
            arrived.write(chunk, 0, count)
        }
    }

    private fun decode(length: Long) = Envelope.ADAPTER.decode(arrived.readByteString(length))

    /** Null while the end of a field has not arrived. */
    private fun end(): Long? {
        val rest = arrived.copy()
        var last = 0L
        try {
            while (true) {
                val end = arrived.size - rest.size
                if (rest.exhausted()) return end
                val tag = rest.number()
                if (tag shr 3 <= last || (last > 0 && tag shr 3 == SIZE)) return end
                last = tag shr 3
                val value = rest.number()
                if (tag and 7 == 2L) rest.skip(value)
            }
        } catch (_: EOFException) {
            return null
        }
    }

    private fun Buffer.number(): Long {
        var value = 0L
        var shift = 0
        while (true) {
            val byte = readByte().toLong()
            value = value or ((byte and 127) shl shift)
            if (byte >= 0) return value
            shift += 7
        }
    }
}
