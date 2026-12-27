package app.houseremote

import app.houseremote.protocol.appLinks
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class KnownAppsTest {

    /** The links are in another module than the names and icons. An app that is only in one of them cannot be used. */
    @Test
    fun `every app with a link has a name and an icon, once, and no other app is there`() {
        val lines = File("src/main/res/raw/tv_apps.txt").readLines().map { it.split('\t') }
        assertEquals(appLinks.keys.sorted(), lines.map { it.first() }.sorted())
        assertEquals(emptyList<Any>(), lines.filter { it.size != 3 || it.any(String::isBlank) })
    }
}
