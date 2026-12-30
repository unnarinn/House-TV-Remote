package app.houseremote

import android.view.KeyEvent
import app.houseremote.protocol.Press
import app.houseremote.protocol.TvApp

/** The spots of a remote: two above the D-pad, then two under it, each time the left one first. */
const val SPOTS = 4

/**
 * What can stand in a spot and is no key of a TV: an app, what opens the phone's keyboard and the apps on the phone,
 * and the TV's settings for its picture. Never sent to a TV. The numbers are saved and must not change.
 */
object NotKeys {
    const val APP = 0
    const val KEYBOARD = -1
    const val APPS = -2
    const val PICTURE_SETTINGS = -3
}

/** Keyboard and Apps, by the spots under the D-pad that they go to when the favorites bar takes their place. */
private val PhoneKeys = mapOf(2 to NotKeys.KEYBOARD, 3 to NotKeys.APPS)

/** A key of the TV whose key hash is [tv], or that [app] on it. */
data class OwnKey(val tv: String, val code: Int, val app: TvApp? = null) {
    /** Keyboard or Apps, which open something on the phone. */
    val isPhones
        get() = code in PhoneKeys.values

    fun isSame(other: OwnKey?) = other != null && code == other.code && app?.id == other.app?.id
}

/** What somebody has put in a spot: a key for a single press, and one for a long press. */
data class Spot(val press: OwnKey? = null, val long: OwnKey? = null) {
    /** What stands on it. */
    val shown
        get() = press ?: long

    /** How it is touched. Volume keys work as the phone's own volume buttons do. */
    val hold
        get() =
            when {
                long != null -> Hold.Open
                press == null || press.app != null || press.isPhones || press.code == NotKeys.PICTURE_SETTINGS ->
                    Hold.No
                press.code == KeyEvent.KEYCODE_VOLUME_UP || press.code == KeyEvent.KEYCODE_VOLUME_DOWN -> Hold.Repeat
                else -> Hold.LongPress
            }

    operator fun get(isLong: Boolean) = if (isLong) long else press

    fun with(key: OwnKey?, isLong: Boolean) = if (isLong) copy(long = key) else copy(press = key)

    /** What a [touch] does. A key for a long press is sent as one tap, while the finger is still down. */
    fun does(touch: Press): Pair<OwnKey, Press>? =
        when {
            long == null || touch == Press.Tap -> press?.to(touch)
            touch == Press.Down -> long to Press.Tap
            else -> null
        }
}

/** The most that fit on the favorites bar, and the fewest that it has. */
const val MOST_FAVORITES = 5
const val FEWEST_FAVORITES = 2

/** Where the favorites bar stands. The names are saved. */
enum class BarPlace {
    Bottom,
    AboveHome,
    AboveDial,
}

/**
 * The favorites bar of a remote. Of its [keys], which are for the remote's own TV, the first [size] are on it. The
 * others are kept for when it gets bigger again.
 */
data class Favorites(
    val isOn: Boolean = false,
    val place: BarPlace = BarPlace.AboveHome,
    val size: Int = FEWEST_FAVORITES,
    val keys: List<OwnKey?> = List(MOST_FAVORITES) { null },
) {
    /** With [key] at [index]. When it was at another place, the two change places. */
    fun with(key: OwnKey, index: Int): Favorites {
        val new = keys.toMutableList()
        val before = keys.indexOfFirst { key.isSame(it) }
        if (before >= 0) new[before] = keys[index]
        new[index] = key
        return copy(keys = new)
    }
}

/** What Keyboard or Apps would replace when the favorites bar takes its place: its code, and the spot it goes to. */
val SavedTv.replaced: List<Pair<Int, Spot>>
    get() = PhoneKeys.map { (index, code) -> code to spots[index] }.filter { (_, spot) -> spot.shown != null }

/**
 * With the favorites bar in the place of Keyboard and Apps. Those go to their spots under the D-pad. One that already
 * has a key is only taken when it [replaces] that. Otherwise Keyboard or Apps is not on this remote.
 */
fun SavedTv.withBar(replaces: Boolean) =
    copy(
        favorites = favorites.copy(isOn = true),
        spots =
            spots.mapIndexed { index, spot ->
                val code = PhoneKeys[index]?.takeIf { replaces || spot.shown == null }
                if (code != null) Spot(OwnKey(key, code)) else spot
            },
    )

/** Keyboard and Apps are back in their place, so they leave the spots. */
fun SavedTv.withoutBar() =
    copy(
        favorites = favorites.copy(isOn = false),
        spots = spots.map { if (it.press?.isPhones == true) it.copy(press = null) else it },
    )

/** The TV with the key hash [gone] is no longer there, and its keys leave the others' remotes with it. */
fun SavedTv.withoutKeysFor(gone: String) = changeKeys { key -> key.takeIf { it.tv != gone } }

/** A TV has another key hash after a reset. The keys that were for it stay for it. */
fun SavedTv.withKeysMoved(from: String, to: String) = changeKeys { key ->
    if (key.tv == from) key.copy(tv = to) else key
}

/** This TV after a reset, with its new [key] hash. The keys on its own remote stay for it. */
fun SavedTv.afterReset(key: String, host: String) =
    copy(key = key, host = host).withKeysMoved(from = this.key, to = key)

private fun SavedTv.changeKeys(change: (OwnKey) -> OwnKey?) =
    copy(
        spots = spots.map { Spot(it.press?.let(change), it.long?.let(change)) },
        favorites = favorites.copy(keys = favorites.keys.map { it?.let(change) }),
    )
