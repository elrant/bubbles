package team.elrant.bubbles.ui.components

import androidx.compose.runtime.Composable

/** Yes/No prompt shown before quitting from the main window. */
@Composable
fun confirmExitDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    alertDialog(
        onDismissRequest = onDismiss,
        title = { text("Bubbles") },
        text = { text("Are you sure you want to close this window?") },
        confirmButton = { textButton(onClick = onConfirm) { text("Yes") } },
        dismissButton = { textButton(onClick = onDismiss) { text("No") } },
    )
}
