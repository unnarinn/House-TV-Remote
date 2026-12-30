package app.houseremote.protocol

import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.UUID
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

private const val YEAR_MS = 365L * 24 * 60 * 60 * 1000

/** Far above the 39 ms of the slowest connection measured to a real TV. */
internal const val CONNECT_MS = 1_000

/** This installation's key and certificate. A TV remembers the certificate when it is paired. */
class Identity(val key: PrivateKey, val certificate: X509Certificate) {

    val keyBytes: ByteArray
        get() = key.encoded

    val certificateBytes: ByteArray
        get() = certificate.encoded

    companion object {
        /** The name is random because a TV deletes any earlier certificate that has the same one. */
        fun create(subject: String = "CN=houseremote/${UUID.randomUUID()}"): Identity {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val name = X500Name(subject)
            val now = System.currentTimeMillis()
            val builder =
                JcaX509v3CertificateBuilder(
                        name,
                        BigInteger(64, java.security.SecureRandom()).add(BigInteger.ONE),
                        Date(now - YEAR_MS),
                        Date(now + 30 * YEAR_MS),
                        name,
                        pair.public,
                    )
                    .addExtension(Extension.basicConstraints, true, BasicConstraints(true))
            val holder = builder.build(JcaContentSignerBuilder("SHA256withRSA").build(pair.private))
            return Identity(pair.private, parseCertificate(holder.encoded))
        }

        fun load(keyBytes: ByteArray, certificateBytes: ByteArray) =
            Identity(
                KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(keyBytes)),
                parseCertificate(certificateBytes),
            )

        /** Android gives null for a PKCS#7 file that has no certificate in it. */
        private fun parseCertificate(bytes: ByteArray) =
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(bytes)) as? X509Certificate
                ?: throw CertificateException("no certificate")
    }
}

/** SHA-256 of the certificate's public key, in hex. It is how a TV is recognised, whatever its address. */
fun X509Certificate.keyHash(): String =
    MessageDigest.getInstance("SHA-256").digest(publicKey.encoded).joinToString("") { "%02x".format(it) }

/** What the other side showed in the handshake. */
internal val SSLSocket.peerCertificate
    get() = session.peerCertificates[0] as X509Certificate

/** The machine that answered is not the TV that was paired. */
class WrongTvException : CertificateException("another key than the paired one")

/** The TV does not know this phone's certificate. */
class NotPairedException(cause: Throwable) : Exception("the TV does not know this phone", cause)

/**
 * Trusts exactly one key: the one saved at pairing. TVs sign their own certificates, so no authority can vouch for
 * them. While pairing there is no saved key yet. A TV then proves itself with the code on its screen. NVIDIA's service
 * cannot, so there the first key that answers is trusted. Google Cast has a new key every day or two, so any will do.
 */
private class OneKeyTrust(private val expected: String?) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        if (expected != null && chain[0].keyHash() != expected) throw WrongTvException()
    }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException()

    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
}

/**
 * Connects [socket] and does the handshake. Closing [socket] from another thread ends both at once. Without an
 * [identity] the phone does not say who it is.
 */
internal fun openTls(socket: Socket, address: InetSocketAddress, identity: Identity?, tvKey: String?): SSLSocket {
    socket.tcpNoDelay = true
    socket.connect(address, CONNECT_MS)
    val store =
        KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            if (identity != null) setKeyEntry("me", identity.key, CharArray(0), arrayOf(identity.certificate))
        }
    val keys =
        KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, CharArray(0)) }
    val context =
        SSLContext.getInstance("TLS").apply {
            init(keys.keyManagers, arrayOf(OneKeyTrust(tvKey)), null)
        }
    val tls = context.socketFactory.createSocket(socket, address.address.hostAddress, address.port, true) as SSLSocket
    tls.soTimeout = 4_000
    tls.startHandshake()
    return tls
}

/**
 * The error and what it was caused by. Android wraps an error of the handshake, some versions more often than others.
 */
internal fun Throwable.causes() = generateSequence(this) { it.cause }

/** True only when the TV itself turned the certificate down. A timeout, a reset or a close never means "not paired". */
internal fun Throwable.isRejectedCertificate() =
    causes().any { error ->
        val words = error.message.orEmpty().lowercase()
        error is SSLException && "alert" in words && "certificate" in words
    }
