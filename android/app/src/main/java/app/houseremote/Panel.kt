package app.houseremote

import app.houseremote.protocol.ShieldPass
import app.houseremote.protocol.TvApp

/** A place for a key on [tv]'s remote. */
sealed interface Place {
    val tv: Tv
    val key: OwnKey?

    /** The spot number [index], and whether its key for a long press is meant. */
    data class InSpot(override val tv: Tv, val index: Int, val isLong: Boolean = false) : Place {
        val spot
            get() = tv.saved.spots[index]

        override val key
            get() = spot[isLong]
    }

    /** The place number [index] on the favorites bar, and whether it was touched over the settings of the remote. */
    data class OnBar(override val tv: Tv, val index: Int, val isFromSettings: Boolean) : Place {
        override val key
            get() = tv.saved.favorites.keys[index]
    }
}

/** What is open over the remote. */
sealed interface Panel {
    /** What is on the sheet that comes from the bottom. */
    sealed interface OnSheet : Panel

    /** All TVs. [problem] is what went wrong with the one that was just being paired. */
    data class Menu(val problem: Problem? = null) : Panel

    /**
     * The code that [tv] shows is being typed. It is [ready] once the TV shows it. A Shield's code [forApps] has only
     * digits. [place] is as in [Apps].
     */
    data class Code(
        val tv: FoundTv,
        val forApps: Boolean = false,
        val code: String = "",
        val ready: Boolean = false,
        val wrong: Boolean = false,
        val place: Place? = null,
    ) : OnSheet

    /**
     * The [apps] of [tv], which are asked for with [pass] on a Shield. Until a Google TV has said which ones it has,
     * they are [onlyKnown]: those that open by a link of their own. [failed] when it did not answer. [place] is where
     * one of them is to go, or null when it is to be opened. For the favorites bar, all keys are there too.
     */
    data class Apps(
        val tv: Tv,
        val apps: List<TvApp>,
        val pass: ShieldPass? = null,
        val onlyKnown: Boolean = false,
        val failed: Boolean = false,
        val place: Place? = null,
    ) : OnSheet {
        val isShield
            get() = pass != null
    }

    /**
     * Asks whether to add House TV Apps to [tv]: over the list in [from], or over the remote when something was
     * [touched] there that does not open without it. That can be the remote of another TV.
     */
    data class AddHouseTvApps(val tv: Tv, val from: Apps? = null, val touched: Tv = tv) : Panel

    /** A key would have flipped to [tv], which cannot be reached. */
    data class Away(val tv: Tv) : OnSheet

    /** The remotes side by side. */
    data object Cards : Panel

    /** The settings of [tv]'s remote, over the cards, and whether they ask if Keyboard and Apps may replace keys. */
    data class RemoteSettings(val tv: Tv, val asksToMove: Boolean = false) : OnSheet

    /** All keys, one of which is for the spot at [place]. There it will control [tv]. */
    data class Keys(val place: Place.InSpot, val tv: Tv) : OnSheet

    /** What is in the spot at [place]. */
    data class SpotKeys(val place: Place.InSpot) : OnSheet

    /** The app's own settings, or the [licences] that they lead to. */
    data class AppSettings(val licences: Boolean = false) : Panel
}

/** The place that is being filled. */
val Panel?.place: Place?
    get() =
        when (this) {
            is Panel.Keys -> place
            is Panel.SpotKeys -> place
            is Panel.Apps -> place
            is Panel.AddHouseTvApps -> from?.place
            is Panel.Code -> place
            else -> null
        }

/** What lies under the question whether to add House TV Apps, while that is asked. */
val Panel?.underQuestion: Panel?
    get() = if (this is Panel.AddHouseTvApps) from else this

/** Whether a place on the favorites bar is being filled that was touched over the settings. */
val Panel?.isFromSettings
    get() = (place as? Place.OnBar)?.isFromSettings == true

/** Whether a sheet about the remote in the middle lies over the cards. */
val Panel?.isAboutCard
    get() = this is Panel.RemoteSettings || place != null

/** Whether the remotes stand side by side, also under something else. */
val Panel?.isZoomedOut
    get() = this is Panel.Cards || this is Panel.AppSettings || isAboutCard

/**
 * Where Back leads, one step at a time: from a question to where it was asked, from what lies over the cards to the
 * cards, and from anything else to the remote.
 */
fun Panel?.back(): Panel? =
    when {
        this is Panel.AddHouseTvApps -> from
        this is Panel.AppSettings && licences -> Panel.AppSettings()
        this is Panel.RemoteSettings && asksToMove -> Panel.RemoteSettings(tv)
        isFromSettings -> place?.let { Panel.RemoteSettings(it.tv) }
        this is Panel.AppSettings || isAboutCard -> Panel.Cards
        else -> null
    }

/** Why pairing did not work. */
enum class PairingProblem {
    NotAnswering,
    TooManyAttempts,
    NoFreeStorage,
}

/** Why pairing with [tv] did not work. */
data class Problem(val tv: FoundTv, val reason: PairingProblem)
