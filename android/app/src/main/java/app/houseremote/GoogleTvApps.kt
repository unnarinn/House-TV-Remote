package app.houseremote

import android.view.KeyEvent
import app.houseremote.protocol.HOUSE_TV_APPS
import app.houseremote.protocol.Listing
import app.houseremote.protocol.Press
import app.houseremote.protocol.TvApp
import app.houseremote.protocol.appLinks
import app.houseremote.tvapps.ListedApp
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A refusal belongs to the newest touch for no longer than this. After that, its user has gone on. */
private const val REFUSED_WITHIN_MS = 5_000L

private const val PLAY_STORE = "com.android.vending"

/**
 * The apps of every TV that is not a Shield. House TV Apps on the TV lists them and opens any of them, and the TV's
 * picture settings too. Without it there are only the [known] apps, which open by a link of their own.
 *
 * What a TV has listed is kept with [save], which forgets it when that is null, and is there again from [load]. [panel]
 * is what is open over the remote. Nothing opens there by itself unless the app [isVisible]. [scope] is for work that
 * reads and writes files.
 */
class GoogleTvApps(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val hand: Hand,
    private val panel: MutableStateFlow<Panel?>,
    private val isVisible: () -> Boolean,
    private val known: () -> List<TvApp>,
    private val load: (Tv) -> SavedApps?,
    private val save: (Tv, List<ListedApp>?) -> Unit,
) {
    /**
     * The [goal] was to be opened on [tv] by a link to the app [by]. [touched] is the TV on whose remote that was asked
     * for.
     */
    private class Opening(val tv: Tv, val goal: Goal, val by: String, val touched: Tv, val at: Long)

    @Volatile private var newest: Opening? = null

    /** The newest question to each TV. */
    private val askings = ConcurrentHashMap<Tv, Deferred<Listing>>()

    /** The app that each TV named last. */
    private val shown = ConcurrentHashMap<Tv, String>()

    /** The TVs that somebody has wanted to add House TV Apps to since the app started. */
    private val wanted = ConcurrentHashMap.newKeySet<Tv>()

    /**
     * Shows the apps of the TV of [empty], which has none yet: those that it had [last], or the known ones. Does
     * nothing when something else than [under] is open by now. What has changed is put in when the TV answers. It is
     * not asked when that [mayPause] what is playing there.
     */
    suspend fun show(empty: Panel.Apps, last: SavedApps?, under: Panel?) {
        val tv = empty.tv
        val sheet = empty.copy(apps = last?.apps ?: known(), onlyKnown = last == null)
        if (!panel.compareAndSet(under, sheet)) return
        if (last == null && tv !in wanted) return
        val isThere =
            if (last != null && mayPause(tv, last)) tv.connection.isReached.value
            else ask(tv).await() != Listing.NoAnswer
        if (!isThere && isVisible()) onList(tv) { copy(failed = true) }
    }

    /**
     * Whether a question to [tv] may pause something: one of the [last] apps is on its screen, or it does not say what
     * is, which only the TV on the phone's screen does. The Play Store is where the apps come from, and the TV's home
     * screen may be one of them, so those do not count. A TV that has not said which can be its home screen is asked
     * whatever it shows.
     */
    private suspend fun mayPause(tv: Tv, last: SavedApps): Boolean {
        val app = tv.appOnScreen() ?: return true
        return last.homeScreens != null &&
            app != PLAY_STORE &&
            app !in last.homeScreens &&
            last.apps.any { it.id == app }
    }

    /**
     * Opens the [goal] on [tv], which was touched on the remote of [touched]. A TV that has not given its list may have
     * House TV Apps all the same, and nothing else opens the picture settings, so those are tried there too.
     */
    fun open(goal: Goal, tv: Tv, hasList: Boolean, touched: Tv = tv) {
        if (goal == Goal.Settings) return tv.connection.press(KeyEvent.KEYCODE_SETTINGS, Press.Tap)
        if (goal is Goal.App && !hasList) return openByLink(goal, tv, touched)
        newest = Opening(tv, goal, HOUSE_TV_APPS, touched, now())
        when (goal) {
            is Goal.App -> tv.connection.openAppByHouseTvApps(goal.id)
            Goal.PictureSettings -> tv.connection.openPictureSettings()
        }
    }

    /** By its own link. An app that has none needs House TV Apps, and so do the picture settings. */
    private fun openByLink(goal: Goal, tv: Tv, touched: Tv) {
        if (goal !is Goal.App || goal.id !in appLinks) return askToAdd(tv, touched)
        newest = Opening(tv, goal, goal.id, touched, now())
        tv.connection.openApp(goal.id)
    }

    /**
     * The app with the package name [id] did not take its link on [tv]. For House TV Apps that means that it is gone.
     */
    fun refused(tv: Tv, id: String) {
        val isGone = id == HOUSE_TV_APPS
        if (isGone) scope.launch { forget(tv) }
        val opening = newest?.takeIf { it.tv === tv && it.by == id && now() - it.at < REFUSED_WITHIN_MS } ?: return
        newest = null
        if (!isStillThere(tv)) return
        if (isGone) openByLink(opening.goal, tv, opening.touched) else askToAdd(tv, opening.touched)
    }

    private fun askToAdd(tv: Tv, touched: Tv) = openOver(tv, Panel.AddHouseTvApps(tv, touched = touched))

    /** Opens [next] over the remote of [tv], unless its user has gone on to something else. */
    private fun openOver(tv: Tv, next: Panel) {
        if (isStillThere(tv)) panel.compareAndSet(null, next)
    }

    /** Whether somebody looks at the remote of [tv], with nothing open over it. */
    private fun isStillThere(tv: Tv) = isVisible() && hand.tv.value === tv && panel.value == null

    /**
     * Asks the TV of [question] for its apps, and opens the page of House TV Apps there when the TV does not have it.
     * Install is then pressed with the remote of that TV. Somebody who was filling a place goes on with that until the
     * TV has answered.
     */
    fun add(question: Panel.AddHouseTvApps) {
        val tv = question.tv
        wanted += tv
        val sheet = question.from?.takeIf { it.place != null }?.copy(failed = false)
        if (sheet == null) hand.choose(tv) // by hand, so that it does not flip back to another TV
        panel.value = sheet
        scope.launch {
            when (val listing = ask(tv).await()) {
                is Listing.Apps -> if (sheet == null) openOver(tv, Panel.Apps(tv, listing.apps.named()))
                Listing.Missing -> {
                    if (sheet != null && panel.compareAndSet(sheet, null)) hand.choose(tv)
                    tv.connection.openHouseTvAppsPage()
                }
                Listing.NoAnswer ->
                    if (sheet == null) openOver(tv, Panel.Apps(tv, known(), onlyKnown = true, failed = true))
                    else if (isVisible()) panel.compareAndSet(sheet, sheet.copy(failed = true))
            }
        }
    }

    /**
     * [tv] names the [app] on its screen, which it may do again while nothing has changed. When House TV Apps has just
     * been opened there, the TV is asked for its apps, if it has not given them before.
     */
    fun shows(tv: Tv, app: String) {
        val before = shown.put(tv, app)
        if (app != HOUSE_TV_APPS || before == app || tv.saysShield == true) return
        scope.launch { if (load(tv) == null) ask(tv) }
    }

    /** [tv] is not in the app any more, so nothing about it is kept. */
    fun removed(tv: Tv) {
        askings -= tv
        shown -= tv
        wanted -= tv
        if (newest?.tv === tv) newest = null
    }

    /** One question at a time for each TV. What comes of it is kept, also when nobody waits for it any more. */
    private fun ask(tv: Tv): Deferred<Listing> =
        askings.compute(tv) { _, last ->
            last?.takeIf { it.isActive } ?: scope.async { tv.connection.listApps().also { keep(tv, it) } }
        }!!

    private fun keep(tv: Tv, listing: Listing) =
        when (listing) {
            is Listing.Apps -> {
                save(tv, listing.apps)
                panel.update { open ->
                    // A question whether to add House TV Apps has its answer.
                    val sheet = if (open is Panel.AddHouseTvApps) open.from else open
                    if (sheet is Panel.Apps && sheet.tv === tv)
                        sheet.copy(apps = listing.apps.named(), onlyKnown = false, failed = false)
                    else open
                }
            }
            Listing.Missing -> forget(tv)
            Listing.NoAnswer -> {}
        }

    private fun forget(tv: Tv) {
        save(tv, null)
        val known = known()
        onList(tv) { copy(apps = known, onlyKnown = true) }
    }

    /** Changes the sheet with the list of [tv], if that is open. */
    private fun onList(tv: Tv, change: Panel.Apps.() -> Panel.Apps) = panel.update {
        if (it is Panel.Apps && it.tv === tv && !it.onlyKnown) it.change() else it
    }
}

/** An app that has two places on the TV's home screen is here once. */
fun List<ListedApp>.named() = distinctBy { it.id }.map { TvApp(it.id, it.name) }

/** What is kept of a list until the next one. */
fun List<ListedApp>.toSave() =
    SavedApps(pass = null, named(), homeScreens = filter { it.is_home_screen }.map { it.id }.toSet())
