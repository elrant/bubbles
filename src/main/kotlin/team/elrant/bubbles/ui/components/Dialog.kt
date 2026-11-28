package team.elrant.bubbles.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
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

/**
 * A modal box over the window with an optional title, a message and up to two buttons. Escape and a click outside
 * call [onDismissRequest].
 *
 * @param onDismissRequest called when the user closes the dialog without choosing.
 * @param confirmButton the main button, shown last.
 * @param modifier applied to the box.
 * @param dismissButton the other button, shown before [confirmButton].
 * @param title the heading.
 * @param message a line or paragraph of text; shown above [content].
 * @param content anything else, e.g. a form field.
 */
@Composable
fun alertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: String? = null,
    message: String? = null,
    content: (@Composable () -> Unit)? = null,
) {
    Dialog(onDismissRequest = onDismissRequest) {
        surface(
            modifier
                .widthIn(min = 280.dp, max = 560.dp)
                .semantics { paneTitle = "Dialog" }
                .dismissOnEscape(onDismissRequest),
            shape = BubblesTheme.shapes.extraLarge,
            color = BubblesTheme.colors.surfaceContainerHigh,
            shadowElevation = 6.dp,
        ) {
            Column(Modifier.padding(24.dp)) {
                dialogText(title, message, content)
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

/** Calls [onDismiss] when Escape is released while anything inside has the focus. */
private fun Modifier.dismissOnEscape(onDismiss: () -> Unit): Modifier = onPreviewKeyEvent {
    val escape = it.key == Key.Escape
    if (escape && it.type == KeyEventType.KeyUp) onDismiss()
    escape
}

/** The part of a dialog above its buttons: [title], [message] and [content], with the spacing between them. */
@Composable
private fun dialogText(title: String?, message: String?, content: (@Composable () -> Unit)?) {
    val colors = BubblesTheme.colors
    val typography = BubblesTheme.typography
    Column {
        if (title != null) {
            text(title, color = colors.onSurface, style = typography.titleLarge)
            Spacer(Modifier.height(16.dp))
        }
        if (message != null) text(message, color = colors.onSurfaceVariant, style = typography.bodyMedium)
        content?.invoke()
        if (title != null || message != null || content != null) Spacer(Modifier.height(24.dp))
    }
}
