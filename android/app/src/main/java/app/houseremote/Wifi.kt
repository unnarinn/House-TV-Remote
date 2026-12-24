package app.houseremote

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.IOException
import java.net.Socket
import java.net.SocketException

/** How long sent bytes may go unconfirmed before the system calls the connection broken. */
private const val UNCONFIRMED_MS = 2_000

/** From Linux's tcp.h. */
private const val TCP_USER_TIMEOUT = 18

/** The phone's Wi-Fi network, and sockets that stay on it. */
class Wifi(context: Context, private val onChange: (Network?) -> Unit) {

    @Volatile private var network: Network? = null

    /** The newest last. A phone can be on two at once, and the older one goes on when the newer one is lost. */
    private val networks = mutableListOf<Network>()

    init {
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        context
            .getSystemService(ConnectivityManager::class.java)
            .registerNetworkCallback(
                request,
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(found: Network) {
                        networks -= found
                        networks += found
                        change(found)
                    }

                    override fun onLost(lost: Network) {
                        networks -= lost
                        change(networks.lastOrNull())
                    }
                },
            )
    }

    private fun change(to: Network?) {
        if (to == network) return
        network = to
        onChange(to)
    }

    /** Without the tie to Wi-Fi, a socket can end up on mobile data, where the TV cannot be reached. */
    fun socket(): Socket {
        val wifi = network ?: throw IOException("no Wi-Fi")
        val socket =
            try {
                wifi.socketFactory.createSocket()
            } catch (_: SocketException) {
                // Most VPNs let no app tie itself to Wi-Fi, but many let what is meant for the home go there anyway.
                Socket().apply { tcpNoDelay = true } // it exists only once something is set on it
            }
        ParcelFileDescriptor.fromSocket(socket).use {
            Os.setsockoptInt(it.fileDescriptor, OsConstants.IPPROTO_TCP, TCP_USER_TIMEOUT, UNCONFIRMED_MS)
        }
        return socket
    }
}
