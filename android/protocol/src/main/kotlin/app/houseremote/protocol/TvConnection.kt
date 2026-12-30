package app.houseremote.protocol

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

// Android's KeyEvent.KEYCODE_* values, written out because this module has no Android dependency.
private const val VOLUME_UP_KEY = 24
private const val VOLUME_DOWN_KEY = 25
private const val POWER_KEY = 26
private const val ENTER_KEY = 66
private const val MUTE_KEY = 164

/** Does nothing on a TV, except that a new key stops the repeating of an old one. */
private const val F12_KEY = 142

private const val VOLUME_STEP_MS = 250L

/**
 * How long a TV may go on repeating a held key after it last heard the phone. An emulated TV gave up a silent
 * connection after 19.5 s, and the rest is margin.
 */
private const val REPEATS_MS = 25_000L

// Starting values. Change one only with a measurement.
private const val ATTEMPT_MS = 4_000L
private const val QUIET_MS = 7_000L
private const val DEAD_MS = 12_000L
private const val STABLE_MS = 5_000L
private const val SHOW_TROUBLE_MS = 1_000L
/** How long a key press is kept for a TV that is not connected. */
const val KEEP_KEY_MS = 1_000L
private const val KEEP_KEYS = 5

/** Longer, because the page of House TV Apps is asked for right after a refusal, when many TVs hang up. */
private const val KEEP_PAGE_MS = 5_000L

// Android 16 cuts the connections of an app about 5 s after it is left. This says goodbye to the TV before that.
private const val HIDDEN_MS = 4_000L

/** How long House TV Apps keeps its port open. */
private const val LIST_MS = 10_000L

private val RETRY_SELECTED_MS = listOf(0L, 250L, 500L, 1_000L, 2_000L, 5_000L)
private val RETRY_OTHER_MS = listOf(0L, 250L, 500L, 30_000L)

/** What the screen says about a TV. */
enum class Status {
    Connected,
    Off,
    Reconnecting,

    /** The phone itself has none, so nothing can be tried. */
    NoWifi,
    NotPaired,
}

/** One step of the volume. */
class VolumeStep(val louder: Boolean)

/**
 * The only owner of one TV's connection: nothing else opens, replaces or closes it.
 *
 * Everything runs one at a time in the order it was posted. Every attempt has a number, and an answer with an old
 * number is dropped, so a slow old attempt can never replace a newer one. A key press that was sent is never sent
 * again.
 *
 * [now] has to keep counting while the phone sleeps. [onApp] is told the package name of the app on the TV's screen
 * when the TV becomes the selected one, and of each new app while it is. [onRefused] is told the package name of an app
 * that did not take its link, which for [openAppByHouseTvApps] and [openPictureSettings] is [HOUSE_TV_APPS]. [open]
 * returns a link that is ready for keys.
 */
class TvConnection(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val log: (String) -> Unit = {},
    private val onApp: (String) -> Unit = {},
    private val onRefused: (String) -> Unit = {},
    private val open: suspend () -> Link,
) {
    /** Where the connection stands. Only [Ready] and [Suspect] have a [link]. */
    private enum class Phase {
        /**
         * The app has not been shown yet or has been out of sight for a while, or the TV was removed. Nothing is tried.
         */
        Idle,

        /** An attempt is running. */
        Connecting,

        /** The TV takes keys. */
        Ready,

        /** The link is silent. An attempt to replace it is running, or [retry] starts the next one. */
        Suspect,

        /** No attempt is running. [retry] starts the next one, or the phone has no network. */
        Waiting,

        /**
         * The TV refused this phone twice in a row. Nothing is tried until it is paired, has a new address, or the app
         * comes back after it was out of sight for a while.
         */
        NotPaired,
    }

    /** Asked for twice while nothing seems to happen, these are meant once. */
    private enum class Once {
        Power,
        Mute,
        Voice,
        App,
        Enter,
    }

    /** What could not be sent yet. It is dropped at [end]. [send] is false when it has to wait longer. */
    private class Held(val once: Once?, val end: Long, val send: () -> Boolean)

    /** One asking for the apps. The random key in its [link] tells which one a refusal belongs to. */
    private class Question(val link: String) {
        val sentOver = CompletableDeferred<Link>()

        /** Null when what came was not the whole list. */
        val end = CompletableDeferred<Listing?>()
    }

    private val events = Channel<() -> Unit>(Channel.UNLIMITED)
    private val shown = MutableStateFlow(Status.Connected)

    /** Trouble shorter than a second is not shown, so this starts as Connected. Presses made during it are kept. */
    val status: StateFlow<Status> = shown.asStateFlow()

    private val reached = MutableStateFlow(false)

    /** Whether the TV can be reached right now, also with its screen off. [status] shows trouble a second later. */
    val isReached: StateFlow<Boolean> = reached.asStateFlow()

    private val loudness = MutableStateFlow<Volume?>(null)
    val volume: StateFlow<Volume?> = loudness.asStateFlow()

    private val lastStep = MutableStateFlow<VolumeStep?>(null)

    /** The newest step of the volume, or null when it was not sent. Every step is a new object. */
    val volumeStep: StateFlow<VolumeStep?> = lastStep.asStateFlow()

    private val hearing = MutableStateFlow(false)

    /** True while the TV listens. What the microphone hears then goes to [say]. */
    val listening: StateFlow<Boolean> = hearing.asStateFlow()

    private val openField = MutableStateFlow<TvField?>(null)

    /**
     * The text field that is open on the TV, when that is the one on screen. It changes when the TV itself changes the
     * text, and not when [write] does.
     */
    val field: StateFlow<TvField?> = openField.asStateFlow()

    private val keyboardUp = MutableStateFlow(false)

    /**
     * Whether the phone's keyboard belongs on the screen. It comes and goes with the one of the TV, because the TV is
     * already in a field when somebody only passes it. [showKeyboard] changes it too.
     */
    val wantsKeyboard: StateFlow<Boolean> = keyboardUp.asStateFlow()

    private val ownModel = MutableStateFlow<String?>(null)

    /** Such as "SHIELD Android TV". Null until the TV has been connected. */
    val model: StateFlow<String?> = ownModel.asStateFlow()

    private val appOnScreen = MutableStateFlow<String?>(null)

    /** The last app that the TV named over this link. It names one only when that has changed. */
    private var namedApp: String? = null

    /**
     * The package name of the app on the TV's screen. Null until the TV has named it, which only the selected one does,
     * and while the TV is not heard, because it may be another one by then.
     */
    val onScreen: StateFlow<String?> = appOnScreen.asStateFlow()

    private var phase = Phase.Idle
    private var online = false
    private var selected = false

    private var link: Link? = null
    private var linkNumber = 0
    private var linkSince = 0L
    private var lastAlive = 0L
    private var screenOn: Boolean? = null
    private var keyDown: Int? = null

    /**
     * The TV repeats a held key by itself, and the phone does not know whether the release arrived before the link
     * broke. The TV may go on until this time, so every link that opens before then starts by stopping the key.
     */
    private var mayRepeatUntil = 0L

    /**
     * True from a refused link until the TV speaks again. Many TVs hang up right after a refusal, and what is sent
     * until then is lost.
     */
    private var mayHangUp = false

    /** The newest time the TV was made to listen. Each has its own number, counting down from -1. */
    private var session = 0

    /** The text on the TV as far as this phone knows. */
    private var onTv = ""

    /** The text of [field] with everything that was typed in it. */
    @Volatile
    var typed = ""
        private set

    /** Which state of the field that text is. Null until the TV has said it over this link. */
    private var counter: Int? = null

    private var attempt = 0
    private var attemptJob: Job? = null
    private var retries = 0
    private var rejections = 0
    private val held = ArrayDeque<Held>()

    private val questions = mutableListOf<Question>()

    private val hidden = Timer {
        disconnect()
        fieldClosed()
        become(Phase.Idle)
    }
    private val retry = Timer { connect() }
    private val quiet = Timer { suspect() }
    private val dead = Timer { drop() }
    private val trouble = Timer { showTrouble() }
    private val volumePace = Timer {
        isStepDue = true
        goOnWithVolume()
    }

    /** The volume key that is held. */
    private var heldVolume: Int? = null
    private var isStepDue = false

    /** Whether the TV has said nothing yet about being on since the last step up. */
    private var awaitsAnswer = false

    init {
        scope.launch {
            for (event in events) event()
            // The loop ends when the TV is removed.
            hidden.stop()
            disconnect()
            become(Phase.Idle)
        }
    }

    fun show() = post {
        hidden.stop()
        if (phase == Phase.Idle) {
            retries = 0
            connect()
        } else {
            checkSilence()
            hurry()
        }
    }

    fun hide() = post {
        letGo()
        hidden.start(HIDDEN_MS)
    }

    /** For good, when the TV is removed from the app. What is asked for after this is not done. */
    fun close() {
        events.close()
    }

    /**
     * The TV on screen is retried more eagerly than the others, because constant retries can wake a sleeping TV. It is
     * also the only one that tells about its text fields, because some TVs keep their own keyboard away meanwhile.
     */
    fun select(on: Boolean) = post {
        checkSilence()
        selected = on
        link?.setTyping(on)
        if (phase == Phase.Ready) alive()
        if (on) return@post hurry()
        namedApp = null
        publish()
        fieldClosed()
        // The finger's release will go to the other TV, so this one is told now.
        if (phase == Phase.Ready) release()
        letGo()
    }

    /** Nothing goes on by itself on a TV that is not in the user's hand. */
    private fun letGo() {
        letVolumeGo()
        forget(Once.Voice)
        stopVoice()
    }

    fun networkLost() = post {
        online = false
        if (shown.value == Status.Reconnecting) showTrouble()
        if (phase != Phase.Idle && phase != Phase.NotPaired) {
            disconnect()
            become(Phase.Waiting)
        }
    }

    /** A new network: a link over the old one is worthless even if it has not failed yet. */
    fun networkFound() = post {
        online = true
        if (shown.value == Status.NoWifi) showTrouble()
        if (phase != Phase.Idle && phase != Phase.NotPaired) {
            disconnect()
            retries = 0
            connect()
        }
    }

    /** Tries to reach the TV now, if it cannot be reached. */
    fun reach() = post {
        checkSilence()
        hurry()
    }

    fun addressFound() = post { if (phase != Phase.Idle && phase != Phase.Ready) connect() }

    fun paired() = post {
        rejections = 0
        if (phase == Phase.NotPaired) connect() else hurry()
    }

    fun press(keyCode: Int, press: Press) = post {
        checkSilence()
        when {
            keyCode == VOLUME_UP_KEY || keyCode == VOLUME_DOWN_KEY -> pressVolume(keyCode, press)
            phase == Phase.Ready -> send(keyCode, press)
            press != Press.Tap -> {} // only a tap is kept
            keyCode == POWER_KEY -> holdPower()
            else -> hold(Once.Mute.takeIf { keyCode == MUTE_KEY }) { send(keyCode, Press.Tap) }
        }
    }

    /** Opens the app with the package name [id] by its own link. Does nothing when that is not in [appLinks]. */
    fun openApp(id: String) {
        val link = appLinks[id] ?: return
        openBy(OpenLink(link, id, store_if_missing = true))
    }

    /** Has House TV Apps open the app with the package name [id], which may be any app on the TV. */
    fun openAppByHouseTvApps(id: String) = openBy(OpenLink(OPEN_APP_LINK + id))

    /** Has House TV Apps open the settings of the TV for its picture. */
    fun openPictureSettings() = openBy(OpenLink(PICTURE_SETTINGS_LINK))

    /** Opens the page of House TV Apps in the Play Store of the TV. */
    fun openHouseTvAppsPage() = openBy(houseTvAppsPage, KEEP_PAGE_MS)

    private fun openBy(link: OpenLink, keepMs: Long = KEEP_KEY_MS) = post {
        checkSilence()
        if (takesLinks()) send(link) else hold(Once.App, keepMs) { send(link) }
    }

    private fun takesLinks() = phase == Phase.Ready && !mayHangUp

    /**
     * Asks House TV Apps which apps a Google TV has. This takes up to 10 s, or twice as long when something else than
     * the list came first, and 1 s when the TV is not connected. Cancelling gives up at once. Everything else goes on
     * meanwhile, also another call of this.
     */
    suspend fun listApps(): Listing = askForApps() ?: askForApps() ?: Listing.NoAnswer

    /** Null when what came was not the whole list: the connection broke halfway, or another program has the port. */
    private suspend fun askForApps(): Listing? = coroutineScope {
        val asked = ListApps()
        val question = Question(asked.link)
        post { ask(question) }
        launch {
            val link = withTimeoutOrNull(KEEP_KEY_MS) { question.sentOver.await() }
            if (link != null) {
                launch { question.end.complete(link.pickUp(asked)?.let { Listing.Apps(it) }) }
                delay(LIST_MS)
            }
            question.end.complete(Listing.NoAnswer)
        }
        try {
            question.end.await()
        } finally {
            post { questions -= question }
            coroutineContext.cancelChildren()
        }
    }

    private fun ask(question: Question) {
        checkSilence()
        questions += question
        if (takesLinks()) send(question) else hold { if (question in questions) send(question) }
    }

    private fun send(question: Question) {
        val current = link ?: return
        send(OpenLink(question.link))
        question.sentOver.complete(current)
    }

    private fun refused(what: OpenLink) {
        mayHangUp = true
        link?.askWhetherOn() // a TV that does not hang up speaks again because of this
        val question = questions.find { it.link == what.link }
        when {
            question != null -> question.end.complete(Listing.Missing)
            what.link.startsWith(OPEN_APP_LINK) || what.link == PICTURE_SETTINGS_LINK -> onRefused(HOUSE_TV_APPS)
            what.handler in appLinks -> onRefused(what.handler)
        }
    }

    /**
     * One of the phone's volume buttons is down. Android says so again and again while it is held, counted by [repeat],
     * but the connection has a pace of its own.
     */
    fun volumeButton(keyCode: Int, repeat: Int) {
        if (repeat == 0) press(keyCode, Press.Tap)
        if (repeat == 1) press(keyCode, Press.Down)
    }

    /**
     * Volume is sent as single steps, never as "down" and "up". Between those two the TV repeats the key by itself, and
     * if the phone vanishes from the Wi-Fi in between, the TV reaches full volume within a second. A held key goes on
     * step by step until it is let go.
     */
    private fun pressVolume(keyCode: Int, press: Press) {
        letVolumeGo()
        when (press) {
            Press.Tap -> stepVolume(keyCode)
            Press.Down -> {
                heldVolume = keyCode
                isStepDue = true
                goOnWithVolume()
            }
            Press.Up -> {}
        }
    }

    /**
     * Louder waits until the TV has answered the step before. What is sent while the Wi-Fi stalls arrives all at once
     * when it is back, and so that is never more than one step.
     */
    private fun goOnWithVolume() {
        val keyCode = heldVolume ?: return
        val louder = keyCode == VOLUME_UP_KEY
        if (!isStepDue || (louder && awaitsAnswer)) return
        isStepDue = false
        val isSent = stepVolume(keyCode)
        if (isSent || !louder) volumePace.start(VOLUME_STEP_MS) else letVolumeGo()
    }

    private fun letVolumeGo() {
        volumePace.stop()
        heldVolume = null
    }

    /**
     * True when it was sent. Louder is only ever sent at once and to a TV that is on, so that it can never come as a
     * surprise.
     */
    private fun stepVolume(keyCode: Int): Boolean {
        val louder = keyCode == VOLUME_UP_KEY
        val canSend = phase == Phase.Ready && (!louder || screenOn == true)
        lastStep.value = if (canSend) VolumeStep(louder) else null
        when {
            canSend -> send(keyCode, Press.Tap)
            louder -> hurry()
            else -> hold { stepVolume(keyCode) }
        }
        if (canSend && louder) {
            link?.askWhetherOn()
            awaitsAnswer = true
        }
        return canSend
    }

    /** Makes the TV listen, or stop listening. It also stops by itself when it has heard a sentence. */
    fun voice() = post {
        checkSilence()
        when {
            hearing.value -> stopVoice()
            forget(Once.Voice) -> {} // touched again before the TV could listen
            phase == Phase.Ready -> startVoice()
            else -> hold(Once.Voice, send = ::startVoice)
        }
    }

    private fun startVoice() {
        val link = link?.takeIf { it.canListen } ?: return
        link.startVoice(--session)
        hearing.value = true
        alive()
        log("voice $session: started")
    }

    fun say(samples: ByteArray) = post {
        if (hearing.value) {
            link?.sendVoice(samples)
            alive()
        }
    }

    fun voiceOver() = post { stopVoice() }

    private fun stopVoice(byTv: Boolean = false) {
        if (!hearing.value) return
        hearing.value = false
        link?.stopVoice(session.takeUnless { byTv })
        log("voice $session: ended by the ${if (byTv) "TV" else "phone"}")
    }

    /** Only while a field is open. */
    fun showKeyboard(on: Boolean) = post { moveKeyboard(on) }

    private fun moveKeyboard(isUp: Boolean) {
        keyboardUp.value = isUp && openField.value != null
    }

    private fun fieldClosed() {
        openField.value = null
        keyboardUp.value = false
    }

    /** Makes [text] the text of [field], also after a break when the TV is still in the same field. */
    fun write(field: TvField, text: String) = post {
        checkSilence()
        if (field === openField.value) {
            typed = text
            sendTyped()
        }
    }

    /** Does what the field asks for, such as to search, and presses the key only when it asks for nothing. */
    fun enter(field: TvField) = post {
        checkSilence()
        if (!enterNow(field)) holdUntil(Once.Enter) { enterNow(field) }
    }

    /** False until the TV has said over this link that it is still in the same field. */
    private fun enterNow(field: TvField): Boolean {
        if (field !== openField.value) return true // it closed, so there is nothing to enter
        val counter = counter
        if (phase != Phase.Ready || counter == null) return false
        if (field.action == 0) send(ENTER_KEY, Press.Tap) else link?.enter(field.id, counter, field.action)
        alive()
        return true
    }

    private fun sendTyped() {
        val field = openField.value ?: return
        val counter = counter ?: return
        if (phase != Phase.Ready || typed == onTv) return
        link?.write(field.id, counter, change(onTv, typed))
        onTv = typed
        alive()
    }

    /**
     * The TV may say the same field again. Over a new link the text of the phone goes before that of the TV, because
     * letters that were sent just before the old link broke may never have arrived.
     */
    private fun fieldOpened(field: TvField?) {
        val isFirstOverLink = counter == null
        val isSame =
            field != null && field.copy(counter = 0, text = "") == openField.value?.copy(counter = 0, text = "")
        counter = field?.counter
        if (isSame && (isFirstOverLink || field.text == onTv)) {
            onTv = field.text
            sendTyped()
        } else {
            onTv = field?.text.orEmpty()
            typed = onTv
            if (field != null) openField.value = field else fieldClosed()
        }
        sendHeld()
    }

    /** What the TV does with the text itself goes before what was typed meanwhile, which the TV then ignores. */
    private fun textChanged(newCounter: Int, text: String, byPhone: Boolean) {
        counter = newCounter
        if (byPhone || text == onTv) return
        onTv = text
        typed = text
        openField.value = openField.value?.copy(counter = newCounter, text = text)
    }

    /**
     * Without a connection the TV may have heard an earlier press, so this is only sent when the TV is not yet as
     * asked. What it said long ago tells nothing about that.
     */
    private fun holdPower() {
        val wantOn = screenOn?.takeIf { now() - lastAlive < DEAD_MS }?.not()
        hold(Once.Power) { if (wantOn == null || wantOn != screenOn) send(POWER_KEY, Press.Tap) }
    }

    private fun send(keyCode: Int, press: Press) {
        when (press) {
            Press.Up -> {
                if (keyDown != keyCode) return
                keyDown = null
            }
            Press.Down -> {
                release()
                keyDown = keyCode
            }
            Press.Tap -> {} // another finger may still hold a key
        }
        link?.send(keyCode, press)
        alive()
    }

    private fun send(what: OpenLink) {
        link?.open(what)
        alive()
    }

    /** Without its release, the TV would go on repeating a held key. */
    private fun release() {
        keyDown?.let { send(it, Press.Up) }
    }

    /** Sends it as soon as the TV can take it, if that is within [keepMs]. */
    private fun hold(once: Once? = null, keepMs: Long = KEEP_KEY_MS, send: () -> Unit) =
        holdUntil(once, keepMs) {
            send()
            true
        }

    private fun holdUntil(once: Once?, keepMs: Long = KEEP_KEY_MS, send: () -> Boolean) {
        forget(once)
        if (held.size < KEEP_KEYS) held += Held(once, now() + keepMs, send)
        hurry()
    }

    /** Also forgets everything that is too old. True when [once] was still waiting. */
    private fun forget(once: Once?): Boolean {
        held.removeAll { now() >= it.end }
        return once != null && held.removeAll { it.once == once }
    }

    /** Tries now what would have been tried after a wait. */
    private fun hurry() {
        if (attemptJob == null && (phase == Phase.Waiting || phase == Phase.Suspect)) {
            retries = 0
            connect()
        }
    }

    private fun connect() {
        retry.stop()
        cancelAttempt()
        if (link == null) become(if (online) Phase.Connecting else Phase.Waiting)
        if (!online) return
        val number = attempt
        attemptJob = scope.launch {
            var fresh: Link? = null
            try {
                withTimeout(ATTEMPT_MS) { fresh = open() }
                fresh?.let {
                    val posted = events.trySend { if (number == attempt) opened(number, it) else it.close() }
                    if (posted.isFailure) it.close() // the TV was removed meanwhile
                }
            } catch (_: TimeoutCancellationException) {
                fresh?.close()
                post { if (number == attempt) failed(rejected = false) }
            } catch (e: CancellationException) {
                fresh?.close()
                throw e
            } catch (e: Exception) {
                post { if (number == attempt) failed(rejected = e is NotPairedException) }
            }
        }
    }

    private fun cancelAttempt() {
        attempt++
        attemptJob?.cancel()
        attemptJob = null
    }

    private fun opened(number: Int, fresh: Link) {
        val old = link
        attemptJob = null
        link = fresh
        linkNumber = number
        linkSince = now()
        rejections = 0
        screenOn = fresh.screenOn
        fresh.volume?.let { loudness.value = it }
        mayHangUp = false
        awaitsAnswer = false
        if (ownModel.value == null) log("is a ${fresh.model}")
        ownModel.value = fresh.model
        namedApp = null
        dead.stop()
        become(Phase.Ready)
        fresh.listen(
            object : LinkListener {
                override fun heard(screenOn: Boolean?, volume: Volume?) = post {
                    if (isCurrent()) spoke(screenOn, volume)
                }

                override fun voiceEnded(session: Int?) = post {
                    if (isCurrent() && (session ?: this@TvConnection.session) == this@TvConnection.session) {
                        stopVoice(byTv = true)
                    }
                }

                override fun fieldOpened(field: TvField?) = post {
                    if (isCurrent() && selected) this@TvConnection.fieldOpened(field)
                }

                override fun appShown(app: String) = post {
                    if (!isCurrent() || !selected) return@post
                    namedApp = app
                    publish()
                    onApp(app)
                }

                override fun keyboardMoved(isUp: Boolean) = post { if (isCurrent()) moveKeyboard(isUp) }

                override fun textChanged(counter: Int, text: String, byPhone: Boolean) = post {
                    if (isCurrent() && selected) this@TvConnection.textChanged(counter, text, byPhone)
                }

                override fun refused(link: OpenLink) = post { if (isCurrent()) this@TvConnection.refused(link) }

                override fun closed() = post { if (isCurrent()) lost() }

                private fun isCurrent() = link != null && linkNumber == number
            },
        )
        old?.close()
        // The TV takes no release over this link for a key that was down on an older one. Another key stops it.
        keyDown = null
        if (now() < mayRepeatUntil) send(F12_KEY, Press.Tap)
        counter = null
        if (selected) fresh.setTyping(true)
        alive()
        // What went over an old link may never have arrived. If it did, only one answer is taken from the port.
        for (question in questions) {
            if (question.sentOver.isCompleted && !question.end.isCompleted) send(question)
        }
        sendHeld()
    }

    private fun failed(rejected: Boolean) {
        attemptJob = null
        rejections = if (rejected) rejections + 1 else 0
        if (rejections >= 2) {
            disconnect()
            become(Phase.NotPaired)
        } else {
            retryLater()
        }
    }

    private fun retryLater() {
        if (link == null) become(Phase.Waiting)
        val delays = if (selected) RETRY_SELECTED_MS else RETRY_OTHER_MS
        retry.start(delays[retries.coerceAtMost(delays.lastIndex)])
        retries++
    }

    private fun spoke(power: Boolean?, volume: Volume?) {
        mayHangUp = false
        if (volume != null) loudness.value = volume
        if (power != null) {
            screenOn = power
            publish()
            awaitsAnswer = false
            goOnWithVolume()
        }
        if (phase == Phase.Suspect) {
            cancelAttempt()
            retry.stop()
            become(Phase.Ready)
            alive()
            release() // the finger may have lifted meanwhile, and the TV was not told
            sendTyped()
        } else {
            alive()
        }
        sendHeld()
    }

    /**
     * The TV pings only when it has heard nothing for 5 s, so silence is counted from the last thing sent or heard.
     * What is sent into a dead link stays unconfirmed, and the system closes it for that.
     */
    private fun alive() {
        lastAlive = now()
        if (keyDown != null) mayRepeatUntil = lastAlive + REPEATS_MS
        dead.stop()
        quiet.start(QUIET_MS)
    }

    /** Timers stand still while the phone sleeps, so the first press afterwards checks the clock. */
    private fun checkSilence() {
        if (phase == Phase.Ready && now() - lastAlive >= QUIET_MS) suspect()
    }

    private fun suspect() {
        quiet.stop()
        become(Phase.Suspect)
        retries = 0
        dead.start(DEAD_MS - QUIET_MS)
        connect()
    }

    /** The old link stayed silent too long. The search for a new one goes on. */
    private fun drop() {
        closeLink()
        become(if (attemptJob != null) Phase.Connecting else Phase.Waiting)
    }

    /** The link broke. One that had been working is replaced at once; one that breaks right away is given time. */
    private fun lost() {
        val stable = now() - linkSince >= STABLE_MS
        closeLink()
        when {
            attemptJob != null -> become(Phase.Connecting)
            stable -> {
                retries = 0
                connect()
            }
            else -> retryLater()
        }
    }

    private fun closeLink() {
        quiet.stop()
        dead.stop()
        link?.close()
        link = null
    }

    private fun disconnect() {
        retry.stop()
        cancelAttempt()
        closeLink()
    }

    private fun sendHeld() {
        val waiting = held.toList()
        held.clear()
        for (one in waiting) if (now() < one.end && !one.send()) held += one
    }

    private fun become(next: Phase) {
        if (next == phase) return
        val inTrouble = phase != Phase.Idle && phase != Phase.Ready && phase != Phase.NotPaired
        log("$phase -> $next, attempt $attempt")
        phase = next
        if (next != Phase.Ready) {
            letVolumeGo()
            stopVoice()
        }
        when (next) {
            Phase.Ready -> trouble.stop()
            Phase.Idle,
            Phase.NotPaired -> {
                trouble.stop()
                questions.forEach { it.end.complete(Listing.NoAnswer) }
            }
            else -> if (!inTrouble) trouble.start(SHOW_TROUBLE_MS)
        }
        publish()
    }

    private fun showTrouble() {
        shown.value = if (online) Status.Reconnecting else Status.NoWifi
    }

    private fun publish() {
        reached.value = phase == Phase.Ready
        appOnScreen.value = namedApp.takeIf { phase == Phase.Ready }
        when (phase) {
            Phase.Ready -> shown.value = if (screenOn == false) Status.Off else Status.Connected
            Phase.NotPaired -> shown.value = Status.NotPaired
            else -> {}
        }
    }

    private fun post(event: () -> Unit) {
        events.trySend(event)
    }

    /** Rings once, in line with the other events. A ring that was already on its way when it was stopped is dropped. */
    private inner class Timer(private val ring: () -> Unit) {
        private var round = 0
        private var job: Job? = null

        fun start(ms: Long) {
            stop()
            val mine = round
            job = scope.launch {
                delay(ms)
                post { if (round == mine) ring() }
            }
        }

        fun stop() {
            round++
            job?.cancel()
        }
    }
}
