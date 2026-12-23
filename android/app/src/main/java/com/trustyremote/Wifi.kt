package com.trustyremote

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

/** How long sent bytes may go unconfirmed before the system calls the connection broken. */
private const val UNCONFIRMED_MS = 2_000

/** From Linux's tcp.h. */
private const val TCP_USER_TIMEOUT = 18

/** The phone's Wi-Fi network, and sockets that stay on it. */
class Wifi(context: Context, private val onChange: (Network?) -> Unit) {

    @Volatile private var network: Network? = null

    init {
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        context
            .getSystemService(ConnectivityManager::class.java)
            .registerNetworkCallback(
                request,
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(found: Network) = change(found)

                    override fun onLost(lost: Network) {
                        if (network == lost) change(null)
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
        val socket = (network ?: throw IOException("no Wi-Fi")).socketFactory.createSocket()
        ParcelFileDescriptor.fromSocket(socket).use {
            Os.setsockoptInt(it.fileDescriptor, OsConstants.IPPROTO_TCP, TCP_USER_TIMEOUT, UNCONFIRMED_MS)
        }
        return socket
    }
}
