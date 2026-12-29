package app.houseremote

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.houseremote.protocol.CAST_PORT
import app.houseremote.protocol.CODE_LENGTH
import app.houseremote.protocol.Cast
import app.houseremote.protocol.DeviceInfo
import app.houseremote.protocol.KEEP_KEY_MS
import app.houseremote.protocol.NotPairedException
import app.houseremote.protocol.NowPlaying
import app.houseremote.protocol.PAIRING_PORT
import app.houseremote.protocol.Pairing
import app.houseremote.protocol.Press
import app.houseremote.protocol.REMOTE_PORT
import app.houseremote.protocol.SHIELD_APPS_PORT
import app.houseremote.protocol.ShieldApps
import app.houseremote.protocol.ShieldPass
import app.houseremote.protocol.Status
import app.houseremote.protocol.TlsLink
import app.houseremote.protocol.TooManyAttemptsException
import app.houseremote.protocol.TvApp
import app.houseremote.protocol.TvConnection
import app.houseremote.protocol.Video
import app.houseremote.protocol.WrongTvException
import app.houseremote.protocol.keyHash
import app.houseremote.protocol.useUntilCancelled
import app.houseremote.tvapps.ListedApp
import java.io.IOException
import java.net.InetSocketAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withTimeoutOrNull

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

/** The TV that [key] is for. */
fun List<Tv>.of(key: OwnKey?) = key?.let { find { tv -> tv.saved.key == it.tv } }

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

/** Why pairing with [tv] did not work. */
data class Problem(val tv: FoundTv, val tooManyAttempts: Boolean)

private const val PHONE_ID_LENGTH = 16

/** How long a touch waits for a TV that is not connected: as long as a key press is kept for one. */
private const val WAIT_FOR_TV_MS = KEEP_KEY_MS

/** How long a TV may take to confirm a code. */
private const val ANSWER_MS = 4_000L

/** A Shield takes its code no longer than this. */
private const val SHIELD_CODE_MS = 60_000L

/** How the model of every Shield starts. */
private const val SHIELD = "SHIELD"

/**
 * A TV that has not shown up by now is probably not there. A Shield was missing from a search of 9 seconds, not of 20.
 */
private const val LONG_SEARCH_MS = 20_000L

/** When a search that the phone could not start is tried again. */
private const val SEARCH_AGAIN_MS = 5_000L

/** All paired TVs, the chosen one, the ones that can be added, and what is open over the remote. */
@OptIn(ExperimentalCoroutinesApi::class)
class Remotes(private val context: Context) {

    val play = GooglePlay(context)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val saved = Saved(context)
    private val hops = HopLog(context)
    private val search = TvSearch(context)
    private val wifi: Wifi
    private val hand: Hand
    private val googleTvApps: GoogleTvApps

    private val visible = MutableStateFlow(false)
    private val tvList = MutableStateFlow<List<Tv>>(emptyList())
    private val foundTvs = MutableStateFlow<List<FoundTv>>(emptyList())
    private val openPanel = MutableStateFlow<Panel?>(null)
    private val hasNetwork = MutableStateFlow(false)

    /** Held while all TVs are told what [visible] or [hasNetwork] is now, and while a new one catches up on both. */
    private val telling = Any()

    private val isSearchLong = MutableStateFlow(false)
    private val voice = MutableStateFlow(0f)

    /** Pairing, getting a list of apps or opening one. The next of them ends it, and so does closing the sheet. */
    private var underway: Job? = null
    private val codes = Channel<String>(Channel.CONFLATED)

    /** What a TV shows together with the code. */
    private val phoneName = context.getString(R.string.phone_name, Build.MODEL)

    private val aboutThisPhone =
        DeviceInfo(
            model = Build.MODEL,
            vendor = Build.MANUFACTURER,
            os = 1,
            os_version = Build.VERSION.RELEASE,
            app = context.packageName,
            app_version = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty(),
        )

    val tvs: StateFlow<List<Tv>> = tvList.asStateFlow()
    val current: StateFlow<Tv?>
        get() = hand.tv

    /** Seen on this Wi-Fi, also those that are paired. */
    val found: StateFlow<List<FoundTv>> = foundTvs.asStateFlow()
    val panel: StateFlow<Panel?> = openPanel.asStateFlow()
    val hasWifi: StateFlow<Boolean> = hasNetwork.asStateFlow()
    /** Whether the search has gone on for so long that a TV would have been found. It goes on after that. */
    val hasSearchedLong: StateFlow<Boolean> = isSearchLong.asStateFlow()

    /** How loud the voice is while the TV on screen listens, from 0 to 1. */
    val loudness: StateFlow<Float> = voice.asStateFlow()

    init {
        val before = saved.load()
        tvList.value = before.tvs.map(::connect)
        val last = tvList.value.find { it.saved.key == before.current } ?: tvList.value.firstOrNull()
        hand = Hand(last) { scope.launch(Dispatchers.IO) { save() } }
        googleTvApps =
            GoogleTvApps(
                scope + Dispatchers.IO,
                now = SystemClock::elapsedRealtime,
                hand,
                openPanel,
                isVisible = visible::value,
                known = play::tvApps,
                load = { saved.apps(it.saved) },
                save = ::saveList,
            )
        wifi =
            Wifi(context) { network ->
                hasNetwork.value = network != null
                if (network == null) foundTvs.value = emptyList() else play.networkFound()
                hops.add(if (network != null) "Wi-Fi found, network $network" else "Wi-Fi lost")
                tellAll { tv ->
                    if (network != null) tv.connection.networkFound() else tv.connection.networkLost()
                    tv.nowPlaying.networkChanged()
                }
            }
        // Making it takes a moment, so it is ready before the first pairing, which tries again if it was not written.
        scope.launch { write { saved.identity } }
        scope.launch { searchWhenNeeded() }
        scope.launch { recordWhileTvListens() }
        scope.launch { followWhatPlays() }
        scope.launch { openPanel.collect { hand.cover(it != null) } }
    }

    /** How many of the app's screens are open. Opened again right after it was left, it has two for a moment. */
    private var screens = 0

    fun show() {
        screens++
        visible.value = true
        tellAll { it.connection.show() }
    }

    fun hide() {
        screens--
        if (screens > 0) return
        visible.value = false
        tellAll { it.connection.hide() }
    }

    private fun tellAll(news: (Tv) -> Unit) = synchronized(telling) { tvList.value.forEach(news) }

    fun choose(tv: Tv?) = hand.choose(tv)

    fun volumeButton(code: Int, repeat: Int) = hand.volumeButton(code, repeat)

    fun letVolumeGo(code: Int) = hand.letVolumeGo(code)

    /**
     * One at a time, so that what is written last is the newest. On a phone without free storage nothing is written: a
     * change lasts until the app is closed, and a TV's apps and the pass to a Shield as long as their sheet is open.
     */
    @Synchronized
    private fun write(work: () -> Unit) {
        try {
            work()
        } catch (e: IOException) {
            hops.add("Not saved: ${e.javaClass.simpleName}")
        }
    }

    private fun save() = write {
        saved.save(SavedTvs(tvList.value.map { it.saved.copy(host = it.host) }, hand.last?.saved?.key))
    }

    /** A TV that was removed meanwhile leaves nothing here. */
    private fun saveApps(tv: Tv, apps: SavedApps) = write { if (tv in tvList.value) saved.save(tv.saved, apps) }

    /** Keeps the [apps] that a Google TV has listed, or forgets the last ones. */
    private fun saveList(tv: Tv, apps: List<ListedApp>?) {
        if (apps == null) return forgetApps(tv)
        play.keepIcons(apps)
        saveApps(tv, apps.toSave())
    }

    @Synchronized private fun forgetApps(tv: Tv) = saved.forgetApps(tv.saved)

    private fun connect(tv: SavedTv): Tv {
        lateinit var made: Tv
        val log = { line: String -> hops.add("TV ${tvList.value.indexOf(made) + 1}: $line") }
        val connection =
            TvConnection(
                scope,
                now = SystemClock::elapsedRealtime,
                log,
                onApp = {
                    hand.shows(made, it)
                    googleTvApps.shows(made, it)
                },
                onRefused = { googleTvApps.refused(made, it) },
            ) {
                val host = made.host
                try {
                    TlsLink.open(
                        wifi::socket,
                        InetSocketAddress(host, REMOTE_PORT),
                        saved.identity,
                        tv.key,
                        aboutThisPhone,
                    )
                } catch (e: WrongTvException) {
                    // Another TV may have this address now. The same TV with another key was reset and knows nobody.
                    val there = foundTvs.value.singleOrNull { it.host == host }
                    throw if (tv.id != null && there?.id == tv.id) NotPairedException(e) else e
                }
            }
        val nowPlaying =
            NowPlaying(
                newCast = { Cast(wifi.socket(), now = SystemClock::elapsedRealtime) },
                address = { InetSocketAddress(made.host, CAST_PORT) },
                connection.onScreen,
                now = SystemClock::elapsedRealtime,
                log,
            )
        made = Tv(tv, connection, nowPlaying, tv.host)
        return made
    }

    /** Only the TV on screen is asked what it plays, while it is on. */
    private suspend fun followWhatPlays() =
        combine(visible, current) { isVisible, tv -> tv.takeIf { isVisible } }
            .flatMapLatest { tv ->
                tv?.connection?.status?.map { status -> tv.takeIf { status == Status.Connected } } ?: flowOf(null)
            }
            .distinctUntilChanged()
            .collectLatest { it?.nowPlaying?.follow() }

    /** Goes to this [position] in the [video] on [tv]. */
    fun jump(tv: Tv, video: Video, position: Long) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { tv.nowPlaying.jump(video, position) }
    }

    /** The microphone is on only while the TV on screen listens. */
    private suspend fun recordWhileTvListens() =
        current
            .flatMapLatest { tv ->
                tv?.connection?.listening?.map { listens -> tv.connection.takeIf { listens } } ?: flowOf(null)
            }
            .collectLatest { connection ->
                if (connection == null) return@collectLatest
                voice.value = 0f
                microphone(context) { voice.value = it }.collect(connection::say)
                connection.voiceOver()
            }

    /**
     * Looks for TVs while the menu is open, while a paired one cannot be reached, because its address may be new, and
     * before the first one is paired, so that the menu has them when it opens.
     */
    private suspend fun searchWhenNeeded() {
        val somethingMissing = tvList.flatMapLatest { list ->
            if (list.isEmpty()) flowOf(true)
            else combine(list.map { it.connection.status }) { states -> states.any { it == Status.Reconnecting } }
        }
        combine(visible, hasNetwork, openPanel, somethingMissing) { visible, hasWifi, panel, missing ->
                visible && hasWifi && (panel is Panel.Menu || missing)
            }
            .distinctUntilChanged()
            .collectLatest { needed ->
                isSearchLong.value = false
                if (!needed) return@collectLatest
                coroutineScope {
                    launch {
                        delay(LONG_SEARCH_MS)
                        isSearchLong.value = true
                    }
                    while (true) {
                        search.tvs.collect(::found)
                        delay(SEARCH_AGAIN_MS)
                    }
                }
            }
    }

    /** A wrong match is harmless: the connection accepts only the key that was saved at pairing. */
    private fun found(tv: FoundTv) {
        for (known in tvList.value) {
            if (known.saved.looksLike(tv) && known.host != tv.host) {
                known.host = tv.host
                known.connection.addressFound()
                scope.launch(Dispatchers.IO) { save() }
            }
        }
        // One that is seen again keeps its place, so that no row moves under a finger.
        foundTvs.update { list ->
            if (list.none { it.isSame(tv.name, tv.id) }) list + tv
            else list.map { if (it.isSame(tv.name, tv.id)) tv else it }
        }
    }

    fun openMenu() {
        openPanel.value = Panel.Menu()
    }

    /** Goes one step [back], also to the remote that was touched when a question was about another TV. */
    fun closePanel() {
        underway?.cancel()
        (openPanel.value as? Panel.AddHouseTvApps)?.let { if (it.touched !== it.tv) choose(it.touched) }
        openPanel.update { it.back() }
    }

    /** Shows the remotes side by side, with [tv]'s in the middle. */
    fun zoomOut(tv: Tv) {
        choose(tv)
        openPanel.value = Panel.Cards
    }

    fun openRemoteSettings() {
        current.value?.let { openPanel.value = Panel.RemoteSettings(it) }
    }

    /** For the spot number [index] of the remote in the middle. */
    fun openSpot(index: Int) {
        val place = Place.InSpot(current.value ?: return, index)
        openPanel.value = if (place.spot.shown == null) Panel.Keys(place, place.tv) else Panel.SpotKeys(place)
    }

    /** For the place number [index] on the favorites bar of the remote in the middle. */
    fun openFavorite(index: Int) {
        val tv = current.value ?: return
        val panel = openPanel.value
        val isFromSettings = panel is Panel.RemoteSettings || panel.isFromSettings
        openApps(tv, Place.OnBar(tv, index, isFromSettings), isAskedFor = false)
    }

    /** The key will be for the TV that the one before it was for, or else for the remote's own. */
    fun openKeys(place: Place.InSpot, tv: Tv = tvList.value.of(place.key) ?: place.tv) {
        underway?.cancel()
        openPanel.value = Panel.Keys(place, tv)
    }

    /** One of the keys that are shown was touched. */
    fun pick(code: Int) {
        val (place, tv) =
            when (val panel = openPanel.value) {
                is Panel.Keys -> panel.place to panel.tv
                is Panel.Apps -> (panel.place ?: return) to panel.tv
                else -> return
            }
        if (code == Code.APP) openApps(tv, place) else put(place, OwnKey(tv.saved.key, code))
    }

    /** What is in the spot, or the app that is being picked, is for [tv] now. That has other apps to pick from. */
    fun move(place: Place.InSpot, tv: Tv) {
        val key = place.key?.takeIf { it.app == null && openPanel.value !is Panel.Apps }
        if (key == null) openApps(tv, place) else put(place, key.copy(tv = tv.saved.key))
    }

    fun empty(place: Place.InSpot) = fill(place, null)

    private fun put(place: Place, key: OwnKey) {
        when (place) {
            is Place.InSpot -> fill(place, key)
            is Place.OnBar -> {
                change(place.tv) { it.copy(favorites = it.favorites.with(key, place.index)) }
                closePanel()
            }
        }
    }

    private fun fill(place: Place.InSpot, key: OwnKey?) {
        val spots = place.tv.saved.spots.toMutableList()
        spots[place.index] = spots[place.index].with(key, place.isLong)
        change(place.tv) { it.copy(spots = spots) }
        openPanel.value = Panel.SpotKeys(place)
    }

    /** Shows the favorites bar on [tv]'s remote, unless Keyboard or Apps would replace a key. Then it asks first. */
    fun showBar(tv: Tv) {
        if (tv.saved.replaced.isEmpty()) showBar(tv, replaces = false)
        else openPanel.value = Panel.RemoteSettings(tv, asksToMove = true)
    }

    fun showBar(tv: Tv, replaces: Boolean) {
        change(tv) { it.withBar(replaces) }
        openPanel.value = Panel.RemoteSettings(tv)
    }

    fun hideBar(tv: Tv) = change(tv) { it.withoutBar() }

    fun changeBar(tv: Tv, change: Favorites.() -> Favorites) = change(tv) { it.copy(favorites = it.favorites.change()) }

    /** A [touch] of [spot] on [tv]'s remote. */
    fun touch(tv: Tv, spot: Spot, touch: Press) {
        when (val rest = hand.touch(spot, tvList.value, touch)) {
            is Rest.Open -> open(rest.goal, rest.tv, touched = tv)
            is Rest.Reach ->
                scope.launch(Dispatchers.Main) {
                    val isBack = rest.tv.comesBack()
                    when {
                        current.value !== tv || openPanel.value != null -> {} // something else was touched
                        !isBack -> openPanel.value = Panel.Away(rest.tv)
                        // The finger of a real long press may have lifted meanwhile.
                        rest.press == Press.Tap -> touch(tv, spot, touch)
                    }
                }
            null -> {}
        }
    }

    private fun open(goal: Goal, tv: Tv, touched: Tv) {
        underway?.cancel()
        underway =
            scope.launch(Dispatchers.IO) {
                val known = saved.apps(tv.saved)
                val isShield = tv.isShield(known) ?: return@launch
                if (isShield) start(goal.onShield, Panel.Apps(tv, known?.apps.orEmpty(), known?.pass))
                else googleTvApps.open(goal, tv, hasList = known != null, touched)
            }
    }

    fun openAppSettings(licences: Boolean = false) {
        openPanel.value = Panel.AppSettings(licences)
    }

    /** Without a [name], the TV gets its own back. */
    fun rename(tv: Tv, name: String) =
        change(tv) { it.copy(called = name.trim().takeUnless { new -> new.isEmpty() || new == it.name }) }

    fun recolor(tv: Tv, color: Int) = change(tv) { it.copy(color = color) }

    private fun change(tv: Tv, change: (SavedTv) -> SavedTv) {
        tv.saved = change(tv.saved)
        scope.launch(Dispatchers.IO) { save() }
    }

    /** The TV itself still knows this phone, but the app has to pair again to use it. */
    fun remove(tv: Tv) {
        val place = tvList.value.indexOf(tv)
        tvList.update { it - tv }
        tvList.value.forEach { it.saved = it.saved.withoutKeysFor(tv.saved.key) }
        choose(tvList.value.run { getOrNull(place) ?: lastOrNull() })
        openPanel.value = if (tvList.value.isEmpty()) null else Panel.Cards
        tv.connection.close()
        googleTvApps.removed(tv)
        scope.launch(Dispatchers.IO) {
            save()
            forgetApps(tv)
        }
    }

    fun type(letter: Char) {
        val sheet = openPanel.value as? Panel.Code ?: return
        if (!sheet.ready || sheet.code.length == CODE_LENGTH) return
        val typed = sheet.copy(code = sheet.code + letter, wrong = false)
        // Sent only after the sheet holds all of it: a wrong code empties the sheet, and the last letter must not land
        // in the emptied one.
        if (openPanel.compareAndSet(sheet, typed) && typed.code.length == CODE_LENGTH) codes.trySend(typed.code)
    }

    fun erase() = onCode { if (it.code.length < CODE_LENGTH) it.copy(code = it.code.dropLast(1)) else it }

    fun pair(tv: FoundTv) {
        underway?.cancel()
        openPanel.value = Panel.Code(tv)
        underway =
            scope.launch(Dispatchers.IO) {
                try {
                    val key =
                        Pairing(saved.identity, phoneName, wifi.socket()).useUntilCancelled { pairing ->
                            pairing.start(InetSocketAddress(tv.host, PAIRING_PORT))
                            codes.tryReceive() // forgets a code typed for an earlier TV
                            onCode { it.copy(ready = true) }
                            val answer = async { pairing.answer() } // fails too when the TV stops showing the code
                            while (!pairing.send(codes.receive())) onCode { it.copy(code = "", wrong = true) }
                            withTimeoutOrNull(ANSWER_MS) { answer.await() } ?: throw IOException("no answer")
                        }
                    ensureActive()
                    paired(tv, key)
                } catch (e: IOException) {
                    onCode {
                        if (it.tv != tv) it
                        else Panel.Menu(Problem(tv, tooManyAttempts = e is TooManyAttemptsException))
                    }
                }
            }
    }

    /** Opens the apps of the TV on screen, on the phone. */
    fun openApps() {
        openApps(current.value ?: return, place = null)
    }

    /**
     * The apps of [tv], to open one or to put it at [place]. For a place the sheet is open already, so it goes on at
     * once, and says so when the TV stays away. While they are not [isAskedFor], as when they only stand above the
     * keys, it does not say that, and no code is asked for.
     */
    private fun openApps(tv: Tv, place: Place?, isAskedFor: Boolean = true) {
        underway?.cancel()
        val empty = Panel.Apps(tv, emptyList(), place = place)
        if (place != null) openPanel.value = empty
        val under = openPanel.value // where the next sheet opens, unless something else was touched meanwhile
        underway =
            scope.launch(Dispatchers.IO) {
                val known = saved.apps(tv.saved)
                val isShield = tv.isShield(known)
                if (place == null && current.value !== tv) return@launch // another TV is on screen by now
                if (isShield == null) {
                    if (place != null && isAskedFor) openPanel.compareAndSet(under, empty.copy(failed = true))
                    return@launch
                }
                if (!isShield) return@launch googleTvApps.show(empty, known, under)
                if (known == null && !isAskedFor) return@launch
                val before = empty.copy(apps = known?.apps.orEmpty(), pass = known?.pass)
                val next = if (known != null) before else Panel.Code(tv.toPair(), forApps = true, place = place)
                if (!openPanel.compareAndSet(under, next)) return@launch
                onShield(before, mayAsk = isAskedFor) { pass ->
                    val apps = list()
                    saveApps(tv, SavedApps(pass, apps))
                    replace(before, before.copy(apps = apps, pass = pass))
                }
            }
    }

    /** Asks whether to add House TV Apps to the TV of [panel], which lists only the known apps. */
    fun askToAddHouseTvApps(panel: Panel.Apps) {
        openPanel.value = Panel.AddHouseTvApps(panel.tv, panel)
    }

    /** That is wanted. */
    fun addHouseTvApps() {
        (openPanel.value as? Panel.AddHouseTvApps)?.let(googleTvApps::add)
    }

    /** One of the apps that are shown was touched. */
    fun pick(app: TvApp) {
        val panel = openPanel.value as? Panel.Apps ?: return
        if (panel.place != null) {
            underway?.cancel()
            return put(panel.place, OwnKey(panel.tv.saved.key, Code.APP, app))
        }
        hand.opensMore()
        closePanel()
        underway =
            scope.launch(Dispatchers.IO) {
                if (panel.isShield) start(app.id, panel)
                else googleTvApps.open(Goal.App(app.id), panel.tv, hasList = !panel.onlyKnown)
            }
    }

    /** Opens the app with the package name [id] on the Shield of [panel]. */
    private suspend fun start(id: String, panel: Panel.Apps) =
        onShield(panel) {
            start(id)
            onCode { null }
        }

    /**
     * Opens [panel] where [before] or another one that came from it is or was. Ends the coroutine that wanted to when
     * its user has gone on to something else.
     */
    private suspend fun replace(before: Panel.Apps, panel: Panel) = openPanel.update { now ->
        // Asked after `now` was read, because closing a sheet cancels this first and then takes the sheet away.
        currentCoroutineContext().ensureActive()
        val isOther = before.place == null && current.value !== before.tv
        if (isOther || now.place != before.place || !(now == null || now is Panel.Apps || now is Panel.Code))
            throw CancellationException("something else is open")
        panel
    }

    /**
     * Does [work] on the Shield of [panel]. When it does not know this phone, a code has to be typed first. Without
     * [mayAsk] nothing happens then.
     */
    private suspend fun onShield(
        panel: Panel.Apps,
        mayAsk: Boolean = true,
        work: suspend ShieldApps.(ShieldPass) -> Unit,
    ) {
        val address = InetSocketAddress(panel.tv.host, SHIELD_APPS_PORT)
        var pass = panel.pass
        var isDone = false
        try {
            while (!isDone) {
                ShieldApps(wifi.socket()).useUntilCancelled { shield ->
                    val known = pass
                    val isLetIn = shield.open(address, phoneName, known)
                    when {
                        known == null -> {
                            val new = shield.newPass(panel)
                            saveApps(panel.tv, SavedApps(new, panel.apps))
                            pass = new
                        }
                        isLetIn -> {
                            shield.work(known)
                            isDone = true
                        }
                        mayAsk -> pass = null
                        else -> isDone = true
                    }
                }
            }
        } catch (e: IOException) {
            hops.add("Apps of a Shield: ${e.javaClass.simpleName}")
            replace(panel, panel.copy(pass = pass ?: panel.pass, failed = true))
        }
    }

    private suspend fun ShieldApps.newPass(panel: Panel.Apps): ShieldPass {
        replace(panel, Panel.Code(panel.tv.toPair(), forApps = true, place = panel.place))
        val phone = saved.identity.certificate.keyHash().take(PHONE_ID_LENGTH)
        while (true) {
            showCode()
            codes.tryReceive() // forgets a code typed for an earlier TV
            onCode { it.copy(ready = true) }
            val code = withTimeoutOrNull(SHIELD_CODE_MS) { codes.receive() }
            if (code != null)
                finish(code, phone)?.let {
                    return it
                }
            onCode { it.copy(code = "", ready = false, wrong = code != null) }
            visible.first { it } // no new code on the TV while nobody looks at the phone
        }
    }

    private fun onCode(change: (Panel.Code) -> Panel?) = openPanel.update {
        if (it is Panel.Code) change(it) else it
    }

    private fun paired(tv: FoundTv, key: String) {
        val known = tvList.value.find { it.saved.key == key }
        known?.host = tv.host
        known?.connection?.paired()
        choose(known ?: add(tv, key))
        scope.launch(Dispatchers.IO) { save() }
        onCode { if (it.tv == tv) null else it }
    }

    /**
     * A TV that was reset has another key than before. It keeps its place, its name, its colour and its spots here, and
     * the keys for it in the spots of the others.
     */
    private fun add(tv: FoundTv, key: String): Tv {
        val reset =
            tvList.value.find {
                tv.id != null && it.saved.id == tv.id && it.connection.status.value == Status.NotPaired
            }
        val new = connect(reset?.saved?.afterReset(key, tv.host) ?: SavedTv(key, tv.name, tv.host, tv.id, freeColor()))
        synchronized(telling) {
            tvList.update { list -> if (reset == null) list + new else list.map { if (it === reset) new else it } }
            reset?.connection?.close()
            if (hasNetwork.value) new.connection.networkFound()
            if (visible.value) new.connection.show()
        }
        if (reset != null) {
            googleTvApps.removed(reset)
            tvList.value.forEach { it.saved = it.saved.withKeysMoved(from = reset.saved.key, to = key) }
            forgetApps(reset)
        }
        return new
    }

    /** The first colour that the fewest TVs have. */
    private fun freeColor() = TvHues.indices.minBy { color -> tvList.value.count { it.saved.color == color } }
}
