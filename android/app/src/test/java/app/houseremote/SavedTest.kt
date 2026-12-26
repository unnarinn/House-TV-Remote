package app.houseremote

import app.houseremote.protocol.TvApp
import org.junit.Assert.assertEquals
import org.junit.Test

class SavedTest {

    /** Written as the versions before each new thing did. Losing these TVs would make people pair them again. */
    @Test
    fun `TVs from before an update are still there`() {
        val first = """{"tvs":[{"key":"aa","name":"SHIELD","host":"10.0.0.2","id":"x"}],"current":"aa"}"""
        val shield = SavedTv("aa", "SHIELD", "10.0.0.2", "x", color = 0)
        assertEquals(SavedTvs(listOf(shield), "aa"), savedTvs(first))

        val beforeSpots =
            """{"tvs":[{"key":"aa","name":"SHIELD","host":"10.0.0.2","id":"x","color":0},""" +
                """{"key":"bb","name":"Smart TV Pro","host":"10.0.0.3","color":5,"called":"Bedroom"}],"current":"bb"}"""
        val google = SavedTv("bb", "Smart TV Pro", "10.0.0.3", id = null, color = 5, called = "Bedroom")
        assertEquals(SavedTvs(listOf(shield, google), "bb"), savedTvs(beforeSpots))

        val beforeFavorites =
            """{"tvs":[{"key":"aa","name":"SHIELD","host":"10.0.0.2","id":"x","color":0,"spots":[{},""" +
                """{"press":{"tv":"aa","code":178}},{},{}]}],"current":"aa"}"""
        val withInput = shield.copy(spots = listOf(Spot(), Spot(OwnKey("aa", 178)), Spot(), Spot()))
        assertEquals(SavedTvs(listOf(withInput), "aa"), savedTvs(beforeFavorites))
    }

    @Test
    fun `what is in the spots, on the favorites bar and found in Google Play is read as it was saved`() {
        val app = OwnKey("aa", Code.APP, TvApp("com.netflix.ninja", "Netflix"))
        val spots = listOf(Spot(OwnKey("bb", 178), app), Spot(), Spot(press = app), Spot(long = OwnKey("aa", 176)))
        val favorites = Favorites(true, BarPlace.AboveDial, 2, listOf(null, app, OwnKey("aa", 164), null, null))
        val found = listOf(TvApp("iptv.app", "Smart IPTV"), TvApp("com.netflix.ninja", "Netflix"))
        val tv = SavedTv("aa", "SHIELD", "10.0.0.2", "x", 3, "Den", spots, favorites, found)
        val saved = SavedTvs(listOf(tv), "aa")
        assertEquals(saved, savedTvs(saved.toJson()))
    }
}
