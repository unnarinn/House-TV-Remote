package app.houseremote

import android.view.KeyEvent
import app.houseremote.protocol.Press
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What opens something to move around in, so that the arrows are wanted on the TV that gets one. */
private val OPENING =
    setOf(
        NotKeys.APP,
        KeyEvent.KEYCODE_HOME,
        KeyEvent.KEYCODE_MENU,
        KeyEvent.KEYCODE_GUIDE,
        KeyEvent.KEYCODE_SETTINGS,
        KeyEvent.KEYCODE_TV_INPUT,
        KeyEvent.KEYCODE_ALL_APPS,
        NotKeys.PICTURE_SETTINGS,
    )

/** A Shield ignores the key for its settings, but opens them as an app, also over a video that goes on. */
private const val SHIELD_SETTINGS = "com.android.tv.settings"

/** What is opened on a TV and has no key that does it on all of them. */
sealed interface Goal {
    /** The package name of the app that is started for it on a Shield. */
    val onShield: String

    /** The app with the package name [id]. */
    data class App(val id: String) : Goal {
        override val onShield
            get() = id
    }

    /** All settings of the TV. A Google TV has a key for them. */
    data object Settings : Goal {
        override val onShield = SHIELD_SETTINGS
    }

    /** The TV's settings for its picture. A Shield has them among all its settings. */
    data object PictureSettings : Goal {
        override val onShield = SHIELD_SETTINGS
    }
}

/** What a touch of a spot has left to do. */
sealed interface Rest {
    /** The [goal] is to be opened on [tv]. */
    data class Open(val tv: Tv, val goal: Goal) : Rest

    /** The remote would flip to [tv], which cannot be reached. Nothing was done, and [press] was not sent. */
    data class Reach(val tv: Tv, val press: Press) : Rest
}

/**
 * Which TV is in the user's hand, starting with [first]. A key for another TV that opens something there flips to that
 * TV, and back when that TV shows again what it showed before. Picture settings do not flip back, because a TV may name
 * what it showed before while they are still open. [onLast] is called when [last] has changed.
 */
class Hand(first: Tv?, private val onLast: () -> Unit) {

    /** A flip that a key has made, and what [to] has shown since. */
    private class Flip(val from: Tv, val to: Tv) {
        /** The first app that it named. A TV does that before it does what the key asks for. */
        var before: String? = null
        var hasLeft = false
        var isOver = false
    }

    private val chosen = MutableStateFlow(first)
    private var flip: Flip? = null

    /** Another TV than the one on screen, while one of its keys is held. */
    private var held: Tv? = null

    /** The one that was on screen when a volume button of the phone went down. */
    private var volumeTv: Tv? = null
    private var isCovered = false

    /** The one on screen. It gets the keys. */
    val tv: StateFlow<Tv?> = chosen.asStateFlow()

    /** The one to begin with when the app is opened again. */
    val last
        @Synchronized get() = flip?.from ?: chosen.value

    init {
        first?.connection?.select(true)
    }

    /** By hand, so nothing flips back any more. */
    @Synchronized
    fun choose(tv: Tv?) = keepingLast {
        letGo(tv)
        flip = null
        show(tv)
    }

    /** By a key that opens something on [tv]. */
    @Synchronized
    fun flipTo(tv: Tv) = keepingLast {
        val from = chosen.value
        if (from == null || from === tv) return@keepingLast
        letGo(tv)
        flip = Flip(from, tv)
        show(tv)
    }

    /** A [touch] of [spot], whose keys may be for any of [tvs]. */
    fun touch(spot: Spot, tvs: List<Tv>, touch: Press): Rest? {
        val (key, press) = spot.does(touch) ?: return null
        val tv = tvs.of(key) ?: return null
        val flips = key.code in OPENING && tv !== chosen.value
        if (flips && press != Press.Up && !tv.connection.isReached.value) return Rest.Reach(tv, press)
        val goal =
            when {
                key.app != null -> Goal.App(key.app.id)
                key.code == NotKeys.PICTURE_SETTINGS -> Goal.PictureSettings
                // One that is known to be a Google TV gets the key, with a real long press.
                key.code == KeyEvent.KEYCODE_SETTINGS && tv.saysShield != false -> Goal.Settings
                else -> null
            }
        if (goal == null) {
            press(tv, key.code, press)
            return null
        }
        if (press == Press.Up) return null // it opened when the finger landed or had been down for long enough
        if (goal == Goal.PictureSettings) {
            choose(tv)
        } else {
            opensMore()
            flipTo(tv)
        }
        return Rest.Open(tv, goal)
    }

    /**
     * A key of [tv], which may be another one than the TV on screen. When that key flips and is held, the remote under
     * the finger stays until it lifts.
     */
    @Synchronized
    fun press(tv: Tv, code: Int, press: Press) = keepingLast {
        val from = chosen.value
        val isOther = from != null && from !== tv
        val flips = isOther && code in OPENING
        if (flips && press == Press.Tap) flipTo(tv)
        if (isOther && press == Press.Down) {
            letGo(tv)
            held = tv
            if (flips) {
                flip = Flip(from, tv)
                tv.connection.select(true)
            }
        }
        tv.connection.press(code, press)
        if (press == Press.Up && held === tv) {
            held = null
            if (flip?.to === tv) show(tv)
            flipBack()
        }
    }

    /**
     * One of the phone's volume buttons is down, which Android says again and again, counted by [repeat]. It is for the
     * TV that was on screen when it went down, and does nothing more once another one is.
     */
    @Synchronized
    fun volumeButton(code: Int, repeat: Int) {
        if (repeat == 0) volumeTv = chosen.value
        if (volumeTv === chosen.value) volumeTv?.connection?.volumeButton(code, repeat)
    }

    /** The button came up. It is let go on the TV that it went down for, also when another one is on screen by now. */
    @Synchronized
    fun letVolumeGo(code: Int) {
        volumeTv?.connection?.press(code, Press.Up)
    }

    /** [tv] names the [app] on its screen. */
    @Synchronized
    fun shows(tv: Tv, app: String) = keepingLast {
        val flip = flip?.takeIf { it.to === tv } ?: return@keepingLast
        if (flip.before == null) flip.before = app
        if (app != flip.before) flip.hasLeft = true
        flip.isOver = flip.hasLeft && app == flip.before
        flipBack()
    }

    /** Something else is being opened on the TV on screen, so it is not yet over there. */
    @Synchronized
    fun opensMore() {
        flip?.hasLeft = false
        flip?.isOver = false
    }

    /** While something is open over the remote, it does not flip back. */
    @Synchronized
    fun cover(isCovered: Boolean) = keepingLast {
        this.isCovered = isCovered
        flipBack()
    }

    private fun flipBack() {
        val over = flip?.takeIf { it.isOver && !isCovered && it.to === chosen.value } ?: return
        flip = null
        show(over.from)
    }

    /** What is held on a TV that is not on screen ends when another TV than that is taken in the hand. */
    private fun letGo(next: Tv?) {
        held?.takeIf { it !== next }?.connection?.select(false)
        held = null
    }

    private fun show(tv: Tv?) {
        val before = chosen.value
        if (before === tv) return
        chosen.value = tv
        before?.connection?.select(false)
        tv?.connection?.select(true)
    }

    private inline fun keepingLast(change: () -> Unit) {
        val before = last
        change()
        if (last !== before) onLast()
    }
}
