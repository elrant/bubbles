package team.elrant.bubbles.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import team.elrant.bubbles.ui.theme.BubblesTheme
import team.elrant.bubbles.ui.theme.LocalContentColor
import team.elrant.bubbles.ui.theme.LocalTextStyle

/** The least height of a field, so a lone hint is centred and a shrunk label plus text fills it. */
private val FIELD_HEIGHT = 56.dp

/**
 * A text field with an outline. A [label] sits inside the field as a hint while it is empty and unfocused, and
 * shrinks above the text otherwise; a [placeholder] shows while the field is empty and focused (or has no label).
 *
 * @param value the text.
 * @param onValueChange called with the new text on every edit.
 * @param modifier applied to the field.
 * @param enabled whether the text can be edited.
 * @param label names the field.
 * @param placeholder an example of what to type.
 * @param singleLine whether Enter is ignored and the text stays on one line.
 * @param minLines the fewest lines to make room for.
 * @param maxLines the most lines before the text scrolls.
 * @param visualTransformation e.g. masks a password.
 * @param keyboardOptions the kind of keyboard and Enter action.
 * @param keyboardActions what the Enter action does.
 */
@Composable
fun outlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val colors = BubblesTheme.colors
    val typography = BubblesTheme.typography
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    BasicTextField(
        value,
        onValueChange,
        modifier.defaultMinSize(minWidth = 280.dp),
        enabled = enabled,
        textStyle = typography.bodyLarge.copy(color = colors.onSurface),
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        visualTransformation = visualTransformation,
        interactionSource = interaction,
        cursorBrush = SolidColor(colors.primary),
        decorationBox = { inner -> fieldFrame(value, label, placeholder, focused, inner) },
    )
}

/**
 * The outline of an [outlinedTextField] around its text [inner]: thicker and in the accent colour while [focused],
 * with the [label] or [placeholder] as a hint while the field is empty.
 */
@Composable
private fun fieldFrame(
    value: String,
    label: (@Composable () -> Unit)?,
    placeholder: (@Composable () -> Unit)?,
    focused: Boolean,
    inner: @Composable () -> Unit,
) {
    val colors = BubblesTheme.colors
    val outline = if (focused) colors.primary else colors.outline
    val hint = when {
        value.isNotEmpty() -> null
        label != null && !focused -> label
        else -> placeholder
    }
    Column(
        Modifier
            .border(if (focused) 2.dp else 1.dp, outline, BubblesTheme.shapes.extraSmall)
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .defaultMinSize(minHeight = FIELD_HEIGHT),
        verticalArrangement = Arrangement.Center,
    ) {
        if (label != null && (focused || value.isNotEmpty())) shrunkLabel(label, focused)
        Box {
            if (hint != null) hintText(hint)
            inner()
        }
    }
}

/** The small [label] above the text of a field that is focused or filled; accent-coloured while focused. */
@Composable
private fun shrunkLabel(label: @Composable () -> Unit, focused: Boolean) {
    val colors = BubblesTheme.colors
    CompositionLocalProvider(
        LocalTextStyle provides BubblesTheme.typography.bodySmall,
        LocalContentColor provides if (focused) colors.primary else colors.onSurfaceVariant,
    ) { label() }
}

/** A [hint] (label or placeholder) in the text size and the secondary colour, shown while a field is empty. */
@Composable
private fun hintText(hint: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalTextStyle provides BubblesTheme.typography.bodyLarge,
        LocalContentColor provides BubblesTheme.colors.onSurfaceVariant,
    ) { hint() }
}
