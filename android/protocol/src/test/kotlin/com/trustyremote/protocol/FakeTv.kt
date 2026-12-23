package com.trustyremote.protocol

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/** A TV that speaks both ports with real encryption. Only this computer can reach it. */
class FakeTv(private val pingMs: Long) : AutoCloseable {

    private val identity = Identity.create()
    private val pairingServer = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val remoteServer = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val paired = CopyOnWriteArraySet<String>()
    private val open = CopyOnWriteArrayList<Socket>()

    val pairingAddress
        get() = InetSocketAddress("127.0.0.1", pairingServer.localPort)

    val remoteAddress
        get() = InetSocketAddress("127.0.0.1", remoteServer.localPort)

    val keyHash = identity.certificate.keyHash()

    val keys = CopyOnWriteArrayList<Pair<Int, Int>>()
    val pongs = CopyOnWriteArrayList<Int>()

    @Volatile var code: String? = null
    @Volatile var screenOn = true

    /** Accepts connections but never starts encryption, as a TV does after too many codes. */
    @Volatile var makesPairingWait = false

    /** Sends nothing and hears nothing, while its connections stay open. */
    @Volatile var silent = false

    init {
        accept(pairingServer) { if (makesPairingWait) Thread.sleep(60_000) else pair(it) }
        accept(remoteServer, ::remote)
    }

    fun hangUp() = open.forEach { it.close() }

    override fun close() {
        pairingServer.close()
        remoteServer.close()
        hangUp()
    }

    private fun accept(server: ServerSocket, serve: (Socket) -> Unit) =
        thread(isDaemon = true) {
            try {
                while (true) {
                    val socket = server.accept()
                    thread(isDaemon = true) {
                        try {
                            serve(socket)
                        } catch (e: IOException) {
                            Thread.sleep(200) // lets a refusal reach the phone before the connection is gone
                        } finally {
                            socket.close()
                        }
                    }
                }
            } catch (_: IOException) {}
        }

    private fun tls(socket: Socket, check: (X509Certificate) -> Unit): SSLSocket {
        val store =
            KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null)
                setKeyEntry("tv", identity.key, CharArray(0), arrayOf(identity.certificate))
            }
        val keys =
            KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, CharArray(0)) }
        val trust =
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = check(chain[0])

                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit

                override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
            }
        val context = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, arrayOf(trust), null) }
        return (context.socketFactory.createSocket(socket, null, false) as SSLSocket).apply {
            useClientMode = false
            needClientAuth = true
            startHandshake()
        }
    }

    private fun pair(socket: Socket) {
        val tls = tls(socket) {}
        val phone = tls.session.peerCertificates[0] as X509Certificate
        fun answer(message: PairingMessage) =
            tls.outputStream.writeFrame(message.copy(protocol_version = 2, status = 200).encode())
        while (true) {
            val message = PairingMessage.ADAPTER.decode(tls.inputStream.readFrame() ?: return)
            when {
                message.request != null -> answer(PairingMessage(request_ack = Empty()))
                message.options != null ->
                    answer(PairingMessage(options = PairingOptions(output = message.options.input)))
                message.configuration != null -> {
                    val shown = generateSequence {
                        "%06X".format((0..0xffffff).random())
                    }
                        .first { secret(phone, it) != null }
                    code = shown
                    answer(PairingMessage(configuration_ack = Empty()))
                }
                message.secret != null -> {
                    if (!message.secret.value_.toByteArray().contentEquals(secret(phone, code!!))) {
                        tls.outputStream.writeFrame(PairingMessage(protocol_version = 2, status = 402).encode())
                        return
                    }
                    paired += phone.keyHash()
                    answer(PairingMessage(secret_ack = message.secret))
                }
            }
        }
    }

    private fun secret(phone: X509Certificate, code: String) =
        pairingSecret(phone.publicKey as RSAPublicKey, identity.certificate.publicKey as RSAPublicKey, code)

    private fun remote(socket: Socket) {
        val tls = tls(socket) { if (it.keyHash() !in paired) throw CertificateException("unknown phone") }
        open += socket
        fun send(message: FromTv) = synchronized(tls) { if (!silent) tls.outputStream.writeFrame(message.encode()) }
        send(FromTv(configure = Configure(615, DeviceInfo(model = "Fake TV"))))
        var sequence = 0
        try {
            while (true) {
                val message = ToTv.ADAPTER.decode(tls.inputStream.readFrame() ?: return)
                if (silent) continue
                when {
                    message.configure != null -> send(FromTv(features_ready = FeaturesReady()))
                    message.set_active != null -> {
                        send(FromTv(power = Power(screenOn)))
                        thread(isDaemon = true) {
                            try {
                                while (true) {
                                    Thread.sleep(pingMs)
                                    send(FromTv(ping = PingRequest(++sequence)))
                                }
                            } catch (_: IOException) {}
                        }
                    }
                    message.ping_response != null -> pongs += message.ping_response.sequence
                    message.key != null -> {
                        keys += message.key.key_code to message.key.direction
                        if (message.key.key_code == 26) {
                            screenOn = !screenOn
                            send(FromTv(power = Power(screenOn)))
                        }
                    }
                }
            }
        } finally {
            open -= socket
        }
    }
}
