package app.houseremote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics

/** One of the two answers to a [Question]. [width] is how wide it is beside the other one. */
class Answer(val word: Int, val width: Float = 1f, val onPick: () -> Unit)

/** What is asked about [tv]. The answer [yes] has its colour. */
class Question(val tv: Tv, val title: String, val text: String, val no: Answer, val yes: Answer)

/** Asks [question] in the middle of the screen, over everything else. Touching beside it closes it. */
@Composable
fun Popup(question: Question?, remotes: Remotes) {
    val look = LocalLook.current
    val focus = LocalFocusManager.current
    // The phone's keyboard would cover the answers. It may be up for a name or a search in the sheet beneath.
    LaunchedEffect(question != null) { if (question != null) focus.clearFocus() }
    var last by remember { mutableStateOf<Question?>(null) }
    if (question != null) last = question // what it says while it goes away
    AnimatedVisibility(question != null, enter = fadeIn(tween(200)), exit = fadeOut(tween(120))) {
        val shown = last ?: return@AnimatedVisibility
        Box(
            Modifier.fillMaxSize()
                .background(look.underPopup)
                .semantics { paneTitle = shown.title }
                .pointerInput(Unit) { detectTapGestures { remotes.closePanel() } },
            Alignment.Center,
        ) {
            val shape = RoundedCornerShape(Sizes.popupCorner)
            Column(
                Modifier.animateEnterExit(scaleIn(tween(300, easing = Settle), .94f))
                    .padding(horizontal = Sizes.popupSide)
                    .widthIn(max = Sizes.widest - Sizes.popupSide * 2)
                    .then(look.menuShadow?.let { Modifier.dropShadow(shape, it) } ?: Modifier)
                    .background(look.menu, shape)
                    .pointerInput(Unit) { detectTapGestures {} } // a touch beside the answers does not close it
                    .padding(horizontal = Sizes.popupInside)
                    .padding(top = Sizes.popupTop, bottom = Sizes.popupInside),
            ) {
                val beside = Modifier.padding(horizontal = Sizes.besideHeading)
                Words(shown.title, Type.question, { look.ink }, beside, lines = Int.MAX_VALUE)
                Spacer(Modifier.height(Sizes.sheetTextGap))
                Words(shown.text, Type.explanation, { look.quiet }, beside, lines = Int.MAX_VALUE)
                Spacer(Modifier.height(Sizes.aboveBoxes))
                Row(horizontalArrangement = Arrangement.spacedBy(Sizes.sheetGap)) {
                    val color = look.of(shown.tv.saved)
                    AnswerKey(shown.no, look.pressedRow.compositeOver(look.menu), look.ink)
                    AnswerKey(shown.yes, color.fill, color.onFill)
                }
            }
            NoTouchWhileMoving()
        }
    }
}

@Composable
private fun RowScope.AnswerKey(answer: Answer, surface: Color, ink: Color) {
    val look = LocalLook.current
    val name = stringResource(answer.word)
    Key(
        name,
        Modifier.weight(answer.width).height(Sizes.answer),
        { surface },
        { look.pressedArrow.compositeOver(surface) },
        onKey = { answer.onPick() },
    ) {
        Words(name, Type.answer, { ink }, lines = 2)
    }
}
