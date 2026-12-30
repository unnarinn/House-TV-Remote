package app.houseremote

import app.houseremote.protocol.TvConnection
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class PanelTest {

    @Test
    fun `Back leads one step back at a time, and in the end to the remote`() = runTest {
        val connection = TvConnection(backgroundScope, { 0 }) { error("not opened") }
        val tv = Tv(SavedTv("tv", "tv", "", null, 0), connection, neverAsked(), "")
        val spot = Place.InSpot(tv, 0)
        val onCard = Place.OnBar(tv, 0, isFromSettings = false)
        val overSettings = Place.OnBar(tv, 0, isFromSettings = true)
        fun apps(place: Place?) = Panel.Apps(tv, emptyList(), place = place)
        fun code(place: Place?) = Panel.Code(tv.toPair(), forApps = true, place = place)

        val ways =
            listOf(
                listOf(Panel.AddHouseTvApps(tv), null),
                listOf(Panel.AddHouseTvApps(tv, apps(null)), apps(null), null),
                listOf(code(null), null),
                listOf(
                    Panel.AddHouseTvApps(tv, apps(overSettings)),
                    apps(overSettings),
                    Panel.RemoteSettings(tv),
                    Panel.Cards,
                    null,
                ),
                listOf(code(overSettings), Panel.RemoteSettings(tv)),
                listOf(Panel.RemoteSettings(tv, asksToMove = true), Panel.RemoteSettings(tv)),
                listOf(apps(onCard), Panel.Cards),
                listOf(Panel.SpotKeys(spot), Panel.Cards),
                listOf(Panel.Keys(spot, tv), Panel.Cards),
                listOf(Panel.AppSettings(licences = true), Panel.AppSettings(), Panel.Cards),
            )
        for (way in ways) way.zipWithNext { panel, next -> assertEquals("from $panel", next, panel.back()) }
    }
}
