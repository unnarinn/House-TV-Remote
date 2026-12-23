package com.trustyremote

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.trustyremote.protocol.DeviceInfo
import com.trustyremote.protocol.PAIRING_PORT
import com.trustyremote.protocol.Pairing
import com.trustyremote.protocol.REMOTE_PORT
import com.trustyremote.protocol.Status
import com.trustyremote.protocol.TlsLink
import com.trustyremote.protocol.TooManyAttemptsException
import com.trustyremote.protocol.TvConnection
import java.io.IOException
import java.net.InetSocketAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** A paired TV and its connection. */
class Tv(val saved: SavedTv, val connection: TvConnection, @Volatile var host: String) {
    val name
        get() = saved.name
}

/** Adding a TV, step by step. */
sealed interface Adding {
    data class Choosing(val found: List<FoundTv> = emptyList(), val problem: Problem? = null) : Adding

    data class Typing(val tv: FoundTv, val code: String = "", val ready: Boolean = false, val wrong: Boolean = false) :
        Adding
}

/** Why pairing with [tv] did not work. */
data class Problem(val tv: String, val tooManyAttempts: Boolean)

const val CODE_LENGTH = 6

/** All paired TVs, the chosen one, and adding a new one. */
@OptIn(ExperimentalCoroutinesApi::class)
class Remotes(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val saved = Saved(context)
    private val hops = HopLog(context)
    private val wifi: Wifi

    private val visible = MutableStateFlow(false)
    private val tvList = MutableStateFlow<List<Tv>>(emptyList())
    private val chosen = MutableStateFlow<Tv?>(null)
    private val addingStep = MutableStateFlow<Adding?>(null)
    private var pairing: Job? = null
    private val codes = Channel<String>(Channel.CONFLATED)

    @Volatile private var online = false

    val tvs: StateFlow<List<Tv>> = tvList.asStateFlow()
    val current: StateFlow<Tv?> = chosen.asStateFlow()
    val adding: StateFlow<Adding?> = addingStep.asStateFlow()

    init {
        val before = saved.load()
        tvList.value = before.tvs.map(::connect)
        choose(tvList.value.find { it.saved.key == before.current } ?: tvList.value.firstOrNull())
        wifi =
            Wifi(context) { network ->
                online = network != null
                hops.add(if (network != null) "Wi-Fi found, network $network" else "Wi-Fi lost")
                for (tv in tvList.value) if (network != null) tv.connection.networkFound()
                else tv.connection.networkLost()
            }
        scope.launch { saved.identity } // making it takes a moment, so it is ready before the first pairing
        scope.launch { searchWhenNeeded() }
    }

    fun show() {
        visible.value = true
        tvList.value.forEach { it.connection.show() }
    }

    fun hide() {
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

    private fun save() =
        saved.save(SavedTvs(tvList.value.map { it.saved.copy(host = it.host) }, chosen.value?.saved?.key))

    private fun connect(tv: SavedTv): Tv {
        lateinit var made: Tv
        val connection =
            TvConnection(
                scope,
                now = SystemClock::elapsedRealtime,
                log = { hops.add("TV ${tvList.value.indexOf(made) + 1}: $it") },
            ) {
                TlsLink.open(
                    wifi.socket(),
                    InetSocketAddress(made.host, REMOTE_PORT),
                    saved.identity,
                    tv.key,
                    aboutThisPhone,
                )
            }
        made = Tv(tv, connection, tv.host)
        return made
    }

    /** Looks for TVs while one is being added, and while a paired one cannot be reached: its address may be new. */
    private suspend fun searchWhenNeeded() {
        val somethingMissing = tvList.flatMapLatest { list ->
            if (list.isEmpty()) flowOf(false)
            else combine(list.map { it.connection.status }) { states -> states.any { it == Status.Reconnecting } }
        }
        combine(visible, addingStep, somethingMissing) { visible, step, missing ->
                visible && (step is Adding.Choosing || missing)
            }
            .distinctUntilChanged()
            .collectLatest { needed -> if (needed) search(context).collect(::found) }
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
        addingStep.update { step ->
            if (step is Adding.Choosing) step.copy(found = step.found.filterNot { it.isSame(tv.name, tv.id) } + tv)
            else step
        }
    }

    fun startAdding() {
        pairing?.cancel()
        addingStep.value = Adding.Choosing()
    }

    fun stopAdding() {
        pairing?.cancel()
        addingStep.value = null
    }

    fun type(letter: Char) = addingStep.update { step ->
        if (step !is Adding.Typing || !step.ready || step.code.length == CODE_LENGTH) return@update step
        step.copy(code = step.code + letter, wrong = false).also {
            if (it.code.length == CODE_LENGTH) codes.trySend(it.code)
        }
    }

    fun erase() = addingStep.update { step ->
        if (step is Adding.Typing && step.code.length < CODE_LENGTH) step.copy(code = step.code.dropLast(1)) else step
    }

    fun pair(tv: FoundTv) {
        addingStep.value = Adding.Typing(tv)
        pairing?.cancel()
        pairing =
            scope.launch(Dispatchers.IO) {
                try {
                    Pairing(saved.identity, context.getString(R.string.phone_name, Build.MODEL), wifi.socket()).use {
                        session ->
                        // Only closing the socket stops a blocked read, so cancelling has to do that.
                        val hangUp =
                            launch(start = CoroutineStart.UNDISPATCHED) {
                                try {
                                    awaitCancellation()
                                } finally {
                                    session.close()
                                }
                            }
                        session.start(InetSocketAddress(tv.host, PAIRING_PORT))
                        codes.tryReceive() // forgets a code typed for an earlier TV
                        onTyping { it.copy(ready = true) }
                        var key = session.finish(codes.receive())
                        while (key == null) {
                            onTyping { it.copy(code = "", wrong = true) }
                            key = session.finish(codes.receive())
                        }
                        hangUp.cancel()
                        paired(SavedTv(key, tv.name, tv.host, tv.id))
                    }
                } catch (e: IOException) {
                    ensureActive()
                    addingStep.update { step ->
                        if ((step as? Adding.Typing)?.tv != tv) step
                        else
                            Adding.Choosing(problem = Problem(tv.name, tooManyAttempts = e is TooManyAttemptsException))
                    }
                }
            }
    }

    private fun onTyping(change: (Adding.Typing) -> Adding) = addingStep.update {
        if (it is Adding.Typing) change(it) else it
    }

    private fun paired(tv: SavedTv) {
        val known = tvList.value.find { it.saved.key == tv.key }
        val added = known ?: connect(tv).also { new -> tvList.update { it + new } }
        added.host = tv.host
        if (known == null) {
            if (online) added.connection.networkFound()
            if (visible.value) added.connection.show()
        } else {
            added.connection.paired()
        }
        choose(added)
        scope.launch(Dispatchers.IO) { save() }
        addingStep.value = null
    }

    private companion object {
        val aboutThisPhone =
            DeviceInfo(
                model = Build.MODEL,
                vendor = Build.MANUFACTURER,
                os = 1,
                os_version = Build.VERSION.RELEASE,
                app = "com.trustyremote",
                app_version = "1",
            )
    }
}
