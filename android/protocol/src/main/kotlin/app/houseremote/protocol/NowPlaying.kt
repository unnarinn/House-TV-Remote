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
 * may fail when there is no Wi-Fi, and [address] may change. [now] has to keep counting while the phone sleeps.
 */
class NowPlaying(
    private val newCast: () -> Cast,
    private val address: () -> InetSocketAddress,
    private val now: () -> Long,
    private val log: (String) -> Unit = {},
    private val workedMs: Long = WORKED_MS,
) {
    private val shown = MutableStateFlow<Playing?>(null)

    /** Null when nothing is playing, or when the TV does not say it. */
    val playing: StateFlow<Playing?> = shown.asStateFlow()

    /** The connection that is open. */
    @Volatile private var cast: Cast? = null

    /** How often it has changed. */
    private val network = MutableStateFlow(0)

    /** Keeps [playing] up to date until it is cancelled. */
    suspend fun follow() {
        try {
            network.collectLatest {
                // Launched, because this blocks its thread, and the flow would not see the next change from there.
                coroutineScope { launch(Dispatchers.IO) { stayConnected() } }
            }
        } finally {
            cast = null
            shown.value = null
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
                shown.value = null
                delay(RETRY_MS[failed.coerceAtMost(RETRY_MS.lastIndex)])
                failed++
            }
        }
    }

    /** Until the connection breaks. */
    private suspend fun listen() {
        try {
            newCast().useUntilCancelled {
                it.open(address())
                cast = it
                it.follow(shown::value::set)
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
        if (shown.value?.video != video) return
        shown.update { if (it?.video == video) it.copy(position = position, since = now()) else it }
        withContext(Dispatchers.IO) {
            try {
                cast.jump(video, position)
            } catch (_: IOException) {} // the connection is broken, which [follow] sees too
        }
    }

    /** A connection over the old network is worthless even if it has not failed yet, so there is a new one at once. */
    fun networkChanged() = network.update { it + 1 }
}
