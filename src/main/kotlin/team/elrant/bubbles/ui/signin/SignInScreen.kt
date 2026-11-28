package team.elrant.bubbles.ui.signin

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import team.elrant.bubbles.Bubbles
import team.elrant.bubbles.SignInException
import team.elrant.bubbles.model.Status
import team.elrant.bubbles.ui.components.alertDialog
import team.elrant.bubbles.ui.components.button
import team.elrant.bubbles.ui.components.checkbox
import team.elrant.bubbles.ui.components.circularProgressIndicator
import team.elrant.bubbles.ui.components.displayPicture
import team.elrant.bubbles.ui.components.outlinedButton
import team.elrant.bubbles.ui.components.outlinedTextField
import team.elrant.bubbles.ui.components.statusDot
import team.elrant.bubbles.ui.components.statusSelector
import team.elrant.bubbles.ui.components.surface
import team.elrant.bubbles.ui.components.text
import team.elrant.bubbles.ui.components.textButton
import team.elrant.bubbles.ui.theme.BubblesTheme

/**
 * Sign-in form, prefilled with the remembered address. While signing in it shows progress with a
 * Cancel button; errors are shown in a dialog. On success [Bubbles.user] is set, which swaps this
 * screen for the contact list. [onOpenSettings] is called by the Settings button.
 */
@Composable
fun signInScreen(bubbles: Bubbles, onOpenSettings: () -> Unit, modifier: Modifier = Modifier) {
    var address by remember { mutableStateOf(bubbles.preferences.savedAddress.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var status by remember { mutableStateOf(Status.Available) }
    var rememberMe by remember { mutableStateOf(bubbles.preferences.savedAddress != null) }
    var rememberPassword by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun signIn() {
        if (busy) return
        if (address.isBlank() || password.isEmpty()) {
            error = "Please enter your address and password."
            return
        }
        busy = true
        job = scope.launch {
            try {
                bubbles.signIn(address.trim(), password, status, rememberMe, rememberPassword)
            } catch (e: SignInException) {
                error = "Could not sign in: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    // A password kept in the keyring fills the form for the remembered address and signs in, once per run, so
    // signing out or coming back from the settings doesn't sign in again.
    LaunchedEffect(Unit) {
        val signInNow = keptPassword(bubbles) {
            password = it
            rememberPassword = true
        }
        if (signInNow) signIn()
    }

    surface(modifier.fillMaxSize()) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            text("Bubbles", style = BubblesTheme.typography.headlineMedium, color = BubblesTheme.colors.primary)
            Spacer(Modifier.height(20.dp))
            displayPicture(address.ifBlank { "?" }, status, 112.dp)
            Spacer(Modifier.height(24.dp))

            if (busy) {
                circularProgressIndicator()
                Spacer(Modifier.height(12.dp))
                text("Signing in…")
                Spacer(Modifier.height(16.dp))
                outlinedButton(onClick = { job?.cancel() }) { text("Cancel") }
            } else {
                signInForm(
                    address = address, onAddress = { address = it },
                    password = password, onPassword = { password = it },
                    status = status, onStatus = { status = it },
                    rememberMe = rememberMe, onRememberMe = { rememberMe = it },
                    rememberPassword = rememberPassword, onRememberPassword = { rememberPassword = it },
                    onSubmit = ::signIn,
                )
                Spacer(Modifier.height(8.dp))
                textButton(onClick = onOpenSettings) { text("Settings") }
            }
        }
    }

    error?.let { message ->
        alertDialog(
            onDismissRequest = { error = null },
            title = { text("Bubbles - Sign-in error") },
            text = { text(message) },
            confirmButton = { textButton(onClick = { error = null }) { text("OK") } },
        )
    }
}

/**
 * Passes the password kept for the remembered address, if any, to [onFound]. Returns whether to sign in with it
 * right away, which happens only the first time per run.
 */
private suspend fun keptPassword(bubbles: Bubbles, onFound: (String) -> Unit): Boolean {
    val kept = bubbles.preferences.savedAddress?.let { bubbles.credentials.saved(it) } ?: return false
    onFound(kept)
    return bubbles.credentials.claimAutoSignIn()
}

/** Stateless address/password/status/"Remember me"/"Remember password" fields; Enter in either text field submits. */
@Composable
private fun signInForm(
    address: String,
    onAddress: (String) -> Unit,
    password: String,
    onPassword: (String) -> Unit,
    status: Status,
    onStatus: (Status) -> Unit,
    rememberMe: Boolean,
    onRememberMe: (Boolean) -> Unit,
    rememberPassword: Boolean,
    onRememberPassword: (Boolean) -> Unit,
    onSubmit: () -> Unit,
) {
    val submit = KeyboardActions(onDone = { onSubmit() })
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        outlinedTextField(
            address, onAddress, Modifier.fillMaxWidth(),
            label = { text("Address") }, placeholder = { text("name@example.org") }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = submit,
        )
        outlinedTextField(
            password, onPassword, Modifier.fillMaxWidth(),
            label = { text("Password") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = submit,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            text("Sign in as:", color = BubblesTheme.colors.onSurfaceVariant)
            Spacer(Modifier.width(4.dp))
            statusSelector(onSelect = onStatus) {
                statusDot(status)
                Spacer(Modifier.width(6.dp))
                text(status.label)
            }
        }
        // Pull the checkbox's built-in touch padding back so it lines up with the fields.
        Row(Modifier.offset(x = (-12).dp), verticalAlignment = Alignment.CenterVertically) {
            checkbox(rememberMe, onRememberMe)
            text("Remember me")
        }
        Row(Modifier.offset(x = (-12).dp), verticalAlignment = Alignment.CenterVertically) {
            checkbox(rememberPassword, onRememberPassword)
            text("Remember password in the system keyring")
        }
        button(onClick = onSubmit, modifier = Modifier.align(Alignment.CenterHorizontally)) { text("Sign in") }
    }
}
