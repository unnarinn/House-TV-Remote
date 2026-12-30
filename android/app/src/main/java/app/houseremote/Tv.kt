package app.houseremote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.houseremote.protocol.KEEP_KEY_MS
import app.houseremote.protocol.NowPlaying
import app.houseremote.protocol.TvConnection
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** How long a touch waits for a TV that is not connected: as long as a key press is kept for one. */
private const val WAIT_FOR_TV_MS = KEEP_KEY_MS

/** How the model of every Shield starts. */
private const val SHIELD = "SHIELD"

/**
 * A paired TV and its connection. [nowPlaying] has one of its own, because the TV tells that somewhere else. [host] is
 * its address now, which the search may change at any time. The one in [saved] is the address it had when this was
 * made. Saving writes [host] in its place.
 */
class Tv(saved: SavedTv, val connection: TvConnection, val nowPlaying: NowPlaying, @Volatile var host: String) {
    /** Another one takes its place when the TV gets another name or colour. */
    var saved by mutableStateOf(saved)

    val name
        get() = saved.called ?: saved.name

    /** This TV as one that can be paired with. */
    fun toPair() = FoundTv(name, host, saved.id)

    /** Whether [tv] came from [toPair], also when the address has changed since. */
    fun isMeantBy(tv: FoundTv) = toPair().isSame(tv.name, tv.id)

    /** Null while it has not been connected yet, because only the TV itself says it. */
    val saysShield
        get() = connection.model.value?.startsWith(SHIELD)

    /**
     * The apps that are [known] tell it at once, because only a Shield's have a pass. Without them this waits a moment
     * for a TV that is not connected yet. Null if it stays away.
     */
    suspend fun isShield(known: SavedApps?) =
        if (known != null) known.pass != null
        else withTimeoutOrNull(WAIT_FOR_TV_MS) { connection.model.filterNotNull().first().startsWith(SHIELD) }

    /**
     * The package name of the app on its screen. Tries to reach the TV now and waits a moment, because it names one
     * right after it is connected. Null if it does not, and only the TV on the phone's screen does.
     */
    suspend fun appOnScreen(): String? {
        connection.reach()
        return withTimeoutOrNull(WAIT_FOR_TV_MS) { connection.onScreen.filterNotNull().first() }
    }

    /** Tries to reach it now, for a moment. True once it can be reached. */
    suspend fun comesBack(): Boolean {
        connection.reach()
        return withTimeoutOrNull(WAIT_FOR_TV_MS) { connection.isReached.first { it } } ?: false
    }
}

/** The TV that [key] is for. */
fun List<Tv>.of(key: OwnKey?) = key?.let { find { tv -> tv.saved.key == it.tv } }
