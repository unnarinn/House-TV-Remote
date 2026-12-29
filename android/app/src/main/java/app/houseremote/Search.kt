package app.houseremote

import android.content.Context
import android.content.res.Configuration
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.annotation.RequiresApi
import java.net.Inet4Address
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * [id] is what a TV announces about itself besides its name. Names are not enough: two TVs of one model can swap them
 * after a restart, and one TV can be seen under an old and a new name.
 */
data class FoundTv(val name: String, val host: String, val id: String?) {
    fun isSame(name: String, id: String?) = if (id != null && this.id != null) id == this.id else name == this.name
}

/**
 * How long a look-up holds up the next one. Android asks the TV at once, after 1 second and after 4. Whatever a slower
 * TV answers still counts.
 */
private const val LOOK_UP_MS = 5_000L

/** Finds the TVs that announce themselves on this Wi-Fi. */
class TvSearch(private val context: Context) {

    /** Its [NsdManager] looks TVs up before Android 14. A new context has a new one. */
    private var lookUpContext = context
    private var lastLookUp: CompletableDeferred<Unit>? = null

    /**
     * Searches for as long as somebody listens, and ends only when the phone cannot start it. A TV can take 20 seconds
     * to show up. Only one search may run at a time, because they share [lastLookUp].
     */
    val tvs: Flow<FoundTv> = channelFlow {
        val nsd = context.getSystemService(NsdManager::class.java)
        val lock = context.getSystemService(WifiManager::class.java).createMulticastLock("search").apply { acquire() }
        val seen = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val listener =
            object : NsdManager.DiscoveryListener {
                override fun onServiceFound(info: NsdServiceInfo) {
                    seen.trySend(info)
                }

                override fun onServiceLost(info: NsdServiceInfo) = Unit

                override fun onDiscoveryStarted(type: String) = Unit

                override fun onDiscoveryStopped(type: String) = Unit

                override fun onStartDiscoveryFailed(type: String, error: Int) {
                    seen.close()
                    close()
                }

                override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
            }
        nsd.discoverServices("_androidtvremote2._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
        launch {
            if (Build.VERSION.SDK_INT >= 34) nsd.follow(seen) { trySend(it) }
            else for (info in seen) lookUp(info) { trySend(it) }
        }
        awaitClose {
            runCatching { nsd.stopServiceDiscovery(listener) }
            lock.release()
        }
    }

    /**
     * Before Android 14 an [NsdManager] looks up one TV at a time, and refuses the others until that one answers. It
     * has no time limit and cannot be told to stop. So while a look-up still runs, also one of an earlier search, the
     * next one goes to a new [NsdManager]. Only then, because each keeps a thread for as long as the app runs.
     */
    @Suppress("DEPRECATION") // [Follower] needs Android 14
    private suspend fun lookUp(info: NsdServiceInfo, tell: (FoundTv) -> Unit) {
        if (lastLookUp?.isActive == true) lookUpContext = context.createConfigurationContext(Configuration())
        val lookUp = CompletableDeferred<Unit>()
        lastLookUp = lookUp
        lookUpContext
            .getSystemService(NsdManager::class.java)
            .resolveService(
                info,
                object : NsdManager.ResolveListener {
                    override fun onServiceResolved(tv: NsdServiceInfo) {
                        tv.read()?.let(tell)
                        lookUp.complete(Unit)
                    }

                    override fun onResolveFailed(tv: NsdServiceInfo, error: Int) {
                        lookUp.complete(Unit)
                    }
                },
            )
        withTimeoutOrNull(LOOK_UP_MS) { lookUp.await() }
    }
}

/** Tells where each TV is, and again when that changes. */
@RequiresApi(34)
private suspend fun NsdManager.follow(seen: ReceiveChannel<NsdServiceInfo>, tell: (FoundTv) -> Unit) {
    val followers = mutableMapOf<String, Follower>()
    try {
        for (info in seen) {
            followers.getOrPut(info.serviceName) {
                Follower(tell).also { registerServiceInfoCallback(info, Runnable::run, it) }
            }
        }
    } finally {
        // Throws for one that the system did not accept.
        for (follower in followers.values) runCatching { unregisterServiceInfoCallback(follower) }
    }
}

@RequiresApi(34)
private class Follower(private val tell: (FoundTv) -> Unit) : NsdManager.ServiceInfoCallback {
    override fun onServiceUpdated(tv: NsdServiceInfo) {
        tv.read()?.let(tell)
    }

    override fun onServiceLost() = Unit

    override fun onServiceInfoCallbackRegistrationFailed(error: Int) = Unit

    override fun onServiceInfoCallbackUnregistered() = Unit
}

/** Null while its address is not known. */
@Suppress("DEPRECATION") // the replacement needs Android 14
private fun NsdServiceInfo.read(): FoundTv? {
    val addresses = if (Build.VERSION.SDK_INT >= 34) hostAddresses else listOfNotNull(host)
    val address = addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull()
    val id = attributes["bt"]?.decodeToString()?.ifEmpty { null }
    return address?.hostAddress?.let { FoundTv(serviceName, it, id) }
}
