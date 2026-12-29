package app.houseremote

import org.junit.Assert.assertEquals
import org.junit.Test

class SearchTest {

    /** Two TVs of one model can swap names after a restart. */
    @Test
    fun `a TV is known by its id, and by its name when one of the two has no id`() {
        val shield = FoundTv("SHIELD", "10.0.0.2", id = "a")
        val withoutId = shield.copy(id = null)
        assertEquals(
            listOf(true, false, true, true, false),
            listOf(
                shield.isSame("SHIELD (2)", "a"),
                shield.isSame("SHIELD", "b"),
                shield.isSame("SHIELD", null),
                withoutId.isSame("SHIELD", "b"),
                withoutId.isSame("Smart TV Pro", null),
            ),
        )
    }
}
