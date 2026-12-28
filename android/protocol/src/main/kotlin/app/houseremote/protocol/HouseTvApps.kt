package app.houseremote.protocol

import app.houseremote.tvapps.AppList
import app.houseremote.tvapps.ListedApp
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okio.ByteString
import okio.ByteString.Companion.toByteString
import okio.buffer
import okio.source

/** The package name of House TV Apps, our app on the TV. It lists the TV's apps and opens them. */
const val HOUSE_TV_APPS = "app.houseremote.tvapps"

/** Its page in the Play Store of the TV, where it can be installed. */
internal val houseTvAppsPage =
    OpenLink("https://play.google.com/store/apps/details?id=$HOUSE_TV_APPS", handler = "com.android.vending")

/** Before the package name of an app, this is the link with which House TV Apps opens that app. */
internal const val OPEN_APP_LINK = "housetvapps://open/"

/** With this link, House TV Apps opens the TV's settings for the picture, such as its brightness. */
internal const val PICTURE_SETTINGS_LINK = "housetvapps://settings/picture"

private const val KEY_BYTES = 32
private const val NONCE_BYTES = 12
private const val TAG_BITS = 128

/** Between two tries to be let in. */
private const val TRY_AGAIN_MS = 100L

/**
 * A list of 100 apps is up to 1 MB. Somebody else on the network may be at the port and never stop talking, so nothing
 * bigger than this is taken. To read it takes a few times its size, which a phone still has.
 */
private const val MOST_BYTES = 8L shl 20

/** What came of asking a TV for its apps. */
sealed interface Listing {
    /** The [apps] on the TV's home screen, by name. */
    data class Apps(val apps: List<ListedApp>) : Listing

    /** The TV refused the link, so House TV Apps is not there. */
    data object Missing : Listing

    /** The TV is off or busy, or cannot be reached. */
    data object NoAnswer : Listing
}

/**
 * Asks House TV Apps for the apps. It gives them to the first that connects to [port] on the TV. The answer can only be
 * read with the same [ListApps], so it also shows that it comes from the TV that got the link. Make a new one each
 * time.
 */
class ListApps internal constructor(internal val port: Int, private val key: ByteString) {

    /** The port is above 60999, up to which Linux gives ports to outgoing connections, also to those of the TV. */
    constructor() :
        this(
            Random.nextInt(61_000, 65_536),
            ByteArray(KEY_BYTES).also { SecureRandom().nextBytes(it) }.toByteString(),
        )

    internal val link
        get() = "housetvapps://list?port=$port&key=${key.base64Url().trimEnd('=')}"

    /**
     * The apps that are given on [tv] once it has got the [link]. It takes a moment to open the port, so this tries
     * until it is let in, for as long as it is not cancelled. Null when what came was not the whole list.
     */
    internal suspend fun pickUp(tv: InetAddress, newSocket: () -> Socket): List<ListedApp>? =
        withContext(Dispatchers.IO) {
            val address = InetSocketAddress(tv, port)
            var answer = readAnswer(address, newSocket)
            while (answer == null) {
                delay(TRY_AGAIN_MS)
                answer = readAnswer(address, newSocket)
            }
            read(answer)
        }

    /** The apps in what arrived, by name. Null when it is not the whole answer to this link. */
    internal fun read(answer: ByteArray): List<ListedApp>? {
        if (answer.size < NONCE_BYTES) return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val nonce = GCMParameterSpec(TAG_BITS, answer, 0, NONCE_BYTES)
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key.toByteArray(), "AES"), nonce)
            val list = cipher.doFinal(answer, NONCE_BYTES, answer.size - NONCE_BYTES)
            AppList.ADAPTER.decode(list).apps.sortedBy { it.name.lowercase() }
        } catch (_: GeneralSecurityException) {
            null
        } catch (_: IOException) {
            null
        }
    }
}

/**
 * All that is said at [address] until it hangs up. Null when nobody is let in, or let in and told nothing: some VPNs do
 * that as long as the port on the TV is closed. Cancelling closes the socket, because that is the only thing that stops
 * a blocked read.
 */
private suspend fun readAnswer(address: InetSocketAddress, newSocket: () -> Socket): ByteArray? =
    suspendCancellableCoroutine { waiter ->
        waiter.resume(
            try {
                newSocket().use { socket ->
                    waiter.invokeOnCancellation { runCatching { socket.close() } }
                    socket.connect(address, 1_000)
                    socket.readAll().takeIf { it.isNotEmpty() }
                }
            } catch (_: IOException) {
                null
            },
        )
    }

/** Also what came before the connection broke. It stops at [MOST_BYTES], and a list that is cut can not be read. */
private fun Socket.readAll(): ByteArray {
    val source = source().buffer()
    try {
        source.request(MOST_BYTES)
    } catch (_: IOException) {}
    return source.buffer.readByteArray()
}
