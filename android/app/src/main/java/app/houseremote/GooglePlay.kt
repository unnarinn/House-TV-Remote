package app.houseremote

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.Html
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The page of an app. English, because its title ends in the same words then. */
private const val PAGE = "https://play.google.com/store/apps/details?hl=en&id="
private const val AFTER_NAME = " - Apps on Google Play"

private const val ICONS = "https://play-lh.googleusercontent.com/"

/** Asks for an icon in the size that the biggest one has on the sharpest phones, as a small file. */
private const val ICON_SIZE = "=w192-rw"

private const val AT_ONCE = 6
private const val PATIENCE_MS = 5_000

/** More than are on the screen at once. */
private const val ICONS_IN_MEMORY = 100

/**
 * What Google Play has about apps for TVs. No icon comes with this app: each one is loaded the first time it is shown.
 */
class GooglePlay(private val context: Context) {

    private val network = Dispatchers.IO.limitedParallelism(AT_ONCE)
    private val folder = File(context.cacheDir, "icons")
    private val icons = LruCache<String, ImageBitmap>(ICONS_IN_MEMORY)

    /** The package name, the name and the icon of each app in the list that comes with this app. */
    private val list by lazy {
        val file = context.resources.openRawResource(R.raw.tv_apps)
        file.bufferedReader().useLines { lines -> lines.map { it.split('\t') }.toList() }
    }

    /** The best known apps for a Google TV, most used first. The first use reads a file. */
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

    private fun savedIcon(id: String): Bitmap? =
        File(folder, id).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }

    private fun loadIcon(id: String): Bitmap? =
        try {
            val place = iconPlaces.getOrPut(id) { readPage(id).iconPlace }
            val file = load(ICONS + place + ICON_SIZE)
            BitmapFactory.decodeByteArray(file, 0, file.size)?.also {
                folder.mkdirs()
                File(folder, id).writeBytes(file)
            }
        } catch (_: IOException) {
            null
        }

    /**
     * The app with the package name [id], or null when Google Play cannot be reached. Names in the list are shorter.
     */
    suspend fun app(id: String): TvApp? =
        withContext(network) {
            try {
                tvApps
                    .find { it.id == id }
                    ?.let {
                        return@withContext it
                    }
                val page = readPage(id)
                iconPlaces[id] = page.iconPlace
                TvApp(id, page.name)
            } catch (_: IOException) {
                null
            }
        }

    private class Page(val name: String, val iconPlace: String)

    private fun readPage(id: String): Page {
        val page = load(PAGE + id).decodeToString()
        fun find(what: String) =
            Regex("""<meta property="og:$what" content="([^"]+)"""").find(page)?.groupValues?.get(1)
                ?: throw IOException("no $what on the page")
        val title = Html.fromHtml(find("title"), Html.FROM_HTML_MODE_COMPACT).toString()
        return Page(title.removeSuffix(AFTER_NAME), find("image").removePrefix(ICONS).substringBefore('='))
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
    around: Modifier = Modifier,
    strength: Float = 1f,
    instead: @Composable () -> Unit = {},
) {
    val play = LocalGooglePlay.current
    var icon by remember(id) { mutableStateOf(play.iconAtHand(id)) }
    var isMissing by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        if (icon != null) return@LaunchedEffect
        icon = play.icon(id)
        isMissing = icon == null
    }
    val shown = icon
    when {
        shown != null ->
            Image(
                shown,
                contentDescription = null, // whoever shows it says the name
                around.size(size).clip(RoundedCornerShape(Sizes.ICON_CORNER)),
                alpha = strength,
                filterQuality = FilterQuality.Medium,
            )
        isMissing -> instead()
        else -> Box(around.size(size))
    }
}
