package app.houseremote

import app.houseremote.protocol.Identity
import app.houseremote.protocol.TvApp
import java.util.Base64
import org.junit.Assert.assertArrayEquals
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

        val withLowBar =
            """{"tvs":[{"key":"aa","name":"SHIELD","host":"10.0.0.2","id":"x","color":0,"spots":[{},{},{},{}],""" +
                """"favorites":{"on":true,"place":"Bottom","size":2,"keys":[null,null,null,null,null]}}],""" +
                """"current":"aa"}"""
        val lowBar = shield.copy(favorites = Favorites(isOn = true, BarPlace.Bottom, size = 2))
        assertEquals(SavedTvs(listOf(lowBar), "aa"), savedTvs(withLowBar))

        val afterTheLastTv = """{"tvs":[]}"""
        assertEquals(SavedTvs(emptyList(), null), savedTvs(afterTheLastTv))
    }

    /** That version kept the apps that somebody had found in Google Play with the TV. */
    @Test
    fun `nothing but the found apps is lost from before the lists of House TV Apps`() {
        val films = """{"app":{"name":"Películas","id":"com.example.films"},"tv":"bb","code":0}"""
        val before =
            """{"tvs":[{"favorites":{"size":2,"keys":[null,$films,{"tv":"aa","code":164},null,null],""" +
                """"place":"AboveDial","on":true},"found":[],"color":3,"called":"Den","name":"SHIELD",""" +
                """"host":"10.0.0.2","spots":[{"press":{"tv":"bb","code":178},"long":$films},{},{"press":$films},""" +
                """{"long":{"tv":"aa","code":176}}],"id":"x","key":"aa"},{"favorites":{"size":2,"keys":""" +
                """[null,null,null,null,null],"place":"AboveHome","on":false},"found":[{"name":"Películas",""" +
                """"id":"com.example.films"}],"color":5,"name":"Smart TV Pro","host":"10.0.0.3",""" +
                """"spots":[{},{},{},{}],"key":"bb"}],"current":"bb"}"""
        val app = OwnKey("bb", NotKeys.APP, TvApp("com.example.films", "Películas"))
        val spots = listOf(Spot(OwnKey("bb", 178), app), Spot(), Spot(app), Spot(long = OwnKey("aa", 176)))
        val favorites = Favorites(true, BarPlace.AboveDial, 2, listOf(null, app, OwnKey("aa", 164), null, null))
        val shield = SavedTv("aa", "SHIELD", "10.0.0.2", "x", 3, "Den", spots, favorites)
        val google = SavedTv("bb", "Smart TV Pro", "10.0.0.3", id = null, color = 5)
        assertEquals(SavedTvs(listOf(shield, google), "bb"), savedTvs(before))
    }

    /** An older build can be put over a newer one. It would close at every start, with no way to empty the spot. */
    @Test
    fun `a TV stays when it has a key, colour, place or size that only a newer version knows`() {
        val newKey = """{"tv":"aa","code":-99}"""
        val mute = """{"tv":"aa","code":164}"""
        val newer =
            """{"tvs":[{"key":"aa","name":"SHIELD","host":"10.0.0.2","id":"x","color":99,"spots":[{"press":$mute,""" +
                """"long":$newKey},{},{},{}],"favorites":{"on":true,"place":"BesideDial","size":9,""" +
                """"keys":[$newKey,$mute,null,null,null]}}],"current":"aa"}"""
        val known = OwnKey("aa", 164)
        val spots = listOf(Spot(known), Spot(), Spot(), Spot())
        val favorites = Favorites(isOn = true, size = MOST_FAVORITES, keys = listOf(null, known, null, null, null))
        val shield = SavedTv("aa", "SHIELD", "10.0.0.2", "x", color = 0, spots = spots, favorites = favorites)
        assertEquals(SavedTvs(listOf(shield), "aa"), savedTvs(newer))
    }

    /** Without its pass, a Shield asks for a code again. */
    @Test
    fun `a Shield's pass and apps from before an update are still there`() {
        val identity = Identity.create()
        val (key, certificate) =
            listOf(identity.keyBytes, identity.certificateBytes).map(Base64.getEncoder()::encodeToString)
        val before =
            """{"key":"$key","certificate":"$certificate","shield":"cc",""" +
                """"apps":[{"id":"com.netflix.ninja","name":"Netflix"}]}"""
        val read = savedApps(before)
        for (saved in listOf(read, savedApps(read.toJson()))) {
            assertEquals("cc", saved.pass?.shieldKey)
            assertEquals(identity.certificate, saved.pass?.identity?.certificate)
            assertArrayEquals(identity.keyBytes, saved.pass?.identity?.keyBytes)
            assertEquals(listOf(TvApp("com.netflix.ninja", "Netflix")), saved.apps)
        }
    }

    @Test
    fun `the list of a Google TV has no pass`() {
        val apps = listOf(TvApp("com.example.films", "Películas"))
        for (homeScreens in listOf(setOf("com.example.home"), emptySet())) {
            val read = savedApps(SavedApps(pass = null, apps, homeScreens).toJson())
            assertEquals(null, read.pass)
            assertEquals(apps, read.apps)
            assertEquals(homeScreens, read.homeScreens)
        }
    }

    /** Read as having none, a TV would never be asked while its home screen is one of these apps. */
    @Test
    fun `a list from version 0_2 does not say which apps can be the home screen`() {
        val read = savedApps("""{"apps":[{"id":"com.example.films","name":"Películas"}]}""")
        assertEquals(listOf(TvApp("com.example.films", "Películas")), read.apps)
        assertEquals(null, read.homeScreens)
    }

    @Test
    fun `what is in the spots and on the favorites bar is read as it was saved`() {
        val app = OwnKey("aa", NotKeys.APP, TvApp("com.netflix.ninja", "Netflix"))
        val spots = listOf(Spot(OwnKey("bb", 178), app), Spot(), Spot(press = app), Spot(long = OwnKey("aa", 176)))
        val favorites = Favorites(true, BarPlace.AboveDial, 2, listOf(null, app, OwnKey("aa", 164), null, null))
        val tv = SavedTv("aa", "SHIELD", "10.0.0.2", "x", 3, "Den", spots, favorites)
        val saved = SavedTvs(listOf(tv), "aa")
        assertEquals(saved, savedTvs(saved.toJson()))
    }
}
