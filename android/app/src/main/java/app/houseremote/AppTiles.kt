package app.houseremote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import app.houseremote.protocol.TvApp

private const val IN_A_ROW = 3

/** How many of the best known apps are there before one is looked for. */
private const val FEW_APPS = 12

/**
 * What is looked for in a list with apps. Those that a TV has listed itself are all there from the start. What was
 * typed lasts as long as the sheet, also when Android builds the screen anew, as for another text size.
 */
class AppSearch {
    val text = TextFieldState()
    val sought
        get() = text.text.trim().toString()

    /** Whether all apps were asked for, and not only the best known. */
    var wantsAll by mutableStateOf(false)

    fun found(panel: Panel.Apps): List<TvApp> =
        when {
            sought.isNotEmpty() -> panel.apps.filter { it.name.contains(sought, ignoreCase = true) }
            wantsAll || !panel.onlyKnown -> panel.apps
            else -> panel.apps.take(FEW_APPS)
        }
}

/** The apps of a TV. Touching one opens it there, or puts it in the spot that is being filled. */
@Composable
fun ColumnScope.AppTiles(panel: Panel.Apps, remotes: Remotes) {
    // The field goes away when the TV gives its list, and with it what was typed there.
    val search = retain(panel.onlyKnown) { AppSearch() }
    if (panel.onlyKnown) {
        SearchField(search.text)
        Spacer(Modifier.height(Sizes.aboveKeys))
    }
    if (panel.failed) NotAnswering()
    val apps = remember(panel, search.sought, search.wantsAll) { search.found(panel) }
    TileGrid(remember(search, search.sought) { LazyGridState() }, Modifier.weight(1f, fill = panel.onlyKnown)) {
        appTiles(apps, panel, remotes)
        if (panel.onlyKnown) moreApps(search, panel, remotes)
    }
}

@Composable
fun NotAnswering() {
    val look = LocalLook.current
    Words(stringResource(R.string.not_answering), Type.sheetText, { look.quiet })
    Spacer(Modifier.height(Sizes.underNotAnswering))
}

/** Tiles in rows of three. */
@Composable
fun TileGrid(state: LazyGridState, modifier: Modifier, content: LazyGridScope.() -> Unit) =
    LazyVerticalGrid(
        GridCells.Fixed(IN_A_ROW),
        modifier.clip(RoundedCornerShape(Sizes.tileCorner)),
        state,
        verticalArrangement = Arrangement.spacedBy(Sizes.sheetGap),
        horizontalArrangement = Arrangement.spacedBy(Sizes.sheetGap),
        content = content,
    )

/** Something as wide as the whole grid. */
fun LazyGridScope.wholeRow(key: String, content: @Composable () -> Unit) =
    item(key, { GridItemSpan(maxLineSpan) }, contentType = key) { content() }

fun LazyGridScope.appTiles(apps: List<TvApp>, panel: Panel.Apps, remotes: Remotes) {
    val now = panel.place?.key?.takeIf { it.tv == panel.tv.saved.key }?.app?.id
    // With the key, a tile does not turn into another app under a finger when the list changes.
    items(apps, { it.id }, contentType = { "app" }) { app ->
        val color = LocalLook.current.of(panel.tv.saved)
        AppTile(app, color.takeIf { app.id == now }) { remotes.pick(app) }
    }
}

/** Leads from the few known apps that are there to all of them, and to those that need House TV Apps on the TV. */
fun LazyGridScope.moreApps(search: AppSearch, panel: Panel.Apps, remotes: Remotes) =
    wholeRow("more") {
        Row(horizontalArrangement = Arrangement.spacedBy(Sizes.sheetGap)) {
            if (search.sought.isEmpty() && search.found(panel).size < panel.apps.size)
                LeadsOn(stringResource(R.string.all_apps)) { search.wantsAll = true }
            LeadsOn(stringResource(R.string.my_app_is_not_listed)) { remotes.askToAddHouseTvApps(panel) }
        }
    }

/** Asks whether to add House TV Apps to the TV of [panel]. */
@Composable
@ReadOnlyComposable
fun addQuestion(panel: Panel.AddHouseTvApps, remotes: Remotes) =
    Question(
        panel.tv,
        stringResource(R.string.add_house_tv_apps, panel.tv.name),
        stringResource(R.string.what_house_tv_apps_does),
        no = Answer(R.string.cancel) { remotes.closePanel() },
        yes = Answer(R.string.open_play_store, Sizes.LONG_ANSWER) { remotes.addHouseTvApps() },
    )

@Composable
private fun RowScope.LeadsOn(name: String, onPick: () -> Unit) {
    val look = LocalLook.current
    Key(
        name,
        Modifier.weight(1f).height(Sizes.search),
        { look.raised },
        corner = Sizes.tileCorner,
        pressedCorner = Sizes.pressedTile,
        onKey = { onPick() },
    ) {
        Words(name, Type.choice, { look.ink }, lines = 2)
    }
}

@Composable
private fun AppTile(app: TvApp, chosen: TvColor?, onPick: () -> Unit) =
    Tile(app.name, Sizes.appTile, Sizes.underAppIcon, chosen, onPick) { AppIcon(app.id, Sizes.tileAppIcon) }

/**
 * An app or a key to pick. Its [name] stands [gap] under its [icon]. [chosen] is the colour of the TV that it is for,
 * when it is the one that is there now. A key that is its own sign has no [icon], and its [name] has the [style] of a
 * sign.
 */
@Composable
fun Tile(
    name: String,
    height: Dp,
    gap: Dp,
    chosen: TvColor?,
    onPick: () -> Unit,
    style: TextStyle = Type.tileName,
    icon: @Composable () -> Unit,
) {
    val look = LocalLook.current
    Key(
        name,
        Modifier.fillMaxWidth().height(height).semantics { selected = chosen != null },
        { chosen?.fill ?: look.raised },
        corner = Sizes.tileCorner,
        pressedCorner = Sizes.pressedTile,
        onKey = { onPick() },
    ) {
        Column(
            Modifier.padding(horizontal = Sizes.besideAppName),
            Arrangement.spacedBy(gap),
            Alignment.CenterHorizontally,
        ) {
            icon()
            Words(name, style, { chosen?.onFill ?: look.ink }, lines = 2)
        }
    }
}
