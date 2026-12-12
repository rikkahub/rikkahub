package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import kotlinx.coroutines.flow.drop
import me.rerere.bettertext.highlight.CodeHighlighter
import me.rerere.bettertext.highlight.LocalCodeHighlighter
import me.rerere.bettertext.highlight.MAX_HIGHLIGHTED_LENGTH
import me.rerere.bettertext.highlight.buildHighlightText
import me.rerere.rikkahub.ui.theme.AtomOneDarkPalette
import me.rerere.rikkahub.ui.theme.AtomOneLightPalette
import me.rerere.rikkahub.ui.theme.JetbrainsMono
import me.rerere.rikkahub.ui.theme.LocalDarkMode

/**
 * Highlights the text of a text field as code. Text longer than [MAX_HIGHLIGHTED_LENGTH] is shown
 * unhighlighted: it's highlighted on the main thread on every change, and a long script with
 * thousands of spans also makes the field's layout slow enough to freeze the app.
 */
data class HighlightCodeOutputTransformation(
    val language: String,
    val highlighter: CodeHighlighter,
    val darkMode: Boolean,
) : OutputTransformation {
    override fun TextFieldBuffer.transformOutput() {
        if (length == 0 || length > MAX_HIGHLIGHTED_LENGTH) return
        val palette = if (darkMode) AtomOneDarkPalette else AtomOneLightPalette
        val highlighted = try {
            buildAnnotatedString {
                highlighter.highlight(asCharSequence().toString(), language).forEach {
                    buildHighlightText(it, palette)
                }
            }
        } catch (e: Exception) {
            return
        }
        // The tokens cover the text exactly, but don't add a style past the end if they don't.
        highlighted.spanStyles.forEach { range ->
            if (range.end <= length) addStyle(range.item, range.start, range.end)
        }
    }
}

/**
 * An outlined text field that edits [value] as code in [language], highlighted and in a monospace
 * font.
 *
 * [onValueChange] must update [value] right away (such as by setting a state): a [value] that
 * differs from the last text sent through it is treated as a change from outside, and replaces
 * the text in the field.
 */
@Composable
fun CodeTextField(
    value: String,
    onValueChange: (String) -> Unit,
    language: String,
    modifier: Modifier = Modifier,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    lineLimits: TextFieldLineLimits = TextFieldLineLimits.MultiLine(),
    textStyle: TextStyle = LocalTextStyle.current,
) {
    // Not rememberTextFieldState: it writes the whole text and its undo history to the saved
    // state, and a long script then throws TransactionTooLargeException when the app goes to the
    // background. The text is already saved through onValueChange.
    val state = remember { TextFieldState(value) }
    val lastSent = remember { arrayOf(value) }
    val currentOnValueChange by rememberUpdatedState(onValueChange)

    LaunchedEffect(value) {
        if (value != lastSent[0]) {
            lastSent[0] = value
            state.setTextAndPlaceCursorAtEnd(value)
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }
            .drop(1)
            .collect {
                if (it != lastSent[0]) {
                    lastSent[0] = it
                    currentOnValueChange(it)
                }
            }
    }

    val highlighter = LocalCodeHighlighter.current
    val darkMode = LocalDarkMode.current
    val outputTransformation = remember(language, highlighter, darkMode) {
        HighlightCodeOutputTransformation(language, highlighter, darkMode)
    }

    OutlinedTextField(
        state = state,
        modifier = modifier,
        label = label?.let { { it() } },
        placeholder = placeholder,
        supportingText = supportingText,
        isError = isError,
        outputTransformation = outputTransformation,
        lineLimits = lineLimits,
        textStyle = textStyle.merge(fontFamily = JetbrainsMono),
    )
}
