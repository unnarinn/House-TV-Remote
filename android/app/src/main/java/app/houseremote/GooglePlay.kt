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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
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

/** Asks for an icon in the size that the biggest one has on the sharpest phones, as a small file. */
private const val ICON_SIZE = "=w192-rw"

private const val AT_ONCE = 6
private const val PATIENCE_MS = 5_000

/** More than are on the screen at once. */
private const val ICONS_IN_MEMORY = 100

/** A package name. Nothing else that a TV sends may become the name of a file. */
private val PackageName = Regex("""\w+(\.\w+)*""")

/** The icons that the phone keeps in [folder], each in a file with the package name of its app. */
class IconFiles(private val folder: File) {

    fun find(id: String) = File(folder, id).takeIf { it.exists() }

    /**
     * Keeps the [icon] that a TV has sent for the app [id]. False when it is here already, is empty or cannot be kept.
     */
    fun renew(id: String, icon: ByteArray): Boolean {
        if (icon.isEmpty()) return false
        return try {
            val isNew = find(id)?.readBytes()?.contentEquals(icon) != true
            if (isNew) write(id, icon)
            isNew
        } catch (_: IOException) {
            false // the phone is full, or that is no package name
        }
    }

    /** All at once, because the icon may be read at the same time. */
    fun write(id: String, icon: ByteArray) {
        if (!PackageName.matches(id)) throw IOException("not a package name")
        folder.mkdirs()
        val new = File.createTempFile("icon", null, folder)
        try {
            new.writeBytes(icon)
            Files.move(new.toPath(), File(folder, id).toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            new.delete() // does nothing once it has its name
        }
    }
}

/**
 * What Google Play has about apps for TVs. No icon comes with this app: each one is loaded the first time it is shown,
 * unless a TV has sent it.
 */
class GooglePlay(private val context: Context) {

    private val network = Dispatchers.IO.limitedParallelism(AT_ONCE)
    private val files = IconFiles(File(context.cacheDir, "icons"))
    private val icons = LruCache<String, ImageBitmap>(ICONS_IN_MEMORY)

    /** Goes up when a TV has sent an icon that is new here. */
    var newIcons by mutableIntStateOf(0)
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

    /** Null when the app [id] is not in Google Play, or that cannot be reached. */
    suspend fun icon(id: String): ImageBitmap? {
        val icon = withContext(Dispatchers.IO) { savedIcon(id) } ?: withContext(network) { loadIcon(id) }
        return icon?.asImageBitmap()?.also { icons.put(id, it) }
    }

    private fun savedIcon(id: String): Bitmap? = files.find(id)?.let { BitmapFactory.decodeFile(it.path) }

    private fun loadIcon(id: String): Bitmap? =
        try {
            val icon = load(ICONS + iconPlaces.getOrPut(id) { findIcon(id) } + ICON_SIZE)
            // One that a TV has sent meanwhile goes first.
            savedIcon(id) ?: BitmapFactory.decodeByteArray(icon, 0, icon.size)?.also { files.write(id, icon) }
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
        for (app in new) icons.remove(app.id)
        if (new.isNotEmpty()) newIcons++
    }

    private fun load(address: String): ByteArray {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = PATIENCE_MS
        connection.readTimeout = PATIENCE_MS
        return connection.inputStream.use { it.readBytes() }
    }
}

val LocalGooglePlay = staticCompositionLocalOf<GooglePlay> { error("no Google Play") }

/**
 * The icon of the app [id], with [strength] as how much of it there is. [instead] is there when it has none. While it
 * is being loaded, its place is empty.
 */
@Composable
fun AppIcon(
    id: String,
    size: Dp,
    modifier: Modifier = Modifier,
    strength: Float = 1f,
    instead: @Composable () -> Unit = {},
) {
    val play = LocalGooglePlay.current
    var icon by remember(id) { mutableStateOf(play.iconAtHand(id)) }
    var isMissing by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id, play.newIcons) {
        icon = play.iconAtHand(id) ?: play.icon(id)
        isMissing = icon == null
    }
    val shown = icon
    when {
        shown != null ->
            Image(
                shown,
                contentDescription = null, // whoever shows it says the name
                modifier.size(size).clip(RoundedCornerShape(Sizes.ICON_CORNER)),
                alpha = strength,
                filterQuality = FilterQuality.Medium,
            )
        isMissing -> instead()
        else -> Box(modifier.size(size))
    }
}
