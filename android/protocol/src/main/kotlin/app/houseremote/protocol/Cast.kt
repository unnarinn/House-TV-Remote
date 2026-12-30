package app.houseremote.protocol

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.ssl.SSLSocket
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okio.Buffer
import okio.BufferedSource
import okio.buffer
import okio.source

const val CAST_PORT = 8009

private const val PHONE = "sender-0"
private const val TV = "receiver-0"

private const val CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
private const val HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
private const val RECEIVER = "urn:x-cast:com.google.cast.receiver"
private const val MEDIA = "urn:x-cast:com.google.cast.media"

/** The app on the TV is not told that this phone comes and goes, and cannot take it for one that casts. */
private const val UNSEEN = 2

/** What a TV calls every app that does not know Cast itself. */
private const val NATIVE = "AndroidNativeApp"

/** The bit for jumping in what can be done with a video. */
private const val JUMP = 2L

private const val PING_MS = 5_000L

/**
 * A video on a TV: the address of its [app] there, and the [session] it plays in. [title] is empty when the TV does not
 * say it, and [length] is 0 for a video without an end, such as a live channel.
 */
data class Video(val app: String, val session: Int, val title: String, val length: Long)

/**
 * What a TV plays. At the time [since] the [video] was at [position], and goes on from there at [speed]. All times are
 * in milliseconds.
 */
data class Playing(
    val video: Video,
    val position: Long,
    val since: Long,
    val speed: Double,
    val isPaused: Boolean,
    val canJump: Boolean,
) {
    fun positionAt(now: Long) = (position + ((now - since) * speed).toLong()).coerceIn(0, video.length)
}

/**
 * One connection to the Google Cast service of a TV, which tells what is playing also when nothing is cast to it. All
 * calls block; closing [socket] stops them. It never says goodbye, because some devices stop what they play for that. A
 * TV says nothing by itself while nothing changes, so it gets a ping every [pingMs].
 */
class Cast(private val socket: Socket, private val pingMs: Long = PING_MS, private val now: () -> Long) :
    AutoCloseable {

    private lateinit var tls: SSLSocket
    private lateinit var source: BufferedSource
    private var request = 0

    /** The number of the last jump, which 0 never is, and where the video was before it, in seconds. */
    private var jumpNumber = -1
    private var beforeJump = 0.0

    /** The app that plays something, and whether the TV reads that from Android because the app does not know Cast. */
    private var app: String? = null
    private var isNative = false

    /** The last status of its video. The TV describes the video only when that has changed. */
    private var lastStatus: MediaStatus? = null

    /** When the last message came. */
    @Volatile
    var heard = now()
        private set

    /**
     * The TV makes a new key for this every day or two, so there is none to know it by. That is fine because only what
     * is on its screen goes over this connection.
     */
    fun open(address: InetSocketAddress) {
        tls = openTls(socket, address, identity = null, tvKey = null)
        source = tls.source().buffer()
        send(TV, CONNECTION, Request("CONNECT"))
        ask(TV, RECEIVER, "GET_STATUS")
    }

    /** Tells [onPlaying] at the start and with every change, until the connection breaks. Null is nothing. */
    fun follow(onPlaying: (Playing?) -> Unit): Nothing {
        val started = now()
        var pingAt = started + pingMs
        while (true) {
            if (now() >= pingAt) {
                send(TV, HEARTBEAT, Request("PING"))
                pingAt = now() + pingMs
            }
            val message = read((pingAt - now()).coerceAtLeast(1))
            if (message != null) {
                heard = now()
                take(message, onPlaying)
            } else if (now() - maxOf(heard, started) >= 2 * pingMs) {
                throw IOException("no answer to a ping")
            }
        }
    }

    /** Goes to this [position] in the [video], which stays paused if it is. The TV refuses it for one that is gone. */
    @Synchronized
    fun jump(video: Video, position: Long) {
        val seconds = position / 1000.0
        jumpNumber = request + 1
        lastStatus = lastStatus?.also { beforeJump = it.seconds }?.copy(seconds = seconds)
        ask(video.app, MEDIA, "SEEK", video.session, seconds)
    }

    override fun close() = socket.close()

    /** A jump comes from another thread, and changes [lastStatus] too. */
    @Synchronized
    private fun take(message: CastMessage, onPlaying: (Playing?) -> Unit) {
        when (message.namespace) {
            HEARTBEAT -> if (message.read<Request>()?.type == "PING") send(message.from, HEARTBEAT, Request("PONG"))
            RECEIVER -> {
                val status = message.read<ReceiverMessage>()?.status ?: return
                val next = status.apps.find { app -> app.namespaces.any { it.name == MEDIA } }
                // Another app may take a while to say what it plays, and what the one before it played is over.
                if (next == null || (app != null && next.address != app)) onPlaying(null)
                if (next?.address == app) return
                app = next?.address
                isNative = next?.id == NATIVE
                lastStatus = null
                app?.let {
                    send(it, CONNECTION, Request("CONNECT", connection = UNSEEN))
                    ask(it, MEDIA, "GET_STATUS")
                }
            }
            MEDIA -> {
                if (message.from != app) return // it was closed meanwhile
                val answer = message.read<MediaMessage>() ?: return
                // A jump that was refused leaves the video where it was.
                if (answer.type != "MEDIA_STATUS" && answer.number == jumpNumber) {
                    lastStatus = lastStatus?.copy(seconds = beforeJump)
                    ask(message.from, MEDIA, "GET_STATUS")
                }
                val status = answer.takeIf { it.type == "MEDIA_STATUS" }?.status ?: return
                val new = status.firstOrNull()
                val before = lastStatus
                lastStatus = if (new != null && new.session == before?.session) new.after(before, isNative) else new
                onPlaying(lastStatus?.toPlaying(message.from, now()))
            }
            CONNECTION ->
                if (message.from == TV && message.read<Request>()?.type == "CLOSE")
                    throw IOException("closed by the TV")
        }
    }

    /** Null when no whole message has come within [waitMs]. What has come of one is kept. */
    private fun read(waitMs: Long): CastMessage? {
        tls.soTimeout = waitMs.toInt()
        return try {
            source.require(Int.SIZE_BYTES.toLong())
            val length = source.peek().readInt()
            if (length !in 0..MAX_MESSAGE) throw IOException("message of $length bytes")
            source.require(Int.SIZE_BYTES + length.toLong())
            source.skip(Int.SIZE_BYTES.toLong())
            CastMessage.ADAPTER.decode(source.readByteString(length.toLong()))
        } catch (_: SocketTimeoutException) {
            null
        }
    }

    private fun ask(to: String, namespace: String, type: String, session: Int? = null, seconds: Double? = null) =
        send(to, namespace, Request(type, ++request, session, seconds))

    /** Also called while another thread reads. */
    @Synchronized
    private fun send(to: String, namespace: String, what: Request) {
        val message = CastMessage(0, PHONE, to, namespace, 0, json.encodeToString(what)).encode()
        tls.outputStream.write(Buffer().writeInt(message.size).write(message).readByteArray())
    }
}

private val json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

/** Null when an app says something else than it should, which must not end the connection. */
private inline fun <reified T> CastMessage.read(): T? =
    try {
        json.decodeFromString<T>(text)
    } catch (_: SerializationException) {
        null
    }

/** Whatever is asked, and the few messages that are only a [type]. */
@Serializable
private data class Request(
    val type: String = "",
    @SerialName("requestId") val number: Int? = null,
    @SerialName("mediaSessionId") val session: Int? = null,
    @SerialName("currentTime") val seconds: Double? = null,
    @SerialName("connType") val connection: Int? = null,
)

@Serializable private data class ReceiverMessage(val status: ReceiverStatus? = null)

@Serializable private data class ReceiverStatus(@SerialName("applications") val apps: List<CastApp> = emptyList())

@Serializable
private data class CastApp(
    @SerialName("appId") val id: String? = null,
    @SerialName("transportId") val address: String? = null,
    val namespaces: List<Namespace> = emptyList(),
)

@Serializable private data class Namespace(val name: String = "")

@Serializable
private data class MediaMessage(
    val type: String = "",
    @SerialName("requestId") val number: Int = 0,
    val status: List<MediaStatus>? = null,
)

@Serializable
private data class MediaStatus(
    @SerialName("mediaSessionId") val session: Int = 0,
    @SerialName("playerState") val state: String = "",
    val playbackRate: Double = 1.0,
    @SerialName("currentTime") val seconds: Double = 0.0,
    @SerialName("supportedMediaCommands") val commands: Long = 0,
    val media: Media? = null,
) {
    private val isPaused
        get() = state == "PAUSED"

    /**
     * With what the TV leaves out, or has wrong, taken from what it said [before] in the same session. For a
     * [native][isNative] app that keeps its speed during a pause, the TV counts on then, and hears of no jump. The next
     * video in the session begins at a position of its own, also when it is paused.
     */
    fun after(before: MediaStatus, isNative: Boolean): MediaStatus {
        val isSameVideo = media == null || media == before.media
        val isWrong = isNative && playbackRate != 0.0 && isPaused && before.isPaused && isSameVideo
        return copy(media = media ?: before.media, seconds = if (isWrong) before.seconds else seconds)
    }

    /** Null while there is only a player with nothing in it. While it loads, the video stands still. */
    fun toPlaying(app: String, now: Long): Playing? {
        if (state == "IDLE" || state.isEmpty()) return null
        val length = media?.takeIf { it.streamType != "LIVE" }?.duration ?: 0.0
        return Playing(
            Video(app, session, media?.metadata?.title.orEmpty(), (length * 1000).toLong().coerceAtLeast(0)),
            position = (seconds * 1000).toLong(),
            since = now,
            speed = if (state == "PLAYING") playbackRate else 0.0,
            isPaused = isPaused,
            canJump = commands and JUMP != 0L,
        )
    }
}

@Serializable
private data class Media(val streamType: String = "", val duration: Double? = null, val metadata: Metadata? = null)

@Serializable private data class Metadata(val title: String? = null)
