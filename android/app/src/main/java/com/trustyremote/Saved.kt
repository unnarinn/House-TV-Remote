package com.trustyremote

import android.content.Context
import android.util.AtomicFile
import com.trustyremote.protocol.Identity
import java.io.File
import java.io.FileNotFoundException
import org.json.JSONArray
import org.json.JSONObject

/** [key] is the hash of the TV's public key. [host] is only where it was last seen. */
data class SavedTv(val key: String, val name: String, val host: String, val id: String?) {
    fun looksLike(tv: FoundTv) = tv.isSame(name, id)
}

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
                )
            },
            json.optString("current"),
        )
    }

    @Synchronized
    fun save(saved: SavedTvs) {
        val list = JSONArray()
        for (tv in saved.tvs) {
            list.put(JSONObject().put("key", tv.key).put("name", tv.name).put("host", tv.host).put("id", tv.id))
        }
        tvs.write(JSONObject().put("tvs", list).put("current", saved.current).toString().encodeToByteArray())
    }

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
