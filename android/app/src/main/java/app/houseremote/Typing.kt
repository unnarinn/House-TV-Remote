package app.houseremote

import android.view.inputmethod.EditorInfo
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imeAnimationSource
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import app.houseremote.protocol.TvConnection
import app.houseremote.protocol.TvField
import app.houseremote.protocol.Writing

/** One dot for each letter, so that the cursor keeps its place. */
private val Dots = OutputTransformation { for (letter in 0 until length) replace(letter, letter + 1, "•") }

/**
 * The text field that is open on the TV, on top of the phone's own keyboard. What is typed in it is typed on the TV.
 * [close] is called when the keyboard is put away.
 */
@Composable
fun BoxScope.TypingBar(field: TvField?, tint: Color, connection: TvConnection?, close: () -> Unit) {
    var last by remember { mutableStateOf(field) }
    if (field != null) last = field // what is on the screen while it goes away
    AnimatedVisibility(
        field != null,
        Modifier.align(Alignment.BottomCenter),
        enter = fadeIn(tween(200)) + slideInVertically(tween(400, easing = Settle)) { it },
        exit = fadeOut(tween(150)),
    ) {
        val shown = last ?: return@AnimatedVisibility
        val text = remember { TextFieldState() }
        LaunchedEffect(field) {
            if (field == null) return@LaunchedEffect
            // Not the text of the field: Android may be building the screen anew in the middle of a word.
            text.setTextAndPlaceCursorAtEnd(connection?.typed.orEmpty())
            snapshotFlow { text.text.toString() }.collect { connection?.write(field, it) }
        }
        ClosesWithTheKeyboard(close)
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) { focus.requestFocus() }
        val look = LocalLook.current
        val spoken = shown.hint.ifEmpty { stringResource(R.string.keyboard) }
        BasicTextField(
            text,
            Modifier.widthIn(max = Sizes.widest)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = Sizes.sheetSide, vertical = Sizes.aroundTyping)
                .fillMaxWidth()
                .height(Sizes.typing)
                .background(look.raised, CircleShape)
                .padding(horizontal = Sizes.besideTyped)
                .focusRequester(focus)
                .semantics { contentDescription = spoken },
            enabled = field != null, // a field that is not enabled lets go of the keyboard
            textStyle = Type.typed.copy(color = look.ink),
            keyboardOptions = shown.keyboard(),
            onKeyboardAction = {
                if (field != null) {
                    connection?.write(field, text.text.toString()) // the last letter may not have been sent yet
                    connection?.enter(field)
                }
            },
            lineLimits = TextFieldLineLimits.SingleLine,
            cursorBrush = SolidColor(tint),
            outputTransformation = Dots.takeIf { shown.isSecret },
            decorator = { letters ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (text.text.isEmpty()) Words(shown.hint, Type.typed, look.quiet)
                    letters()
                }
            },
        )
    }
}

/**
 * Calls [close] as the keyboard starts to go away. One that floats takes no room, and is then only known to be gone.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClosesWithTheKeyboard(close: () -> Unit) {
    val density = LocalDensity.current
    val isLeaving =
        WindowInsets.imeAnimationSource.getBottom(density) > 0 &&
            WindowInsets.imeAnimationTarget.getBottom(density) == 0
    val isUp = WindowInsets.isImeVisible && !isLeaving
    var wasUp by remember { mutableStateOf(false) }
    LaunchedEffect(isUp) { if (isUp) wasUp = true else if (wasUp) close() }
}

/** The phone's keyboard for this field: its letters, and what stands on its Enter key. */
private fun TvField.keyboard() =
    KeyboardOptions(
        autoCorrectEnabled = writing == Writing.Words,
        keyboardType =
            when (writing) {
                Writing.Words -> KeyboardType.Text
                Writing.Exact -> if (isSecret) KeyboardType.Password else KeyboardType.PasswordVisible
                Writing.Email -> KeyboardType.Email
                Writing.Link -> KeyboardType.Uri
                Writing.Number -> if (isSecret) KeyboardType.NumberPassword else KeyboardType.Number
            },
        imeAction =
            when (action) {
                EditorInfo.IME_ACTION_GO -> ImeAction.Go
                EditorInfo.IME_ACTION_SEARCH -> ImeAction.Search
                EditorInfo.IME_ACTION_SEND -> ImeAction.Send
                EditorInfo.IME_ACTION_NEXT -> ImeAction.Next
                EditorInfo.IME_ACTION_DONE -> ImeAction.Done
                EditorInfo.IME_ACTION_PREVIOUS -> ImeAction.Previous
                else -> ImeAction.Done
            },
    )
