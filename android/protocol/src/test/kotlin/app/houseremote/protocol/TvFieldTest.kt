package app.houseremote.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvFieldTest {

    /** The types and options are Android's own, from InputType and EditorInfo. */
    @Test
    fun `what is written in a field and what Enter does are told apart`() {
        fun read(type: Int, options: Int = 0) =
            FieldReport(Editor(1, type, options)).read()?.let { Triple(it.writing, it.isSecret, it.action) }
        assertNull(read(type = 0))
        assertEquals(Triple(Writing.Words, false, 3), read(0x10001, 0x10000003)) // Stremio's search
        assertEquals(Triple(Writing.Exact, true, 6), read(0x81, 6)) // a password, done
        assertEquals(Triple(Writing.Exact, true, 5), read(0xe1, 5)) // a password on a web page, next
        assertEquals(Triple(Writing.Exact, false, 0), read(0x91, 1)) // a password that may be seen, no action
        assertEquals(Triple(Writing.Exact, false, 0), read(0x80001)) // no suggestions, please
        assertEquals(Triple(Writing.Email, false, 5), read(0x21, 5))
        assertEquals(Triple(Writing.Email, false, 5), read(0xd1, 5)) // the same on a web page
        assertEquals(Triple(Writing.Number, false, 0), read(0x2)) // nothing said about Enter
        assertEquals(Triple(Writing.Number, true, 0), read(0x12, 0x40000006)) // a PIN, where Enter is a key after all
        assertEquals(Triple(Writing.Link, false, 2), read(0x11, 2)) // go. Among numbers this would be a PIN
        assertEquals(Triple(Writing.Phone, false, 0), read(0x3))
        assertEquals(Triple(Writing.DateOrTime, false, 0), read(0x14)) // a date
    }

    @Test
    fun `only the piece that differs is sent`() {
        val cases =
            mapOf(
                ("" to "d") to Change(0, 0, "d"),
                ("dun" to "dune") to Change(3, 3, "e"),
                ("dune" to "dun") to Change(3, 4, ""),
                ("the dune" to "the big dune") to Change(4, 4, "big "),
                ("aa" to "aaa") to Change(2, 2, "a"),
                ("aaa" to "aa") to Change(2, 3, ""),
                ("dune" to "") to Change(0, 4, ""),
                ("a😀b" to "a😁b") to Change(1, 3, "😁"), // the two share their first half
                ("😀" to "😀x") to Change(2, 2, "x"),
            )
        for ((texts, expected) in cases) {
            val (before, after) = texts
            assertEquals("$before to $after", expected, change(before, after))
        }
    }
}
