package com.trustyremote.protocol

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

const val REMOTE_PORT = 6466

private const val PING = 1
private const val KEYS = 2
private const val POWER = 32

/** The TV ignores keys sent in the first milliseconds after it says it is ready. */
private const val SETTLE_MS = 100L

enum class Press(internal val wire: Int) {
    Down(1),
    Up(2),
    Tap(3),
}

/** What an open link reports. Called from the link's own threads. */
interface LinkListener {
    /** The TV sent something. [screenOn] is set when it was the power state. */
    fun heard(screenOn: Boolean?)

    fun closed()
}

/** One open connection to a TV that is ready for keys. */
interface Link {
    val screenOn: Boolean

    /** Starts reporting. Until then nothing that arrives is lost. */
    fun listen(listener: LinkListener)

    fun send(keyCode: Int, press: Press)

    fun close()
}

/** A [Link] over the network. */
class TlsLink private constructor(private val tls: SSLSocket, override val screenOn: Boolean) : Link {

    private val outgoing = LinkedBlockingQueue<ToTv>()

    @Volatile private var closed = false

    override fun listen(listener: LinkListener) {
        thread(name = "tv-write", isDaemon = true) {
            try {
                while (true) {
                    val message = outgoing.take()
                    if (closed) break
                    tls.outputStream.writeFrame(message.encode())
                }
            } catch (_: IOException) {
                close()
            }
        }
        thread(name = "tv-read", isDaemon = true) {
            try {
                while (true) {
                    val message = tls.inputStream.readMessage()
                    message.ping?.let { outgoing += ToTv(ping_response = PingResponse(it.sequence)) }
                    listener.heard(message.power?.screen_on)
                }
            } catch (_: IOException) {
                close()
            }
            listener.closed()
        }
    }

    override fun send(keyCode: Int, press: Press) {
        outgoing += ToTv(key = KeyInject(keyCode, press.wire))
    }

    /** Saying goodbye to a dead connection can block, so it happens on its own thread. */
    override fun close() {
        if (closed) return
        closed = true
        outgoing += ToTv() // wakes the writer, which then stops
        thread(name = "tv-close", isDaemon = true) { runCatching { tls.close() } }
    }

    companion object {
        /** Cancelling closes the socket, because that is the only thing that stops a blocked read. */
        suspend fun open(
            socket: Socket,
            address: InetSocketAddress,
            identity: Identity,
            tvKey: String,
            app: DeviceInfo,
        ): Link = suspendCancellableCoroutine { waiter ->
            waiter.invokeOnCancellation { runCatching { socket.close() } }
            thread(name = "tv-open", isDaemon = true) {
                try {
                    waiter.resume(openBlocking(socket, address, identity, tvKey, app)) { _, link, _ -> link.close() }
                } catch (e: Exception) {
                    waiter.resumeWithException(e)
                }
            }
        }

        private fun openBlocking(
            socket: Socket,
            address: InetSocketAddress,
            identity: Identity,
            tvKey: String,
            app: DeviceInfo,
        ): TlsLink =
            try {
                val tls = openTls(socket, address, identity, tvKey)
                var features = 0
                var screenOn: Boolean? = null
                while (screenOn == null) {
                    val message = tls.inputStream.readMessage()
                    val answer =
                        when {
                            message.configure != null -> {
                                features = message.configure.features and (PING or KEYS or POWER)
                                ToTv(configure = Configure(features, app))
                            }
                            message.features_ready != null -> ToTv(set_active = SetActive(features))
                            message.ping != null -> ToTv(ping_response = PingResponse(message.ping.sequence))
                            else -> null
                        }
                    answer?.let { tls.outputStream.writeFrame(it.encode()) }
                    screenOn = message.power?.screen_on
                }
                Thread.sleep(SETTLE_MS)
                tls.soTimeout = 0
                TlsLink(tls, screenOn)
            } catch (e: Exception) {
                socket.close()
                throw if (e.isRejectedCertificate()) NotPairedException(e) else e
            }

        private fun java.io.InputStream.readMessage(): FromTv =
            FromTv.ADAPTER.decode(readFrame() ?: throw IOException("the TV closed the connection"))
    }
}
