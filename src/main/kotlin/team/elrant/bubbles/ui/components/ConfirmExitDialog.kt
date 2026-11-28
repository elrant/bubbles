package team.elrant.bubbles.ui.components

import androidx.compose.runtime.Composable

/** Yes/No prompt shown before quitting from the main window. */
@Composable
fun confirmExitDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    alertDialog(
        onDismissRequest = onDismiss,
        title = "Bubbles",
        message = "Are you sure you want to close this window?",
        confirmButton = { textButton(onClick = onConfirm, label = "Yes") },
        dismissButton = { textButton(onClick = onDismiss, label = "No") },
    )
}
