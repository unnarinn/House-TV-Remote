package app.houseremote.protocol

import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** As much faster than the app as [WORKED_MS] is. */
private const val PING_MS = 100L
private const val WORKED_MS = 100L

/** Only how long a failure takes. The first connection can take seconds while the PC builds the app too. */
private const val PATIENCE_MS = 20_000L

/** The Google Cast service of a TV with one app on its screen, or none. */
private class FakeCast : AutoCloseable {

    private val identity = Identity.create()
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val phones = CopyOnWriteArrayList<Socket>()

    val address
        get() = InetSocketAddress("127.0.0.1", server.localPort)

    /** Whom each message was for, and what it said. */
    val heard = CopyOnWriteArrayList<Pair<String, String>>()

    /** The address of the app, and what it says when it is asked for its videos. */
    @Volatile var app: String? = null
    @Volatile var kind = "AndroidNativeApp"
    @Volatile var videos = "[]"

    /** How many connections it has got. */
    @Volatile var calls = 0

    /** Sends nothing, while its connections stay open. */
    @Volatile var silent = false

    /** Sends every message in two parts, with time for a ping between them. */
    @Volatile var stutters = false

    init {
        thread(isDaemon = true) {
            try {
                while (true) {
                    val socket = server.accept()
                    phones += socket
                    calls++
                    thread(isDaemon = true) {
                        try {
                            serve(socket)
                        } catch (_: IOException) {}
                    }
                }
            } catch (_: IOException) {}
        }
    }

    override fun close() {
        server.close()
        hangUp()
    }

    fun hangUp() {
        phones.forEach { it.close() }
        phones.clear()
    }

    fun show(app: String?, videos: String = "[]") {
        this.app = app
        this.videos = videos
        tellApps()
    }

    fun tellApps() {
        val apps = app?.let { """[{"appId":"$kind","transportId":"$it","namespaces":[{"name":"$MEDIA"}]}]""" }
        // One without videos of its own is the TV's screen saver.
        val status =
            """{"applications":${apps ?: """[{"transportId":"saver","namespaces":[]}]"""},"volume":{"level":0.2}}"""
        say("receiver-0", "receiver", """{"type":"RECEIVER_STATUS","requestId":0,"status":$status}""")
    }

    fun tellVideos(from: String, videos: String) =
        say(from, "media", """{"type":"MEDIA_STATUS","requestId":0,"status":$videos}""")

    @Volatile private var out: OutputStream? = null

    @Synchronized
    fun say(from: String, namespace: String, text: String) {
        if (silent) return
        val kind = if (namespace == "heartbeat") "tp.heartbeat" else namespace
        val message = CastMessage(0, from, "*", "urn:x-cast:com.google.cast.$kind", 0, text).encode()
        val framed = ByteBuffer.allocate(4 + message.size).putInt(message.size).put(message).array()
        val first = if (stutters) 3 else framed.size
        out?.write(framed, 0, first)
        if (stutters) Thread.sleep(PING_MS * 3 / 2)
        out?.write(framed, first, framed.size - first)
    }

    private fun serve(socket: Socket) {
        val tls = serveTls(socket, identity) {}
        val input = DataInputStream(tls.inputStream)
        out = tls.outputStream
        while (true) {
            val message = CastMessage.ADAPTER.decode(ByteArray(input.readInt()).also(input::readFully))
            heard += message.to to message.text
            when {
                "PING" in message.text -> say("receiver-0", "heartbeat", """{"type":"PONG"}""")
                "GET_STATUS" !in message.text -> {}
                message.to == "receiver-0" -> tellApps()
                else -> tellVideos(message.to, videos)
            }
        }
    }

    private companion object {
        const val MEDIA = "urn:x-cast:com.google.cast.media"
    }
}

class NowPlayingTest {

    private val tv = FakeCast()

    /** Time only passes here when a test says so. */
    @Volatile private var clock: () -> Long = { 1_000 }
    private val realClock = { System.nanoTime() / 1_000_000 }

    /** The TV has not named it yet. */
    private val onScreen = MutableStateFlow<String?>(null)

    private val nowPlaying =
        NowPlaying({ Cast(Socket(), PING_MS) { clock() } }, { tv.address }, onScreen, { clock() }, workedMs = WORKED_MS)

    @After fun stop() = tv.close()

    /** As YouTube on a Google TV says it. */
    private fun video(
        id: Int = 1,
        state: String = "PLAYING",
        media: String = """{"streamType":"BUFFERED","metadata":{"title":"A video"},"duration":750.541}""",
        seconds: String = "74.548",
        rate: Int = 1,
    ) =
        """[{"mediaSessionId":$id,"playerState":"$state","playbackRate":$rate,"currentTime":$seconds,""" +
            """"supportedMediaCommands":207,"activeTrackIds":[],"media":$media}]"""

    private val video = Video("app-1", 1, "A video", 750_541)
    private val playing = Playing(video, 74_548, since = 1_000, 1.0, isPaused = false, canJump = true)

    private fun following(test: suspend CoroutineScope.() -> Unit) = runBlocking {
        val following = launch(Dispatchers.IO) { nowPlaying.follow() }
        try {
            test()
        } finally {
            following.cancelAndJoin()
        }
    }

    private suspend fun shows(what: Playing?) =
        try {
            withTimeout(PATIENCE_MS) { nowPlaying.playing.first { it == what } }
        } catch (_: TimeoutCancellationException) {
            assertEquals(what, nowPlaying.playing.value)
        }

    /** What is shown once the app has taken what the TV [says]. */
    private suspend fun after(says: () -> Unit): Playing? {
        val answers = tv.heard.count { "PONG" in it.second }
        says()
        tv.say("receiver-0", "heartbeat", """{"type":"PING"}""")
        until { tv.heard.count { "PONG" in it.second } > answers }
        return nowPlaying.playing.value
    }

    private suspend fun until(what: () -> Boolean) = withTimeout(PATIENCE_MS) { while (!what()) delay(5) }

    @Test
    fun `a video is told from its start to the end of the app`() = following {
        tv.show("app-1", video())
        shows(playing)
        // The TV leaves out what has not changed.
        tv.tellVideos(
            "app-1",
            """[{"mediaSessionId":1,"playerState":"PAUSED","currentTime":80,"supportedMediaCommands":1}]""",
        )
        shows(playing.copy(position = 80_000, speed = 0.0, isPaused = true, canJump = false))
        tv.tellVideos("app-1", video(state = "BUFFERING"))
        shows(playing.copy(speed = 0.0))
        tv.tellVideos("app-1", video(id = 2, media = """{"streamType":"LIVE","duration":-1}""", seconds = "3"))
        shows(playing.copy(Video("app-1", 2, title = "", length = 0), position = 3_000))
        tv.tellVideos("app-1", video(state = "IDLE"))
        shows(null)
        tv.tellVideos("app-1", video())
        shows(playing)
        tv.show(null)
        shows(null)
    }

    @Test
    fun `what an app says that is closed or makes no sense changes nothing`() = following {
        tv.show("app-1", video())
        shows(playing)
        tv.show("app-2", video(seconds = "5"))
        shows(playing.copy(video.copy("app-2"), position = 5_000))
        tv.tellVideos("app-1", video())
        tv.tellVideos("app-2", """"nothing"""")
        tv.say("app-2", "media", "{")
        tv.tellVideos("app-2", video(seconds = "6"))
        withTimeout(PATIENCE_MS) {
            assertEquals(6_000L, nowPlaying.playing.first { it?.position != 5_000L }?.position)
        }
    }

    @Test
    fun `what one app played is over when another one comes, also before that says anything`() = following {
        tv.show("app-1", video())
        shows(playing)
        tv.show("app-2")
        shows(null)
    }

    @Test
    fun `a video that was left for another app is gone, and comes back with its app`() = following {
        val left = playing.copy(position = 80_000, speed = 0.0, isPaused = true)
        onScreen.value = "stremio"
        tv.show("app-1", video())
        shows(playing)
        onScreen.value = "home"
        shows(null)
        // It may play on there, and go to the next one by itself.
        val next = """{"streamType":"BUFFERED","metadata":{"title":"The next one"},"duration":100}"""
        assertNull(after { tv.tellVideos("app-1", video(media = next)) })
        assertNull(after { tv.tellVideos("app-1", video(state = "PAUSED", seconds = "80")) })
        onScreen.value = "ruv" // which tells nothing of its own
        assertNull(after {})
        onScreen.value = null // the remote's own connection is made again
        assertNull(after { tv.tellVideos("app-1", video(state = "PAUSED", seconds = "80")) })
        onScreen.value = "stremio"
        shows(left)
        // Another video begins in another app.
        onScreen.value = "ruv"
        shows(null)
        tv.tellVideos("app-1", video(id = 2))
        shows(playing.copy(video.copy(session = 2)))
        onScreen.value = "stremio"
        shows(null)
        // Back to the first one, which has a session of its own and has not played since.
        onScreen.value = "ruv"
        shows(playing.copy(video.copy(session = 2)))
        assertNull(after { tv.tellVideos("app-1", video(state = "PAUSED")) })
    }

    @Test
    fun `a video that is paused from the start shows once it plays, because its position can be wrong`() = following {
        onScreen.value = "stremio"
        until { tv.calls == 1 }
        tv.show("app-1", video(state = "PAUSED", seconds = "700"))
        until { tv.heard.any { it.first == "app-1" && "GET_STATUS" in it.second } }
        assertNull(after { tv.tellVideos("app-1", video(state = "PAUSED", seconds = "701")) })
        tv.tellVideos("app-1", video())
        shows(playing)
    }

    @Test
    fun `a jump goes to the app and its video, and counts from there at once`() = following {
        val seventh = playing.copy(video.copy(session = 7))
        tv.show("app-1", video(id = 7))
        shows(seventh)
        nowPlaying.jump(video, 9_000) // of another video, which is over
        nowPlaying.jump(seventh.video, 100_500)
        assertEquals(seventh.copy(position = 100_500), nowPlaying.playing.value)
        until { tv.heard.any { "SEEK" in it.second } }
        // The app is not told that a phone has come, and nothing makes a paused video play.
        assertEquals(
            listOf(
                """{"type":"CONNECT","connType":2}""",
                """{"type":"GET_STATUS","requestId":2}""",
                """{"type":"SEEK","requestId":3,"mediaSessionId":7,"currentTime":100.5}""",
            ),
            tv.heard.filter { it.first == "app-1" }.map { it.second },
        )
    }

    @Test
    fun `a jump that the TV refuses is taken back`() = following {
        tv.show("app-1", video())
        shows(playing)
        nowPlaying.jump(video, 100_500)
        until { tv.heard.any { "SEEK" in it.second } }
        tv.say("app-1", "media", """{"type":"INVALID_PLAYER_STATE","requestId":3}""")
        shows(playing)
    }

    @Test
    fun `a paused video stands where it was dropped, although the TV counts on from where the pause began`() =
        following {
            // Stremio keeps its speed during a pause, and tells of a jump only when it plays again.
            suspend fun hears(seconds: String, rate: Int = 1) = after {
                tv.tellVideos(tv.app!!, video(state = "PAUSED", seconds = seconds, rate = rate))
            }
                ?.position
            val paused = playing.copy(position = 80_000, speed = 0.0, isPaused = true)
            tv.show("app-1", video())
            shows(playing)
            assertEquals(80_000L, hears("80"))
            assertEquals(80_000L, hears("85"))
            nowPlaying.jump(video, 100_500)
            assertEquals(100_500L, hears("90"))
            // The TV refuses the next one.
            nowPlaying.jump(video, 300_000)
            tv.videos = video(state = "PAUSED", seconds = "95")
            tv.say("app-1", "media", """{"type":"INVALID_PLAYER_STATE","requestId":4}""")
            shows(paused.copy(position = 100_500))
            tv.tellVideos("app-1", video(seconds = "101"))
            shows(playing.copy(position = 101_000))
            // YouTube has no speed during a pause, and is right all the time.
            assertEquals(102_000L, hears("102", rate = 0))
            assertEquals(30_000L, hears("30", rate = 0))
            // What is cast from a phone says its position itself, and another phone may move it.
            tv.kind = "CC1AD845"
            tv.show("app-2", video())
            shows(playing.copy(video.copy(app = "app-2")))
            assertEquals(80_000L, hears("80"))
            assertEquals(30_000L, hears("30"))
        }

    @Test
    fun `another video in the same session has its own position, also when both are paused`() = following {
        suspend fun pausedAt(seconds: String, media: String) = after {
            tv.tellVideos("app-1", video(state = "PAUSED", media = media, seconds = seconds))
        }
        // Two episodes of one show have the same title.
        fun episode(length: Int) = """{"streamType":"BUFFERED","metadata":{"title":"A show"},"duration":$length}"""
        tv.show("app-1", video(media = episode(750)))
        withTimeout(PATIENCE_MS) { nowPlaying.playing.first { it != null } }
        assertEquals(80_000L, pausedAt("80", episode(750))?.position)
        assertEquals(80_000L, pausedAt("85", media = "null")?.position) // the TV says nothing new about the video
        assertEquals(0L, pausedAt("0", episode(800))?.position)
    }

    @Test
    fun `a message that comes in parts is whole again, also with a ping between them`() {
        clock = realClock
        tv.stutters = true
        following {
            tv.show("app-1", video())
            withTimeout(PATIENCE_MS) { nowPlaying.playing.first { it?.video == video } }
        }
        assertTrue(tv.heard.any { "PING" in it.second })
    }

    @Test
    fun `a TV with nothing to say is still there, and gets an answer when it asks the same`() {
        clock = realClock
        following {
            tv.show("app-1", video())
            withTimeout(PATIENCE_MS) { nowPlaying.playing.first { it != null } }
            val seen = CopyOnWriteArrayList<Playing?>()
            val watching = launch(Dispatchers.IO) { nowPlaying.playing.collect(seen::add) }
            delay(PING_MS * 6)
            watching.cancelAndJoin()
            assertEquals(1, seen.size)
            tv.say("receiver-0", "heartbeat", """{"type":"PING"}""")
            until { tv.heard.any { "PONG" in it.second } }
        }
    }

    @Test
    fun `a new connection takes over without a gap, and shows what has changed meanwhile`() {
        var time = 1_000L
        clock = { time }
        val seen = CopyOnWriteArrayList<Playing?>()
        following {
            tv.show("app-1", video())
            shows(playing)
            val watching = launch(Dispatchers.IO) { nowPlaying.playing.collect(seen::add) }
            until { seen.isNotEmpty() }
            time += 5_000
            tv.tellVideos("app-1", video(seconds = "80"))
            shows(playing.copy(position = 80_000, since = 6_000))
            tv.videos = video(seconds = "90")
            tv.hangUp()
            shows(playing.copy(position = 90_000, since = 6_000))
            assertFalse(null in seen)
            time += 5_000
            tv.app = null
            tv.hangUp()
            shows(null)
            watching.cancelAndJoin()
        }
    }

    @Test
    fun `a TV that goes silent plays nothing any more, until it is heard again`() {
        clock = realClock
        following {
            tv.show("app-1", video())
            withTimeout(PATIENCE_MS) { nowPlaying.playing.first { it != null } }
            delay(WORKED_MS * 2)
            tv.silent = true
            withTimeout(PATIENCE_MS) { nowPlaying.playing.first { it == null } }
            tv.silent = false
            withTimeout(PATIENCE_MS) { nowPlaying.playing.first { it != null } }
        }
    }

    @Test
    fun `another network gets a new connection at once, whatever the one before was doing`() = following {
        tv.show("app-1", video())
        shows(playing)
        nowPlaying.networkChanged()
        until { tv.calls == 2 }
        // Two that do not work, so that it waits for five seconds.
        tv.silent = true
        tv.hangUp()
        until { tv.calls == 3 }
        tv.hangUp()
        delay(100)
        tv.silent = false
        nowPlaying.networkChanged()
        withTimeout(4_000) { nowPlaying.playing.first { it == playing } }
    }

    @Test
    fun `nothing is playing once nobody follows it`() {
        following {
            tv.show("app-1", video())
            shows(playing)
        }
        assertNull(nowPlaying.playing.value)
    }

    @Test
    fun `a position goes on at its speed and never past the end`() {
        assertEquals(76_548, playing.copy(speed = 2.0).positionAt(2_000))
        assertEquals(74_548, playing.copy(speed = 0.0).positionAt(9_000))
        assertEquals(750_541, playing.positionAt(5_000_000))
    }
}
