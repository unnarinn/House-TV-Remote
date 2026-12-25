package app.houseremote

import app.houseremote.protocol.Press
import app.houseremote.protocol.TvApp

/** The spots of a remote: two above the D-pad, then two under it, each time the left one first. */
const val SPOTS = 4

/** A key of the TV whose key hash is [tv], or that [app] on it. */
data class OwnKey(val tv: String, val code: Int, val app: TvApp? = null)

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
                press == null || press.app != null -> Hold.No
                press.code == Code.LOUDER || press.code == Code.QUIETER -> Hold.Repeat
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

/** The keys for [gone] leave the spots of the others with it. */
fun List<Tv>.without(gone: Tv) =
    (this - gone).onEach { it.changeKeys { key -> key.takeIf { gone.saved.key != it.tv } } }

/** [new] is [inPlaceOf] after a reset, so the keys for that, also those in its own spots, are for [new]. */
fun List<Tv>.with(new: Tv, inPlaceOf: Tv) = map {
    if (it === inPlaceOf) new else it
}
    .onEach { it.changeKeys { key -> if (key.tv == inPlaceOf.saved.key) key.copy(tv = new.saved.key) else key } }

private fun Tv.changeKeys(change: (OwnKey) -> OwnKey?) {
    saved = saved.copy(spots = saved.spots.map { Spot(it.press?.let(change), it.long?.let(change)) })
}
