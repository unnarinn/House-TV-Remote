package app.houseremote

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.houseremote.protocol.CODE_LENGTH
import app.houseremote.protocol.DeviceInfo
import app.houseremote.protocol.NotPairedException
import app.houseremote.protocol.PAIRING_PORT
import app.houseremote.protocol.Pairing
import app.houseremote.protocol.REMOTE_PORT
import app.houseremote.protocol.SHIELD_APPS_PORT
import app.houseremote.protocol.ShieldApps
import app.houseremote.protocol.ShieldPass
import app.houseremote.protocol.Status
import app.houseremote.protocol.TlsLink
import app.houseremote.protocol.TooManyAttemptsException
import app.houseremote.protocol.TvApp
import app.houseremote.protocol.TvConnection
import app.houseremote.protocol.WrongTvException
import app.houseremote.protocol.keyHash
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
import kotlinx.coroutines.awaitCancellation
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
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A paired TV and its connection. */
class Tv(saved: SavedTv, val connection: TvConnection, @Volatile var host: String) {
    /** Another one takes its place when the TV gets another name or colour. */
    var saved by mutableStateOf(saved)

    val name
        get() = saved.called ?: saved.name

    /** This TV as one that can be paired with. */
    fun toPair() = FoundTv(name, host, saved.id)

    /** Only the TV itself says it, so this waits a moment for one that is not connected yet. Null if it stays away. */
    suspend fun isShield() =
        withTimeoutOrNull(WAIT_FOR_TV_MS) { connection.model.filterNotNull().first().startsWith("SHIELD") }
}

/** What is open over the remote. */
sealed interface Panel {
    /** All TVs. [problem] is what went wrong with the one that was just being paired. */
    data class Menu(val problem: Problem? = null) : Panel

    /**
     * The code that [tv] shows is being typed. It is [ready] once the TV shows it. A Shield's code [forApps] has only
     * digits.
     */
    data class Code(
        val tv: FoundTv,
        val forApps: Boolean = false,
        val code: String = "",
        val ready: Boolean = false,
        val wrong: Boolean = false,
    ) : Panel

    /** The [apps] of [tv], which are asked for with [pass] on a Shield. [failed] when it did not answer. */
    data class Apps(val tv: Tv, val apps: List<TvApp>, val pass: ShieldPass?, val failed: Boolean = false) : Panel

    /** Typing on [tv] is on. The screen changes only while the TV has a text field open. */
    data class Typing(val tv: Tv) : Panel

    /** The remotes side by side. */
    data object Cards : Panel

    /** The settings of [tv]'s remote, over the cards. */
    data class RemoteSettings(val tv: Tv) : Panel

    /** The app's own settings, or the [licences] that they lead to. */
    data class AppSettings(val licences: Boolean = false) : Panel
}

/** Whether the remotes stand side by side, also under something else. */
val Panel?.isZoomedOut
    get() = this is Panel.Cards || this is Panel.RemoteSettings || this is Panel.AppSettings

/** Why pairing with [tv] did not work. */
data class Problem(val tv: FoundTv, val tooManyAttempts: Boolean)

private const val PHONE_ID_LENGTH = 16

/** As long as a key press is kept for a TV that is not connected. */
private const val WAIT_FOR_TV_MS = 1_000L

/** How long a TV may take to confirm a code. */
private const val ANSWER_MS = 4_000L

/** A Shield takes its code no longer than this. */
private const val SHIELD_CODE_MS = 60_000L

/**
 * A TV that has not shown up by now is probably not there. A Shield was missing from a search of 9 seconds, not of 20.
 */
private const val LONG_SEARCH_MS = 20_000L

/** All paired TVs, the chosen one, the ones that can be added, and what is open over the remote. */
@OptIn(ExperimentalCoroutinesApi::class)
class Remotes(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val saved = Saved(context)
    private val hops = HopLog(context)
    private val wifi: Wifi

    private val visible = MutableStateFlow(false)
    private val tvList = MutableStateFlow<List<Tv>>(emptyList())
    private val chosen = MutableStateFlow<Tv?>(null)
    private val foundTvs = MutableStateFlow<List<FoundTv>>(emptyList())
    private val openPanel = MutableStateFlow<Panel?>(null)
    private val hasNetwork = MutableStateFlow(false)
    private val isSearchLong = MutableStateFlow(false)
    private var pairing: Job? = null
    private val codes = Channel<String>(Channel.CONFLATED)

    /** What a TV shows together with the code. */
    private val phoneName = context.getString(R.string.phone_name, Build.MODEL)

    val tvs: StateFlow<List<Tv>> = tvList.asStateFlow()
    val current: StateFlow<Tv?> = chosen.asStateFlow()
    /** Seen on this Wi-Fi, also those that are paired. */
    val found: StateFlow<List<FoundTv>> = foundTvs.asStateFlow()
    val panel: StateFlow<Panel?> = openPanel.asStateFlow()
    val hasWifi: StateFlow<Boolean> = hasNetwork.asStateFlow()
    /** Whether the search has gone on for so long that a TV would have been found. It goes on after that. */
    val hasSearchedLong: StateFlow<Boolean> = isSearchLong.asStateFlow()

    init {
        val before = saved.load()
        tvList.value = before.tvs.map(::connect)
        chosen.value = tvList.value.find { it.saved.key == before.current } ?: tvList.value.firstOrNull()
        chosen.value?.connection?.select(true)
        wifi =
            Wifi(context) { network ->
                hasNetwork.value = network != null
                if (network == null) foundTvs.value = emptyList()
                hops.add(if (network != null) "Wi-Fi found, network $network" else "Wi-Fi lost")
                for (tv in tvList.value) if (network != null) tv.connection.networkFound()
                else tv.connection.networkLost()
            }
        scope.launch { saved.identity } // making it takes a moment, so it is ready before the first pairing
        scope.launch { searchWhenNeeded() }
        scope.launch { recordWhileTvListens() }
        scope.launch { typeWhileOpen() }
    }

    /** How many of the app's screens are open. Opened again right after it was left, it has two for a moment. */
    private var screens = 0

    fun show() {
        screens++
        visible.value = true
        tvList.value.forEach { it.connection.show() }
    }

    fun hide() {
        screens--
        if (screens > 0) return
        visible.value = false
        tvList.value.forEach { it.connection.hide() }
    }

    fun choose(tv: Tv?) {
        val before = chosen.value
        if (before === tv) return
        chosen.value = tv
        before?.connection?.select(false)
        tv?.connection?.select(true)
        scope.launch(Dispatchers.IO) { save() }
    }

    /**
     * One at a time, so that what is written last is the newest. On a phone without free storage nothing is written,
     * and a change lasts until the app is closed.
     */
    @Synchronized
    private fun save() {
        try {
            saved.save(SavedTvs(tvList.value.map { it.saved.copy(host = it.host) }, chosen.value?.saved?.key))
        } catch (e: IOException) {
            hops.add("Not saved: ${e.javaClass.simpleName}")
        }
    }

    private fun connect(tv: SavedTv): Tv {
        lateinit var made: Tv
        val connection =
            TvConnection(
                scope,
                now = SystemClock::elapsedRealtime,
                log = { hops.add("TV ${tvList.value.indexOf(made) + 1}: $it") },
            ) {
                val host = made.host
                try {
                    TlsLink.open(
                        wifi.socket(),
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
        made = Tv(tv, connection, tv.host)
        return made
    }

    /** The microphone is on only while the TV on screen listens. */
    private suspend fun recordWhileTvListens() =
        chosen
            .flatMapLatest { tv ->
                tv?.connection?.listening?.map { listens -> tv.connection.takeIf { listens } } ?: flowOf(null)
            }
            .collectLatest { connection ->
                if (connection == null) return@collectLatest
                microphone(context).collect(connection::say)
                connection.voiceOver()
            }

    /** Typing is on only while its panel is open, which closes together with the text field on the TV. */
    private suspend fun typeWhileOpen() =
        openPanel
            .map { (it as? Panel.Typing)?.tv }
            .distinctUntilChanged()
            .collectLatest { tv ->
                if (tv == null) return@collectLatest
                tv.connection.typing(true)
                try {
                    tv.connection.field.dropWhile { it == null }.first { it == null }
                    openPanel.compareAndSet(Panel.Typing(tv), null)
                } finally {
                    tv.connection.typing(false)
                }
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
                    search(context).collect(::found)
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

    fun openTyping() {
        chosen.value?.let { openPanel.value = Panel.Typing(it) }
    }

    /** Goes one step back: from what lies over the cards to the cards, and from anything else to the remote. */
    fun closePanel() {
        pairing?.cancel()
        openPanel.update { panel ->
            when {
                panel is Panel.AppSettings && panel.licences -> Panel.AppSettings()
                panel is Panel.AppSettings || panel is Panel.RemoteSettings -> Panel.Cards
                else -> null
            }
        }
    }

    /** Shows the remotes side by side, with [tv]'s in the middle. */
    fun zoomOut(tv: Tv) {
        choose(tv)
        openPanel.value = Panel.Cards
    }

    fun openRemoteSettings() {
        chosen.value?.let { openPanel.value = Panel.RemoteSettings(it) }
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
        choose(tvList.value.run { getOrNull(place) ?: lastOrNull() })
        openPanel.value = if (tvList.value.isEmpty()) null else Panel.Cards
        tv.connection.close()
        scope.launch(Dispatchers.IO) {
            save()
            saved.forgetApps(tv.saved)
        }
    }

    fun type(letter: Char) = openPanel.update { panel ->
        if (panel !is Panel.Code || !panel.ready || panel.code.length == CODE_LENGTH) return@update panel
        panel.copy(code = panel.code + letter, wrong = false).also {
            if (it.code.length == CODE_LENGTH) codes.trySend(it.code)
        }
    }

    fun erase() = onCode { if (it.code.length < CODE_LENGTH) it.copy(code = it.code.dropLast(1)) else it }

    fun pair(tv: FoundTv) {
        openPanel.value = Panel.Code(tv)
        pairing?.cancel()
        pairing =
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
                    ensureActive()
                    onCode {
                        if (it.tv != tv) it
                        else Panel.Menu(Problem(tv, tooManyAttempts = e is TooManyAttemptsException))
                    }
                }
            }
    }

    /** Opens the apps of the TV on screen, on the phone. A Shield says itself which ones it has. */
    fun openApps() {
        val tv = chosen.value ?: return
        val under = openPanel.value
        pairing?.cancel()
        pairing =
            scope.launch(Dispatchers.IO) {
                val known = saved.apps(tv.saved)
                val isShield = known != null || (tv.isShield() ?: return@launch)
                if (chosen.value !== tv || openPanel.value != under) return@launch // something else was touched
                if (!isShield) {
                    openPanel.value = Panel.Apps(tv, WellKnownApps, pass = null)
                    return@launch
                }
                val before = Panel.Apps(tv, known?.apps.orEmpty(), known?.pass)
                openPanel.value = if (known != null) before else Panel.Code(tv.toPair(), forApps = true)
                onShield(before) { pass ->
                    val apps = list()
                    saved.save(tv.saved, SavedApps(pass, apps))
                    follow(Panel.Apps(tv, apps, pass), tv)
                }
            }
    }

    /** Opens [app] on the TV whose apps are shown. */
    fun start(app: TvApp) {
        val panel = openPanel.value as? Panel.Apps ?: return
        closePanel()
        if (panel.pass == null) {
            panel.tv.connection.openApp(app.id)
        } else {
            pairing =
                scope.launch(Dispatchers.IO) {
                    onShield(panel) {
                        start(app.id)
                        onCode { null }
                    }
                }
        }
    }

    /**
     * Opens [panel] where another one about the apps of [tv] is or was. Ends the coroutine that wanted to when its user
     * has gone on to something else.
     */
    private suspend fun follow(panel: Panel, tv: Tv) {
        currentCoroutineContext().ensureActive()
        val now = openPanel.value
        if (chosen.value !== tv || !(now == null || now is Panel.Apps || now is Panel.Code))
            throw CancellationException("something else is open")
        openPanel.value = panel
    }

    /** Does [work] on the Shield of [panel]. When it does not know this phone, a code has to be typed first. */
    private suspend fun onShield(panel: Panel.Apps, work: suspend ShieldApps.(ShieldPass) -> Unit) {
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
                            val new = shield.newPass(panel.tv)
                            saved.save(panel.tv.saved, SavedApps(new, panel.apps))
                            pass = new
                        }
                        isLetIn -> {
                            shield.work(known)
                            isDone = true
                        }
                        else -> pass = null
                    }
                }
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            hops.add("Apps of a Shield: ${e.javaClass.simpleName}")
            follow(panel.copy(pass = pass ?: panel.pass, failed = true), panel.tv)
        }
    }

    private suspend fun ShieldApps.newPass(tv: Tv): ShieldPass {
        follow(Panel.Code(tv.toPair(), forApps = true), tv)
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
        openPanel.value = null
    }

    /** A TV that was reset has another key than before. It keeps its place, its name and its colour here. */
    private fun add(tv: FoundTv, key: String): Tv {
        val reset =
            tvList.value.find {
                tv.id != null && it.saved.id == tv.id && it.connection.status.value == Status.NotPaired
            }
        val new =
            connect(
                reset?.saved?.copy(key = key, host = tv.host) ?: SavedTv(key, tv.name, tv.host, tv.id, freeColor()),
            )
        tvList.update { list -> if (reset == null) list + new else list.map { if (it === reset) new else it } }
        if (reset != null) {
            reset.connection.close()
            saved.forgetApps(reset.saved)
        }
        if (hasNetwork.value) new.connection.networkFound()
        if (visible.value) new.connection.show()
        return new
    }

    /** The first colour that the fewest TVs have. */
    private fun freeColor() = TvHues.indices.minBy { color -> tvList.value.count { it.saved.color == color } }

    private companion object {
        val aboutThisPhone =
            DeviceInfo(
                model = Build.MODEL,
                vendor = Build.MANUFACTURER,
                os = 1,
                os_version = Build.VERSION.RELEASE,
                app = "app.houseremote",
                app_version = "1",
            )
    }
}

/** Only closing a socket stops a blocked read, so cancelling does that. */
private suspend fun <S : AutoCloseable, T> S.useUntilCancelled(work: suspend CoroutineScope.(S) -> T): T =
    coroutineScope {
        val hangUp =
            launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    close()
                }
            }
        try {
            work(this@useUntilCancelled)
        } finally {
            hangUp.cancel()
        }
    }
