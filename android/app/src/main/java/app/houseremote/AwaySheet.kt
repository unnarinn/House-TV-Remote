package app.houseremote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource

/** Asks whether the remote is to flip to [tv], which cannot be reached. */
@Composable
fun ColumnScope.SwitchAnyway(tv: Tv, remotes: Remotes) {
    val look = LocalLook.current
    val color = look.of(tv.saved)
    Words(tv.name, Type.sheetTitle, { look.ink })
    Spacer(Modifier.height(Sizes.sheetTextGap))
    Words(stringResource(R.string.away), Type.sheetText, { look.quiet }, lines = 2)
    Spacer(Modifier.height(Sizes.aboveBoxes))
    val cancel = Answer(R.string.cancel) { remotes.closePanel() }
    val switch =
        Answer(R.string.switch_to_it) {
            remotes.choose(tv)
            remotes.closePanel()
        }
    Row(horizontalArrangement = Arrangement.spacedBy(Sizes.sheetGap)) {
        AnswerKey(cancel, look.raised, look.ink, look.pressed)
        AnswerKey(switch, color.fill, color.onFill)
    }
}
