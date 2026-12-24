package app.houseremote

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.annotation.RequiresApi
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * [id] is what a TV announces about itself besides its name. Names are not enough: two TVs of one model can swap them
 * after a restart, and one TV can be seen under an old and a new name.
 */
data class FoundTv(val name: String, val host: String, val id: String?) {
    fun isSame(name: String, id: String?) = if (id != null && this.id != null) id == this.id else name == this.name
}

/** TVs that announce themselves on this Wi-Fi, for as long as somebody listens. One can take 20 seconds to show up. */
fun search(context: Context): Flow<FoundTv> = channelFlow {
    val nsd = context.getSystemService(NsdManager::class.java)
    val lock = context.getSystemService(WifiManager::class.java).createMulticastLock("search").apply { acquire() }
    val seen = Channel<NsdServiceInfo>(Channel.UNLIMITED)
    val followed = ConcurrentHashMap<String, Follower>()
    val listener =
        object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                if (Build.VERSION.SDK_INT < 34) {
                    seen.trySend(info)
                } else if (!followed.containsKey(info.serviceName)) {
                    val follower = Follower { tv -> tv.read()?.let { trySend(it) } }
                    followed[info.serviceName] = follower
                    nsd.registerServiceInfoCallback(info, Runnable::run, follower)
                }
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
    // Versions of Android before 14 look up only one address at a time.
    launch { for (info in seen) nsd.lookUp(info)?.let { send(it) } }
    awaitClose {
        runCatching { nsd.stopServiceDiscovery(listener) }
        if (Build.VERSION.SDK_INT >= 34)
            for (follower in followed.values) runCatching { nsd.unregisterServiceInfoCallback(follower) }
        lock.release()
    }
}

/** Is told where a TV is, and again when that changes. */
@RequiresApi(34)
private class Follower(private val tell: (NsdServiceInfo) -> Unit) : NsdManager.ServiceInfoCallback {
    override fun onServiceUpdated(tv: NsdServiceInfo) = tell(tv)

    override fun onServiceLost() = Unit

    override fun onServiceInfoCallbackRegistrationFailed(error: Int) = Unit

    override fun onServiceInfoCallbackUnregistered() = Unit
}

@Suppress("DEPRECATION") // [Follower] needs Android 14
private suspend fun NsdManager.lookUp(info: NsdServiceInfo): FoundTv? = suspendCancellableCoroutine { waiter ->
    resolveService(
        info,
        object : NsdManager.ResolveListener {
            override fun onServiceResolved(tv: NsdServiceInfo) = waiter.resume(tv.read())

            override fun onResolveFailed(tv: NsdServiceInfo, error: Int) = waiter.resume(null)
        },
    )
}

/** Null while its address is not known. */
@Suppress("DEPRECATION") // the replacement needs Android 14
private fun NsdServiceInfo.read(): FoundTv? {
    val addresses = if (Build.VERSION.SDK_INT >= 34) hostAddresses else listOfNotNull(host)
    val address = addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull()
    val id = attributes["bt"]?.decodeToString()?.ifEmpty { null }
    return address?.hostAddress?.let { FoundTv(serviceName, it, id) }
}
