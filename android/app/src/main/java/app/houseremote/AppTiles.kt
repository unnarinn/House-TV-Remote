package app.houseremote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import app.houseremote.protocol.TvApp

private const val IN_A_ROW = 3

/** For a Google TV, which does not say what it has. The names are the same in every language. */
val WellKnownApps =
    listOf(
        TvApp("com.google.android.youtube.tv", "YouTube"),
        TvApp("com.netflix.ninja", "Netflix"),
        TvApp("com.plexapp.android", "Plex"),
        TvApp("com.amazon.amazonvideo.livingroom", "Prime Video"),
        TvApp("com.spotify.tv.android", "Spotify"),
        TvApp("com.disney.disneyplus", "Disney+"),
        TvApp("org.xbmc.kodi", "Kodi"),
        TvApp("tv.twitch.android.app", "Twitch"),
        TvApp("com.nvidia.geforcenow", "GeForce NOW"),
        TvApp("org.videolan.vlc", "VLC"),
        TvApp("com.valvesoftware.steamlink", "Steam Link"),
        TvApp("com.stremio.one", "Stremio"),
    )

/** The apps of a TV. Touching one opens it there, or puts it in the spot that is being filled. */
@Composable
fun ColumnScope.AppTiles(panel: Panel.Apps, remotes: Remotes) {
    val look = LocalLook.current
    val color = look.of(panel.tv.saved)
    val chosen = panel.place?.key?.takeIf { it.tv == panel.tv.saved.key }?.app
    if (panel.failed) {
        Words(stringResource(R.string.not_answering), Type.sheetText, look.quiet)
        Spacer(Modifier.height(Sizes.underGrip))
    }
    Column(
        Modifier.weight(1f, fill = false)
            .clip(RoundedCornerShape(Sizes.tileCorner))
            .verticalScroll(rememberScrollState()),
        Arrangement.spacedBy(Sizes.sheetGap),
    ) {
        for (row in panel.apps.chunked(IN_A_ROW)) Row(horizontalArrangement = Arrangement.spacedBy(Sizes.sheetGap)) {
            // With the key, a tile does not turn into another app under a finger when the list changes.
            for (app in row) key(app.id) {
                val isChosen = app.id == chosen?.id
                Key(
                    app.name,
                    Modifier.weight(1f).height(Sizes.tile).semantics { selected = isChosen },
                    if (isChosen) color.fill else look.raised,
                    corner = Sizes.tileCorner,
                    pressedCorner = Sizes.pressedTile,
                    onKey = { remotes.pick(app) },
                ) {
                    val beside = Modifier.padding(horizontal = Sizes.besideAppName)
                    Words(app.name, Type.appName, if (isChosen) color.onFill else look.ink, beside, lines = 2)
                }
            }
            repeat(IN_A_ROW - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}
