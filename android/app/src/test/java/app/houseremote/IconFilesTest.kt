package app.houseremote

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IconFilesTest {

    @get:Rule val folder = TemporaryFolder()

    private val old = byteArrayOf(1, 2)
    private val new = byteArrayOf(3)

    @Test
    fun `only another icon than the one that is here takes its place`() {
        val files = IconFiles(File(folder.root, "icons"))
        val renewed = listOf(old, old, byteArrayOf(), new).map { files.renew("com.netflix.ninja", it) }
        assertEquals(listOf(true, false, false, true), renewed)
        assertArrayEquals(new, files.find("com.netflix.ninja")?.readBytes())
        assertEquals(listOf("com.netflix.ninja"), File(folder.root, "icons").list()?.toList())
    }

    @Test
    fun `an icon that is here already stays when another one is only added`() {
        val files = IconFiles(File(folder.root, "icons"))
        assertEquals(listOf(true, false), listOf(new, old).map { files.add("com.netflix.ninja", it) })
        assertArrayEquals(new, files.find("com.netflix.ninja")?.readBytes())
    }

    /** A TV sends the package names, and the list with the paired TVs is not far from the icons. */
    @Test
    fun `an app cannot have the name of another file`() {
        val tvs = folder.newFile("tvs.json").apply { writeBytes(old) }
        val files = IconFiles(folder.newFolder("icons"))
        assertEquals(listOf(false, false), listOf("../tvs.json", "..").map { files.renew(it, new) })
        assertArrayEquals(old, tvs.readBytes())
        assertEquals(null, files.find("../tvs.json"))
    }
}
