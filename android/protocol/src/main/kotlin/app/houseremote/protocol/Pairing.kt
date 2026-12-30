package app.houseremote.protocol

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey
import javax.net.ssl.SSLSocket
import okio.ByteString.Companion.toByteString

const val PAIRING_PORT = 6467
const val CODE_LENGTH = 6

private const val HEX = 3
private const val TYPES_THE_CODE = 1

/**
 * The proof that the user read the code on this TV: a hash of both public keys and the last two bytes of the code. The
 * first byte of the code is a check value. Returns null when it does not fit, which means a typo.
 */
internal fun pairingSecret(phone: RSAPublicKey, tv: RSAPublicKey, code: String): ByteArray? {
    val bytes = code.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    val digest = MessageDigest.getInstance("SHA-256")
    for (key in listOf(phone, tv)) {
        digest.update(key.modulus.toByteArray().withoutSignByte())
        digest.update(key.publicExponent.toByteArray().withoutSignByte())
    }
    digest.update(bytes, 1, 2)
    return digest.digest().takeIf { it[0] == bytes[0] }
}

/** Java puts a zero byte before a number whose first bit is set. The TV hashes the number without it. */
private fun ByteArray.withoutSignByte() = if (this[0] == 0.toByte()) copyOfRange(1, size) else this

/** The TV accepts the connection but does not start encryption. It does this after too many codes in a row. */
class TooManyAttemptsException : IOException("the TV makes new pairings wait")

/** One pairing, from asking the TV to show a code until the TV has saved the certificate. All calls block. */
class Pairing(private val identity: Identity, private val name: String, private val socket: Socket) : AutoCloseable {

    private lateinit var tls: SSLSocket
    private lateinit var tvPublicKey: RSAPublicKey

    /** Returns once the TV shows its code. */
    fun start(address: InetSocketAddress) {
        tls =
            try {
                openTls(socket, address, identity, tvKey = null)
            } catch (e: SocketTimeoutException) {
                if (socket.isConnected) throw TooManyAttemptsException() else throw e
            }
        tvPublicKey =
            tls.peerCertificate.publicKey as? RSAPublicKey ?: throw IOException("the TV's key is not an RSA key")
        val hex = CodeFormat(HEX, CODE_LENGTH)
        ask(PairingMessage(request = PairingRequest("atvremote", name)))
        ask(PairingMessage(options = PairingOptions(input = listOf(hex), preferred_role = TYPES_THE_CODE)))
        ask(PairingMessage(configuration = PairingConfiguration(hex, TYPES_THE_CODE)))
        tls.soTimeout = 0
    }

    /** False for a mistyped code. The TV is not told and keeps waiting for another try. */
    fun send(code: String): Boolean {
        val phonePublicKey = identity.certificate.publicKey as RSAPublicKey
        val secret = pairingSecret(phonePublicKey, tvPublicKey, code) ?: return false
        write(PairingMessage(secret = Secret(secret.toByteString())))
        return true
    }

    /**
     * Returns the TV's key hash once the TV has taken the code. To be called as soon as the TV shows it, because this
     * is also what notices that the TV has stopped showing it.
     */
    fun answer(): String {
        if (read().secret_ack == null) throw IOException("the TV did not confirm")
        return tls.peerCertificate.keyHash()
    }

    private fun ask(message: PairingMessage) {
        write(message)
        read()
    }

    private fun write(message: PairingMessage) =
        tls.outputStream.writeFrame(message.copy(protocol_version = 2, status = 200).encode())

    private fun read(): PairingMessage {
        val frame = tls.inputStream.readFrame() ?: throw IOException("the TV closed the pairing")
        return PairingMessage.ADAPTER.decode(frame).also {
            if (it.status != 200) throw IOException("the TV answered ${it.status}")
        }
    }

    override fun close() = socket.close()
}
