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
 * is what the TV calls itself, and [called] what its owner calls it instead.
 */
data class SavedTv(
    val key: String,
    val name: String,
    val host: String,
    val id: String?,
    val color: Int,
    val called: String? = null,
) {
    fun looksLike(tv: FoundTv) = tv.isSame(name, id)
}

/** A Shield's [apps] as they were last, and the [pass] to ask for them again. */
class SavedApps(val pass: ShieldPass, val apps: List<TvApp>)

class SavedTvs(val tvs: List<SavedTv>, val current: String?)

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

    fun load(): SavedTvs {
        val json = JSONObject(tvs.read()?.decodeToString() ?: return SavedTvs(emptyList(), null))
        val list = json.getJSONArray("tvs")
        return SavedTvs(
            List(list.length()) {
                val tv = list.getJSONObject(it)
                SavedTv(
                    tv.getString("key"),
                    tv.getString("name"),
                    tv.getString("host"),
                    tv.optString("id").ifEmpty { null },
                    tv.optInt("color", it % TvHues.size),
                    tv.optString("called").ifEmpty { null },
                )
            },
            json.optString("current"),
        )
    }

    @Synchronized
    fun save(saved: SavedTvs) {
        val list = JSONArray()
        for (tv in saved.tvs) {
            list.put(
                JSONObject()
                    .put("key", tv.key)
                    .put("name", tv.name)
                    .put("host", tv.host)
                    .put("id", tv.id)
                    .put("color", tv.color)
                    .put("called", tv.called),
            )
        }
        tvs.write(JSONObject().put("tvs", list).put("current", saved.current).toString().encodeToByteArray())
    }

    fun apps(tv: SavedTv): SavedApps? {
        val json = JSONObject(fileOfApps(tv).read()?.decodeToString() ?: return null)
        val list = json.getJSONArray("apps")
        val identity = Identity.load(json.getBytes("key"), json.getBytes("certificate"))
        return SavedApps(
            ShieldPass(identity, json.getString("shield")),
            List(list.length()) { list.getJSONObject(it).run { TvApp(getString("id"), getString("name")) } },
        )
    }

    @Synchronized
    fun save(tv: SavedTv, saved: SavedApps) {
        val list = JSONArray()
        for (app in saved.apps) list.put(JSONObject().put("id", app.id).put("name", app.name))
        val json =
            JSONObject()
                .put("key", Base64.getEncoder().encodeToString(saved.pass.identity.keyBytes))
                .put("certificate", Base64.getEncoder().encodeToString(saved.pass.identity.certificateBytes))
                .put("shield", saved.pass.shieldKey)
                .put("apps", list)
        fileOfApps(tv).write(json.toString().encodeToByteArray())
    }

    /** The pass goes with the apps. */
    @Synchronized fun forgetApps(tv: SavedTv) = fileOfApps(tv).delete()

    private fun fileOfApps(tv: SavedTv) = AtomicFile(File(folder, "apps-${tv.key}.json"))

    private fun JSONObject.getBytes(name: String) = Base64.getDecoder().decode(getString(name))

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
