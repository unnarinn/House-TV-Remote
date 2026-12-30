package app.houseremote

import android.content.Context
import android.content.pm.ApplicationInfo
import java.io.File
import java.io.IOException
import java.time.LocalDateTime

private const val FULL = 2_000_000L

/**
 * What the connections did, to study real Wi-Fi hops with. Only in test builds, only on the phone. It holds no names
 * and no addresses.
 */
class HopLog(context: Context) {

    private val on = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    private val file = File(context.filesDir, "hops.log")

    @Synchronized
    fun add(line: String) {
        if (!on) return
        if (file.length() > FULL) file.delete()
        try {
            file.appendText("${LocalDateTime.now()} $line\n")
        } catch (_: IOException) {} // on a phone without free storage the line is lost
    }
}
