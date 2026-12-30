package app.houseremote

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import app.houseremote.protocol.TvApp
import app.houseremote.tvapps.ListedApp
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The page of an app. */
private const val PAGE = "https://play.google.com/store/apps/details?id="

private const val ICONS = "https://play-lh.googleusercontent.com/"

/** The size that the biggest icon has on the sharpest phones, and the most that a TV may send. */
private const val ICON_PIXELS = 192

/** Asks for an icon in that size, as a small file. */
private const val ICON_SIZE = "=w$ICON_PIXELS-rw"

private const val AT_ONCE = 6
private const val PATIENCE_MS = 5_000

/** More than are on the screen at once. */
private const val ICONS_IN_MEMORY = 100

private val PackageName = Regex("""\w+(\.\w+)*""")

/** The icons that the phone keeps in [folder], each in a file with the package name of its app. */
class IconFiles(private val folder: File) {

    fun find(id: String) = file(id)?.takeIf { it.exists() }

    /** Null when [id] is no package name. Nothing else that a TV sends may become the name of a file. */
    private fun file(id: String) = File(folder, id).takeIf { PackageName.matches(id) }

    /** Keeps the [icon] of the app [id], if there is none yet. False when there is one, or it cannot be kept. */
    @Synchronized fun add(id: String, icon: ByteArray) = find(id) == null && renew(id, icon)

    /** Keeps the [icon] of the app [id]. False when it is here already, is empty or cannot be kept. */
    @Synchronized
    fun renew(id: String, icon: ByteArray): Boolean {
        val file = file(id)
        if (file == null || icon.isEmpty()) return false
        return try {
            val isNew = !file.exists() || !file.readBytes().contentEquals(icon)
            if (isNew) write(file, icon)
            isNew
        } catch (_: IOException) {
            false // the phone is full
        }
    }

    /** All at once, because the icon may be read at the same time. */
    private fun write(file: File, icon: ByteArray) {
        folder.mkdirs()
        val new = File.createTempFile("icon", null, folder)
        try {
            new.writeBytes(icon)
            Files.move(new.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            new.delete() // does nothing once it has its name
        }
    }
}

/** Google Play has said that it does not have this. Any other failure may be over in a moment. */
private class NotInPlayException : IOException()

/**
 * What Google Play has about apps for TVs. No icon comes with this app: each one is loaded the first time it is shown,
 * unless a TV has sent it.
 */
class GooglePlay(private val context: Context) {

    private val network = Dispatchers.IO.limitedParallelism(AT_ONCE)
    private val files = IconFiles(File(context.cacheDir, "icons"))
    private val icons = LruCache<String, ImageBitmap>(ICONS_IN_MEMORY)

    /** The apps that Google Play has said it has no icon of, since this app started. */
    private val missing = ConcurrentHashMap.newKeySet<String>()

    /** Goes up when an icon may be another one than before: a TV has sent it, or there is a network to load it over. */
    var changes by mutableIntStateOf(0)
        private set

    /** The package name, the name and the icon of each app in the list that comes with this app. */
    private val list by lazy {
        val file = context.resources.openRawResource(R.raw.tv_apps)
        file.bufferedReader().useLines { lines -> lines.map { it.split('\t') }.toList() }
    }

    /** The apps that open by a link of their own, most used first. The first use reads a file. */
    val tvApps by lazy { list.map { (id, name) -> TvApp(id, name) } }

    /** Where the icons are, by package name. */
    private val iconPlaces by lazy { ConcurrentHashMap(list.associate { (id, _, icon) -> id to icon }) }

    /** The icon of the app [id], if it has been shown lately. */
    fun iconAtHand(id: String): ImageBitmap? = icons[id]

    /** Whether Google Play has said that it has none of the app [id], and no TV has sent one since. */
    fun isMissing(id: String) = id in missing

    /** Null when the app [id] is not in Google Play, or that cannot be reached. */
    suspend fun icon(id: String): ImageBitmap? {
        val before = changes
        val saved = withContext(Dispatchers.IO) { savedIcon(id) }
        if (saved == null && isMissing(id)) return null
        val icon = (saved ?: withContext(network) { loadIcon(id) })?.asImageBitmap() ?: return null
        // A TV may have sent another one meanwhile.
        synchronized(icons) { if (changes == before) icons.put(id, icon) }
        return icon
    }

    /**
     * Null also when it is bigger than an icon may be. A TV can send anything, and Android closes an app that draws a
     * huge picture.
     */
    private fun savedIcon(id: String): Bitmap? {
        val path = files.find(id)?.path ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        return if (maxOf(bounds.outWidth, bounds.outHeight) > ICON_PIXELS) null else BitmapFactory.decodeFile(path)
    }

    private fun loadIcon(id: String): Bitmap? =
        try {
            val icon = load(ICONS + iconPlaces.getOrPut(id) { findIcon(id) } + ICON_SIZE)
            val loaded = BitmapFactory.decodeByteArray(icon, 0, icon.size) ?: throw IOException("no picture")
            // One that a TV has sent meanwhile goes first, unless it cannot be shown.
            if (files.add(id, icon)) loaded else savedIcon(id) ?: loaded.also { files.renew(id, icon) }
        } catch (_: NotInPlayException) {
            missing += id
            null
        } catch (_: IOException) {
            null
        }

    /** Where the icon of the app [id] is, from the app's page. */
    private fun findIcon(id: String): String {
        val page = load(PAGE + id).decodeToString()
        val icon = Regex("""<meta property="og:image" content="([^"]+)"""").find(page) ?: throw IOException("no icon")
        return icon.groupValues[1].removePrefix(ICONS).substringBefore('=')
    }

    /** Keeps the icons that a TV has sent with its [apps], in place of those that were here before. */
    fun keepIcons(apps: List<ListedApp>) {
        val new = apps.filter { files.renew(it.id, it.icon.toByteArray()) }
        if (new.isEmpty()) return
        synchronized(icons) {
            for (app in new) {
                icons.remove(app.id)
                missing -= app.id
            }
            changes++
        }
    }

    /** The phone has a network again, so the icons that could not be loaded are tried again. */
    fun networkFound() {
        synchronized(icons) { changes++ }
    }

    private fun load(address: String): ByteArray {
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = PATIENCE_MS
            connection.readTimeout = PATIENCE_MS
            if (connection.responseCode == HttpURLConnection.HTTP_NOT_FOUND) throw NotInPlayException()
            return connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }
}

val LocalGooglePlay = staticCompositionLocalOf<GooglePlay> { error("no Google Play") }

val AppIconShape = RoundedCornerShape(Sizes.ICON_CORNER)

/**
 * The icon of the app [id], with [strength] as how much of it there is. [instead] is there when it has none. While it
 * is being loaded, its place is empty.
 */
@Composable
fun AppIcon(
    id: String,
    size: Dp,
    modifier: Modifier = Modifier,
    strength: () -> Float = { 1f },
    instead: @Composable () -> Unit = {},
) {
    val play = LocalGooglePlay.current
    var icon by remember(id) { mutableStateOf(play.iconAtHand(id)) }
    var isMissing by remember(id) { mutableStateOf(play.isMissing(id)) }
    LaunchedEffect(id, play.changes) {
        icon = play.iconAtHand(id) ?: play.icon(id)
        isMissing = icon == null
    }
    val shown = icon
    when {
        shown != null ->
            Image(
                shown,
                contentDescription = null, // whoever shows it says the name
                modifier.size(size).graphicsLayer {
                    shape = AppIconShape
                    clip = true
                    alpha = strength()
                    // Nothing overlaps in one picture, so it does not have to be drawn aside first.
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                },
                filterQuality = FilterQuality.Medium,
            )
        isMissing -> instead()
        else -> Box(modifier.size(size))
    }
}
