package app.houseremote

import android.content.Context
import android.util.AtomicFile
import app.houseremote.protocol.Identity
import app.houseremote.protocol.ShieldPass
import app.houseremote.protocol.TvApp
import java.io.File
import java.io.FileNotFoundException
import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/**
 * [key] is the hash of the TV's public key, [host] only where it was last seen, [color] its place in [TvHues]. [name]
 * is what the TV calls itself, and [called] what its owner calls it instead. [spots] is what its remote has in them,
 * and [favorites] the bar with its favorites.
 */
data class SavedTv(
    val key: String,
    val name: String,
    val host: String,
    val id: String?,
    val color: Int,
    val called: String? = null,
    val spots: List<Spot> = List(SPOTS) { Spot() },
    val favorites: Favorites = Favorites(),
) {
    fun looksLike(tv: FoundTv) = tv.isSame(name, id)
}

/**
 * The [apps] that a TV had last, and the [pass] to ask for them again, which only a Shield has. [homeScreens] has the
 * package names of those that can be the TV's home screen. It is null when the TV has not said that: a Shield never
 * does, and version 0.2 did not keep it.
 */
class SavedApps(val pass: ShieldPass?, val apps: List<TvApp>, val homeScreens: Set<String>? = null)

data class SavedTvs(val tvs: List<SavedTv>, val current: String?)

/** What has to survive a restart. The folder is left out of backups, so a new phone pairs for itself. */
class Saved(context: Context) {

    private val folder = context.noBackupFilesDir
    private val tvs = AtomicFile(File(folder, "tvs.json"))
    private val key = AtomicFile(File(folder, "phone.key"))
    private val certificate = AtomicFile(File(folder, "phone.crt"))

    /** Made once and never replaced silently: with another certificate every TV would have to be paired again. */
    val identity: Identity by lazy {
        val saved = key.read()?.let { k -> certificate.read()?.let { c -> Identity.load(k, c) } }
        saved
            ?: Identity.create().also {
                certificate.write(it.certificateBytes)
                key.write(it.keyBytes)
            }
    }

    fun load() = tvs.read()?.decodeToString()?.let(::savedTvs) ?: SavedTvs(emptyList(), null)

    @Synchronized fun save(saved: SavedTvs) = tvs.write(saved.toJson().encodeToByteArray())

    /** Null when the TV has never said which apps it has. Reading a file while it is written would undo that. */
    @Synchronized fun apps(tv: SavedTv) = fileOfApps(tv).read()?.decodeToString()?.let(::savedApps)

    @Synchronized fun save(tv: SavedTv, saved: SavedApps) = fileOfApps(tv).write(saved.toJson().encodeToByteArray())

    /** The pass goes with the apps. */
    @Synchronized fun forgetApps(tv: SavedTv) = fileOfApps(tv).delete()

    private fun fileOfApps(tv: SavedTv) = AtomicFile(File(folder, "apps-${tv.key}.json"))

    private fun AtomicFile.read() =
        try {
            readFully()
        } catch (_: FileNotFoundException) {
            null
        }

    private fun AtomicFile.write(bytes: ByteArray) {
        val out = startWrite()
        try {
            out.write(bytes)
            finishWrite(out)
        } catch (e: Exception) {
            failWrite(out)
            throw e
        }
    }
}

/**
 * Reads what [toJson] of any version of this app has written. What was added later is missing in an old one. A key that
 * only a newer one knows is left out, and a colour, place or size that this one cannot show becomes one that it can.
 */
fun savedTvs(text: String): SavedTvs {
    val json = JSONObject(text)
    return SavedTvs(
        json.getJSONArray("tvs").objects().mapIndexed { i, tv ->
            SavedTv(
                tv.getString("key"),
                tv.getString("name"),
                tv.getString("host"),
                tv.optString("id").ifEmpty { null },
                tv.optInt("color", -1).takeIf { it in TvHues.indices } ?: (i % TvHues.size),
                tv.optString("called").ifEmpty { null },
                tv.optJSONArray("spots").let { spots -> List(SPOTS) { spots?.optJSONObject(it).toSpot() } },
                tv.optJSONObject("favorites")?.toFavorites() ?: Favorites(),
            )
        },
        json.optString("current").ifEmpty { null },
    )
}

fun SavedTvs.toJson(): String {
    val list = JSONArray()
    for (tv in tvs) {
        val spots = JSONArray()
        for (spot in tv.spots) spots.put(spot.toJson())
        list.put(
            JSONObject()
                .put("key", tv.key)
                .put("name", tv.name)
                .put("host", tv.host)
                .put("id", tv.id)
                .put("color", tv.color)
                .put("called", tv.called)
                .put("spots", spots)
                .put("favorites", tv.favorites.toJson()),
        )
    }
    return JSONObject().put("tvs", list).put("current", current).toString()
}

/** Reads what [toJson] of any version of this app has written. */
fun savedApps(text: String): SavedApps {
    val json = JSONObject(text)
    fun bytes(name: String) = Base64.getDecoder().decode(json.getString(name))
    val pass =
        if (json.has("shield")) ShieldPass(Identity.load(bytes("key"), bytes("certificate")), json.getString("shield"))
        else null
    val homeScreens = json.optJSONArray("homeScreens")?.let { ids -> List(ids.length(), ids::getString).toSet() }
    return SavedApps(pass, json.getJSONArray("apps").objects().map { it.toApp() }, homeScreens)
}

fun SavedApps.toJson(): String {
    val json = JSONObject()
    if (pass != null)
        json
            .put("key", Base64.getEncoder().encodeToString(pass.identity.keyBytes))
            .put("certificate", Base64.getEncoder().encodeToString(pass.identity.certificateBytes))
            .put("shield", pass.shieldKey)
    if (homeScreens != null) json.put("homeScreens", JSONArray(homeScreens))
    return json.put("apps", JSONArray(apps.map { it.toJson() })).toString()
}

private fun JSONArray.objects() = List(length(), ::getJSONObject)

private fun JSONObject?.toSpot() =
    Spot(this?.optJSONObject("press")?.toOwnKey(), this?.optJSONObject("long")?.toOwnKey())

private fun Spot.toJson() = JSONObject().put("press", press?.toJson()).put("long", long?.toJson())

private fun JSONObject.toFavorites(): Favorites {
    val keys = getJSONArray("keys")
    return Favorites(
        getBoolean("on"),
        BarPlace.entries.find { it.name == getString("place") } ?: Favorites().place,
        getInt("size").coerceIn(FEWEST_FAVORITES, MOST_FAVORITES),
        List(MOST_FAVORITES) { keys.optJSONObject(it)?.toOwnKey() },
    )
}

private fun Favorites.toJson(): JSONObject {
    val list = JSONArray()
    for (key in keys) list.put(key?.toJson() ?: JSONObject.NULL)
    return JSONObject().put("on", isOn).put("place", place.name).put("size", size).put("keys", list)
}

private fun JSONObject.toOwnKey() =
    OwnKey(getString("tv"), getInt("code"), optJSONObject("app")?.toApp()).takeIf { it.isKnown }

private fun OwnKey.toJson() = JSONObject().put("tv", tv).put("code", code).put("app", app?.toJson())

private fun JSONObject.toApp() = TvApp(getString("id"), getString("name"))

private fun TvApp.toJson() = JSONObject().put("id", id).put("name", name)
