package app.houseremote

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.houseremote.protocol.CODE_LENGTH

/** The keys for a code, six in a row. The last row has four, and Erase in the room of two more. */
private val DIGITS = listOf("123456", "7890")
private val DIGITS_AND_LETTERS = listOf("123456", "7890AB", "CDEF")

/** Typing the code that the TV shows. */
@Composable
fun ColumnScope.CodeEntry(panel: Panel.Code, remotes: Remotes) {
    val look = LocalLook.current
    val tvs by remotes.tvs.collectAsStateWithLifecycle()
    val current by remotes.current.collectAsStateWithLifecycle()
    val tv = tvs.find { it.isMeantBy(panel.tv) } ?: current // a new TV has no colour yet
    Words(panel.tv.name, Type.sheetTitle, { look.ink })
    Spacer(Modifier.height(Sizes.sheetTextGap))
    Words(
        stringResource(if (panel.wrong) R.string.wrong_code else R.string.enter_code),
        Type.sheetText,
        { look.quiet },
        lines = 2,
    )
    Spacer(Modifier.height(Sizes.underText))
    Boxes(panel, look.of(tv?.saved).plain)
    Spacer(Modifier.height(Sizes.underBoxes))
    CodeKeys(if (panel.forApps) DIGITS else DIGITS_AND_LETTERS, remotes)
}

@Composable
private fun Boxes(panel: Panel.Code, tint: Color) {
    val look = LocalLook.current
    val shape = RoundedCornerShape(Sizes.boxCorner)
    Row(horizontalArrangement = Arrangement.spacedBy(Sizes.sheetGap)) {
        repeat(CODE_LENGTH) { i ->
            val next = panel.ready && i == panel.code.length
            Box(
                Modifier.weight(1f)
                    .height(Sizes.box)
                    .background(look.screen, shape)
                    .border(Sizes.boxLine, if (next) tint else Color.Transparent, shape),
                Alignment.Center,
            ) {
                panel.code.getOrNull(i)?.let { Words(it.toString(), Type.code, { look.ink }) }
            }
        }
    }
}

@Composable
private fun CodeKeys(rows: List<String>, remotes: Remotes) {
    val look = LocalLook.current
    Column(verticalArrangement = Arrangement.spacedBy(Sizes.sheetGap)) {
        for (row in rows) Row(
            horizontalArrangement = Arrangement.spacedBy(Sizes.sheetGap),
        ) {
            for (letter in row) Key(
                letter.toString(),
                Modifier.weight(1f).height(Sizes.codeKey),
                { look.raised },
                pressedCorner = Sizes.pressedCodeKey,
                onKey = { remotes.type(letter) },
            ) {
                Words(letter.toString(), Type.codeKey, { look.ink })
            }
            if (row == rows.last())
                Key(
                    stringResource(R.string.erase),
                    Modifier.weight(2f).height(Sizes.codeKey),
                    { look.raised },
                    pressedCorner = Sizes.pressedCodeKey,
                    onKey = { remotes.erase() },
                ) {
                    Icon(R.drawable.erase, Sizes.eraseIcon, { look.ink })
                }
        }
    }
}
