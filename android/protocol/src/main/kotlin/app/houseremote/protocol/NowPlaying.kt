package app.houseremote.protocol

import java.io.IOException
import java.net.InetSocketAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The wait after each connection in a row that did not work. */
private val RETRY_MS = listOf(1_000L, 5_000L, 30_000L)

/** A connection has worked when the TV was heard for this long. */
private const val WORKED_MS = 5_000L

/**
 * What one TV plays, and the only owner of the connection that tells it. It has that only during [follow]. [newCast]
 * may fail when there is no Wi-Fi, and [address] may change. [onScreen] is the app on the TV's screen, as in
 * [TvConnection]. [now] has to keep counting while the phone sleeps.
 */
class NowPlaying(
    private val newCast: () -> Cast,
    private val address: () -> InetSocketAddress,
    private val onScreen: StateFlow<String?>,
    private val now: () -> Long,
    private val log: (String) -> Unit = {},
    private val workedMs: Long = WORKED_MS,
) {
    private val shown = MutableStateFlow<Playing?>(null)

    /**
     * Null when nothing is playing, or when the TV does not say it. A TV goes on telling about a video that was left
     * for another app, which may tell nothing itself, so this has a video only while its own app is on the screen.
     */
    val playing: StateFlow<Playing?> = shown.asStateFlow()

    /** What the TV said last over this connection. */
    private var heard: Playing? = null

    /**
     * Whether that has played since the connection was made. If not, the TV may have its position wrong: it can go on
     * counting during a pause.
     */
    private var hasPlayed = false

    /** The app that was on the screen when it began to play, or the first one that the TV named after that. */
    private var owner: String? = null

    /** Whether another app has been on the screen since. That stays while the app on the screen is not known. */
    private var isLeft = false

    /** The connection that is open. */
    @Volatile private var cast: Cast? = null

    /** How often it has changed. */
    private val network = MutableStateFlow(0)

    /** Keeps [playing] up to date until it is cancelled. */
    suspend fun follow() {
        try {
            coroutineScope {
                launch { onScreen.collect { look() } }
                network.collectLatest {
                    // Launched, because this blocks its thread, and the flow would not see the next change from there.
                    coroutineScope { launch(Dispatchers.IO) { stayConnected() } }
                }
            }
        } finally {
            cast = null
            hear(null)
        }
    }

    /** After a connection that has worked, what was playing stays there while the next one is made. */
    private suspend fun stayConnected() {
        var failed = 0
        while (true) {
            val started = now()
            cast = null
            listen()
            if ((cast?.heard ?: started) - started >= workedMs) {
                failed = 0
            } else {
                hear(null)
                delay(RETRY_MS[failed.coerceAtMost(RETRY_MS.lastIndex)])
                failed++
            }
        }
    }

    /** What is shown stays until the TV says something. */
    @Synchronized
    private fun forget() {
        heard = null
        hasPlayed = false
    }

    @Synchronized
    private fun hear(new: Playing?) {
        val before = heard
        heard = new
        // Another video in the same session still belongs to the same app, which may be behind another one by now.
        if (new?.video?.session != before?.video?.session) hasPlayed = false
        if (new != null && !new.isPaused && (!hasPlayed || before?.isPaused == true)) {
            hasPlayed = true
            owner = null
            isLeft = false
        }
        if (new == null) shown.value = null else look()
    }

    /** Before the TV has said anything over a new connection, this changes nothing. */
    @Synchronized
    private fun look() {
        val playing = heard ?: return
        val app = onScreen.value
        if (hasPlayed && app != null) {
            if (owner == null) owner = app
            isLeft = app != owner
        }
        shown.value = playing.takeIf { hasPlayed && !isLeft }
    }

    /** Until the connection breaks. */
    private suspend fun listen() {
        try {
            newCast().useUntilCancelled {
                it.open(address())
                cast = it
                forget()
                it.follow(::hear)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            log("what is playing: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Goes to this [position] in the [video], if that is still playing. It counts from there at once, because the TV
     * says only a moment later that it does.
     */
    suspend fun jump(video: Video, position: Long) {
        val cast = cast ?: return
        synchronized(this) {
            val playing = heard ?: return
            if (shown.value?.video != video) return
            heard = playing.copy(position = position, since = now())
            look()
        }
        withContext(Dispatchers.IO) {
            try {
                cast.jump(video, position)
            } catch (_: IOException) {} // the connection is broken, which [follow] sees too
        }
    }

    /** A connection over the old network is worthless even if it has not failed yet, so there is a new one at once. */
    fun networkChanged() = network.update { it + 1 }
}
