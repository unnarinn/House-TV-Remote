package app.houseremote

import app.houseremote.protocol.Change
import app.houseremote.protocol.Link
import app.houseremote.protocol.LinkListener
import app.houseremote.protocol.ListApps
import app.houseremote.protocol.NowPlaying
import app.houseremote.protocol.OpenLink
import app.houseremote.protocol.Press
import app.houseremote.protocol.Volume
import app.houseremote.tvapps.ListedApp
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow

/** Of a TV that is never asked what it plays. */
fun neverAsked() = NowPlaying({ error("asked") }, { error("asked") }, MutableStateFlow(null), { 0 })

/** An open connection to a TV that is on. It keeps the keys and the links, and answers to links as it is told to. */
class FakeLink(override val model: String) : Link {
    val sent = mutableListOf<Pair<Int, Press>>()
    val opened = mutableListOf<String>()
    var canOpen = true
    var saysWhetherOn = false
    lateinit var tv: LinkListener

    /** What the TV does when it gets a link. */
    var onLink: (OpenLink) -> Unit = {}

    /** What House TV Apps gives. Null is something that cannot be read. */
    var answer: suspend () -> List<ListedApp>? = { awaitCancellation() }

    override val screenOn = true
    override val volume: Volume? = null
    override val canListen = false

    override fun listen(listener: LinkListener) {
        tv = listener
    }

    override fun send(keyCode: Int, press: Press) {
        sent += keyCode to press
    }

    override fun startVoice(session: Int) = Unit

    override fun sendVoice(samples: ByteArray) = Unit

    override fun stopVoice(session: Int?) = Unit

    override fun setTyping(on: Boolean) = Unit

    override fun write(field: Int, counter: Int, change: Change) = Unit

    override fun enter(field: Int, counter: Int, action: Int) = Unit

    override fun open(link: OpenLink) {
        opened += link.link
        onLink(link)
    }

    override suspend fun pickUp(asked: ListApps) = answer()

    override fun askWhetherOn() {
        if (saysWhetherOn) tv.heard(screenOn, volume)
    }

    override fun close() = Unit
}
