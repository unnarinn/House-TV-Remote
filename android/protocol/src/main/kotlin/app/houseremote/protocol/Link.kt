package app.houseremote.protocol

import app.houseremote.tvapps.ListedApp
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okio.ByteString.Companion.toByteString

const val REMOTE_PORT = 6466

private const val PING = 1
private const val KEYS = 2
private const val TYPING = 4
private const val VOICE = 8
private const val PUSH_TO_TALK = 16
private const val LISTENING = VOICE or PUSH_TO_TALK
private const val POWER = 32
private const val VOLUME = 64
private const val LINKS = 512

/** The TV's own word for "I know how loud I am". */
private const val KNOWN = 2

/** The TV could not start listening. */
private const val VOICE_REFUSED = 8

/** Samples in a second of what is said to the TV. They are 16 bits each, low byte first, in one channel. */
const val VOICE_RATE = 16_000
private const val ONE_CHANNEL = 16
private const val SIXTEEN_BITS = 2

/** The TV ignores keys sent in the first milliseconds after it says it is ready. */
private const val SETTLE_MS = 100L

enum class Press(internal val wire: Int) {
    Down(1),
    Up(2),
    Tap(3),
}

/** How loud a TV is. [max] is 0 when the TV does not know, as when a soundbar plays the sound. */
data class Volume(val level: Int, val max: Int, val muted: Boolean)

/** What an open link reports. Called from the link's own threads. */
interface LinkListener {
    /**
     * The TV sent something. This is said first for every message, before what else is in it, and [TvConnection] counts
     * on that. [screenOn] is set when it was the power state, [volume] when it was the volume.
     */
    fun heard(screenOn: Boolean?, volume: Volume?)

    /** The TV stopped listening to [session], or to the newest one when it is null. */
    fun voiceEnded(session: Int?)

    /** The TV is in another text field, or in none. Said only while typing is on. */
    fun fieldOpened(field: TvField?)

    /** The app with this package name is on the TV's screen. Said only while typing is on. */
    fun appShown(app: String)

    /** The TV's own keyboard came up or went away. When it is up as typing is turned on, that is said too. */
    fun keyboardMoved(isUp: Boolean)

    /** What is in the open field now. [byPhone] when this phone wrote it. */
    fun textChanged(counter: Int, text: String, byPhone: Boolean)

    /** No app on the TV took [link]. Many TVs close the connection right after saying so. */
    fun refused(link: OpenLink)

    fun closed()
}

/** One open connection to a TV that is ready for keys. */
interface Link {
    /** Such as "SHIELD Android TV". */
    val model: String

    val screenOn: Boolean

    /** Null until the TV has said something about it. */
    val volume: Volume?

    /** Whether the TV can listen to this phone. One that cannot may close the connection when it is asked to. */
    val canListen: Boolean

    /** Starts reporting. Until then nothing that arrives is lost. */
    fun listen(listener: LinkListener)

    /** A key that the TV is known to ignore goes as the link that does the same. */
    fun send(keyCode: Int, press: Press)

    /** The TV starts to listen. [session] is below zero and new each time. */
    fun startVoice(session: Int)

    fun sendVoice(samples: ByteArray)

    /** [session] is null when the TV has already ended it. */
    fun stopVoice(session: Int?)

    /** While it is on, the TV tells about its text fields and takes text. */
    fun setTyping(on: Boolean)

    /** [counter] is the newest one that the TV said for this field. */
    fun write(field: Int, counter: Int, change: Change)

    /** Does what Enter does in this field. */
    fun enter(field: Int, counter: Int, action: Int)

    /** Nothing comes back when an app takes it. When none does, the TV [refuses][LinkListener.refused] it. */
    fun open(link: OpenLink)

    /** The apps on this TV, after the link of [asked] was opened there. See [ListApps.pickUp]. */
    suspend fun pickUp(asked: ListApps): List<ListedApp>?

    /** Makes the TV say whether it is on, which also shows that everything sent before this has arrived. */
    fun askWhetherOn()

    fun close()
}

/** A [Link] over the network. */
class TlsLink
private constructor(
    private val tls: SSLSocket,
    private val features: Int,
    override val model: String,
    override val screenOn: Boolean,
    override val volume: Volume?,
    private val inputLinks: Map<Int, String>,
    private val address: InetAddress,
    private val newSocket: () -> Socket,
) : Link {

    override val canListen = features and LISTENING == LISTENING

    private val outgoing = LinkedBlockingQueue<ToTv>()
    private var active = features.untilUsed()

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
                    listener.heard(message.power?.screen_on, message.volume?.read())
                    message.voice_end?.let { listener.voiceEnded(it.session_id) }
                    message.error?.let { error ->
                        if (error.code == VOICE_REFUSED) listener.voiceEnded(null)
                        error.refused?.open_link?.let(listener::refused)
                    }
                    message.text_field?.let { report ->
                        report.editor?.app?.ifEmpty { null }?.let(listener::appShown)
                        listener.fieldOpened(report.read())
                    }
                    message.keyboard?.let { listener.keyboardMoved(it.is_up) }
                    message.text?.let {
                        listener.textChanged(it.text?.counter ?: 0, it.text?.text.orEmpty(), it.by_phone)
                    }
                }
            } catch (_: IOException) {
                close()
            }
            listener.closed()
        }
    }

    override fun send(keyCode: Int, press: Press) {
        val link = inputLinks[keyCode]
        if (link == null) outgoing += ToTv(key = KeyInject(keyCode, press.wire))
        else if (press != Press.Up) open(OpenLink(link))
    }

    override fun startVoice(session: Int) {
        activate(LISTENING, on = true)
        outgoing += ToTv(voice_begin = VoiceBegin(session, VOICE_RATE, ONE_CHANNEL, SIXTEEN_BITS))
    }

    override fun sendVoice(samples: ByteArray) {
        outgoing += ToTv(voice_sound = samples.toByteString())
    }

    override fun stopVoice(session: Int?) {
        if (session != null) outgoing += ToTv(voice_end = VoiceEnd(session))
        activate(LISTENING, on = false)
    }

    override fun setTyping(on: Boolean) = activate(TYPING, on)

    /** A TV says it each time that this is turned on. A ping from a phone makes it hang up. */
    override fun askWhetherOn() {
        activate(POWER, on = false)
        activate(POWER, on = true)
    }

    private fun activate(parts: Int, on: Boolean) {
        active = if (on) active or (features and parts) else active and parts.inv()
        outgoing += ToTv(set_active = SetActive(active))
    }

    override fun write(field: Int, counter: Int, change: Change) = edit(field, counter, Edit(change = change))

    override fun enter(field: Int, counter: Int, action: Int) = edit(field, counter, Edit(action = FieldAction(action)))

    private fun edit(field: Int, counter: Int, edit: Edit) {
        outgoing += ToTv(text_edit = TextEdit(field, counter, listOf(edit)))
    }

    override fun open(link: OpenLink) {
        outgoing += ToTv(open_link = link)
    }

    override suspend fun pickUp(asked: ListApps) = asked.pickUp(address, newSocket)

    /** Saying goodbye to a dead connection can block, so it happens on its own thread. */
    override fun close() {
        if (closed) return
        closed = true
        outgoing += ToTv() // wakes the writer, which then stops
        thread(name = "tv-close", isDaemon = true) { runCatching { tls.close() } }
    }

    companion object {
        /**
         * Everything goes over sockets from [newSocket]. Cancelling closes the socket, because that is the only thing
         * that stops a blocked read. Fails with [NotPairedException] or [WrongTvException] when that is what the TV's
         * answer means.
         */
        suspend fun open(
            newSocket: () -> Socket,
            address: InetSocketAddress,
            identity: Identity,
            tvKey: String,
            app: DeviceInfo,
        ): Link {
            val socket = newSocket()
            return suspendCancellableCoroutine { waiter ->
                waiter.invokeOnCancellation { runCatching { socket.close() } }
                thread(name = "tv-open", isDaemon = true) {
                    try {
                        val link = openBlocking(socket, newSocket, address, identity, tvKey, app)
                        waiter.resume(link) { _, _, _ -> link.close() }
                    } catch (e: Exception) {
                        waiter.resumeWithException(e)
                    }
                }
            }
        }

        private fun openBlocking(
            socket: Socket,
            newSocket: () -> Socket,
            address: InetSocketAddress,
            identity: Identity,
            tvKey: String,
            app: DeviceInfo,
        ): TlsLink =
            try {
                val tls = openTls(socket, address, identity, tvKey)
                var features = 0
                var model = ""
                var screenOn: Boolean? = null
                var volume: Volume? = null
                while (screenOn == null) {
                    val message = tls.inputStream.readMessage()
                    val answer =
                        when {
                            message.configure != null -> {
                                features = message.configure.features and WANTED
                                model = message.configure.device?.model.orEmpty()
                                ToTv(configure = Configure(features, app))
                            }
                            message.features_ready != null -> ToTv(set_active = SetActive(features.untilUsed()))
                            message.ping != null -> ToTv(ping_response = PingResponse(message.ping.sequence))
                            else -> null
                        }
                    answer?.let { tls.outputStream.writeFrame(it.encode()) }
                    screenOn = message.power?.screen_on
                    message.volume?.let { volume = it.read() }
                }
                Thread.sleep(SETTLE_MS)
                tls.soTimeout = 0
                val inputLinks = tls.peerCertificate.inputLinks()
                TlsLink(tls, features, model, screenOn, volume, inputLinks, address.address, newSocket)
            } catch (e: Exception) {
                socket.close()
                throw when {
                    e.isRejectedCertificate() -> NotPairedException(e)
                    e.causes().any { it is WrongTvException } -> WrongTvException()
                    else -> e
                }
            }

        private const val WANTED = PING or KEYS or TYPING or LISTENING or POWER or VOLUME or LINKS

        /**
         * Voice and typing have to be announced at the start, but are active only while they are used. Otherwise the TV
         * would take this phone for its microphone when the button on its own remote is pressed, and some TVs would
         * keep their own keyboard away.
         */
        private fun Int.untilUsed() = this and (TYPING or LISTENING).inv()

        private fun VolumeState.read() = if (control == KNOWN) Volume(level, max, muted) else Volume(0, 0, muted)

        private fun java.io.InputStream.readMessage(): FromTv =
            FromTv.ADAPTER.decode(readFrame() ?: throw IOException("the TV closed the connection"))
    }
}
