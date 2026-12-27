package app.houseremote.protocol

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

/** The TV's side of an encrypted connection. [check] throws for a phone that it does not know. */
fun serveTls(socket: Socket, identity: Identity, check: (X509Certificate) -> Unit): SSLSocket {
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
    return (context.socketFactory.createSocket(socket, null, false) as SSLSocket).apply { useClientMode = false }
}

/**
 * Hanging up at once could throw away a refusal that is still on its way, so this waits until the phone has hung up.
 */
fun Socket.closeAfterPhone() {
    runCatching {
        soTimeout = 3_000
        while (getInputStream().read() >= 0) continue
    }
    close()
}

/** A TV that speaks both ports with real encryption. Only this computer can reach it. */
class FakeTv(private val pingMs: Long, private val identity: Identity = Identity.create()) : AutoCloseable {

    private val pairingServer = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val remoteServer = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val paired = CopyOnWriteArraySet<String>()
    private val open = CopyOnWriteArrayList<Socket>()

    val pairingAddress
        get() = InetSocketAddress("127.0.0.1", pairingServer.localPort)

    val remoteAddress
        get() = InetSocketAddress("127.0.0.1", remoteServer.localPort)

    val keyHash = identity.certificate.keyHash()

    /** Every message of a phone, as it came. */
    val heard = CopyOnWriteArrayList<List<Byte>>()

    /** What it can do, as real TVs say it. */
    @Volatile var features = 639

    val isConnected
        get() = open.isNotEmpty()

    val keys = CopyOnWriteArrayList<Pair<Int, Int>>()
    val pongs = CopyOnWriteArrayList<Int>()
    val links = CopyOnWriteArrayList<OpenLink>()

    val edits = CopyOnWriteArrayList<TextEdit>()

    /** Told to a phone that turns typing on. */
    @Volatile var field = FieldReport()
    @Volatile var keyboardUp = false
    @Volatile var takesText = false

    /** What was said to it, and the messages before and after. */
    val voice = CopyOnWriteArrayList<Any>()

    /** Whether the phone that spoke last can be listened to. */
    @Volatile var listens = false
    @Volatile var refusesVoice = false
    @Volatile var refusesLinks = false

    /** Whether it closes the connection after it has refused a link, as some versions do. */
    @Volatile var hangsUp = false

    @Volatile var code: String? = null
    @Volatile var screenOn = true
    @Volatile var volume = VolumeState(control = 2, max = 15, level = 5)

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
                            socket.close()
                        } catch (_: IOException) {
                            socket.closeAfterPhone()
                        }
                    }
                }
            } catch (_: IOException) {}
        }

    private fun tls(socket: Socket, check: (X509Certificate) -> Unit) =
        serveTls(socket, identity, check).apply {
            needClientAuth = true
            startHandshake()
        }

    private fun pair(socket: Socket) {
        val tls = tls(socket) {}
        val phone = tls.session.peerCertificates[0] as X509Certificate
        fun answer(message: PairingMessage) =
            tls.outputStream.writeFrame(message.copy(protocol_version = 2, status = 200).encode())
        while (true) {
            val message = PairingMessage.ADAPTER.decode(tls.hear() ?: return)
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

    private fun SSLSocket.hear() = inputStream.readFrame()?.also { heard += it.toList() }

    private fun secret(phone: X509Certificate, code: String) =
        pairingSecret(phone.publicKey as RSAPublicKey, identity.certificate.publicKey as RSAPublicKey, code)

    private fun remote(socket: Socket) {
        val tls = tls(socket) { if (it.keyHash() !in paired) throw CertificateException("unknown phone") }
        open += socket
        fun send(message: FromTv) = synchronized(tls) { if (!silent) tls.outputStream.writeFrame(message.encode()) }
        send(FromTv(configure = Configure(features, DeviceInfo(model = "Fake TV"))))
        var sequence = 0
        var reportsVolume = false
        var active = 0
        try {
            while (true) {
                val message = ToTv.ADAPTER.decode(tls.hear() ?: return)
                if (silent) continue
                when {
                    message.configure != null -> send(FromTv(features_ready = FeaturesReady()))
                    message.set_active != null -> {
                        val isFirst = active == 0
                        if (!isFirst && message.set_active.features and active.inv() and 32 != 0)
                            send(FromTv(power = Power(screenOn)))
                        active = message.set_active.features
                        listens = active and 24 == 24
                        val takesText = active and 4 != 0
                        if (takesText && !this.takesText) {
                            send(FromTv(text_field = field))
                            if (keyboardUp) send(FromTv(keyboard = KeyboardReport(true)))
                        }
                        this.takesText = takesText
                        if (isFirst) {
                            reportsVolume = active and 64 != 0
                            if (reportsVolume) send(FromTv(volume = volume))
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
                    }
                    message.voice_begin != null -> {
                        voice += message.voice_begin
                        if (refusesVoice) send(FromTv(error = TvError(8)))
                    }
                    message.voice_sound.size > 0 -> voice += message.voice_sound
                    message.voice_end != null -> {
                        voice += message.voice_end
                        send(FromTv(voice_end = message.voice_end))
                    }
                    message.text_edit != null -> edits += message.text_edit
                    message.open_link != null -> {
                        links += message.open_link
                        if (refusesLinks) {
                            send(FromTv(error = TvError(7, message)))
                            if (hangsUp) return
                        }
                    }
                    message.ping_response != null -> pongs += message.ping_response.sequence
                    message.key != null && active and 2 != 0 -> {
                        keys += message.key.key_code to message.key.direction
                        if (message.key.key_code == 25 && reportsVolume) {
                            volume = volume.copy(level = volume.level - 1)
                            send(FromTv(volume = volume))
                        }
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
