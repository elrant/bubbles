package team.elrant.bubbles.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import team.elrant.bubbles.ui.theme.BubblesTheme
import team.elrant.bubbles.ui.theme.LocalContentColor
import team.elrant.bubbles.ui.theme.LocalTextStyle

/**
 * A modal box over the window with an optional title, a message and up to two buttons. Escape and a click outside
 * call [onDismissRequest].
 *
 * @param onDismissRequest called when the user closes the dialog without choosing.
 * @param confirmButton the main button, shown last.
 * @param modifier applied to the box.
 * @param dismissButton the other button, shown before [confirmButton].
 * @param title the heading.
 * @param text the message or a form.
 */
@Composable
fun alertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    val colors = BubblesTheme.colors
    Dialog(onDismissRequest = onDismissRequest) {
        surface(
            modifier
                .widthIn(min = 280.dp, max = 560.dp)
                .semantics { paneTitle = "Dialog" }
                .onPreviewKeyEvent {
                    val escape = it.key == Key.Escape
                    if (escape && it.type == KeyEventType.KeyUp) onDismissRequest()
                    escape
                },
            shape = BubblesTheme.shapes.extraLarge,
            color = colors.surfaceContainerHigh,
            shadowElevation = 6.dp,
        ) {
            Column(Modifier.padding(24.dp)) {
                if (title != null) {
                    CompositionLocalProvider(
                        LocalTextStyle provides BubblesTheme.typography.titleLarge,
                        LocalContentColor provides colors.onSurface,
                    ) { title() }
                    Spacer(Modifier.height(16.dp))
                }
                if (text != null) {
                    CompositionLocalProvider(
                        LocalTextStyle provides BubblesTheme.typography.bodyMedium,
                        LocalContentColor provides colors.onSurfaceVariant,
                    ) { Column(Modifier.fillMaxWidth().defaultMinSize(minHeight = 1.dp)) { text() } }
                    Spacer(Modifier.height(24.dp))
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    dismissButton?.invoke()
                    confirmButton()
                }
            }
        }
    }
}
