package team.elrant.bubbles.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import team.elrant.bubbles.Bubbles
import team.elrant.bubbles.model.Accent
import team.elrant.bubbles.model.Flavor
import team.elrant.bubbles.model.Settings
import team.elrant.bubbles.ui.components.horizontalDivider
import team.elrant.bubbles.ui.components.outlinedButton
import team.elrant.bubbles.ui.components.outlinedTextField
import team.elrant.bubbles.ui.components.radioButton
import team.elrant.bubbles.ui.components.surface
import team.elrant.bubbles.ui.components.switch
import team.elrant.bubbles.ui.components.text
import team.elrant.bubbles.ui.components.textButton
import team.elrant.bubbles.ui.theme.BubblesTheme
import team.elrant.bubbles.ui.theme.accentColor

/**
 * The settings, shown in the main window in place of the sign-in screen or contact list. Every change is
 * applied and saved immediately.
 *
 * @param bubbles app state whose settings are edited.
 * @param onBack called by the Back button.
 * @param onOpenEncryption called by the button that opens the OMEMO key management; shown only when signed in.
 * @param modifier applied to the screen.
 */
@Composable
fun settingsScreen(bubbles: Bubbles, onBack: () -> Unit, onOpenEncryption: () -> Unit, modifier: Modifier = Modifier) {
    val settings = bubbles.preferences.settings
    val update = bubbles.preferences::update
    val scope = rememberCoroutineScope()
    surface(modifier.fillMaxSize()) {
        Column {
            topBar(onBack)
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                appearanceSection(settings, update)
                horizontalDivider()
                accountSection(
                    savedAddress = bubbles.preferences.savedAddress,
                    signedInAs = bubbles.signedInAccount?.jid?.toString(),
                    onForget = {
                        scope.launch {
                            bubbles.preferences.savedAddress?.let { bubbles.credentials.forget(it) }
                            bubbles.preferences.forgetAddress()
                        }
                    },
                )
                horizontalDivider()
                privacySection(
                    settings,
                    update,
                    canManageKeys = bubbles.signedInAccount != null,
                    onOpenEncryption = onOpenEncryption,
                )
                notificationSection(settings, update)
                horizontalDivider()
                chatSection(settings, update)
            }
        }
    }
}

/** "← Back" and the screen title. */
@Composable
private fun topBar(onBack: () -> Unit) {
    surface(color = BubblesTheme.colors.surfaceVariant) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            textButton(onClick = onBack, label = "← Back")
            text("Settings", style = BubblesTheme.typography.titleMedium)
        }
    }
}

/** A settings section: [title] above its [content]. */
@Composable
private fun section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        text(
            title,
            Modifier.padding(top = 8.dp),
            style = BubblesTheme.typography.titleSmall,
            color = BubblesTheme.colors.primary,
        )
        content()
    }
}

/** Flavor choice and accent swatches. */
@Composable
private fun appearanceSection(settings: Settings, update: ((Settings) -> Settings) -> Unit) {
    section("Appearance") {
        text("Flavor", style = BubblesTheme.typography.labelLarge)
        for (flavor in Flavor.entries) {
            choice(flavor.label, selected = settings.flavor == flavor) { update { it.copy(flavor = flavor) } }
        }
        text("Accent: ${settings.accent.label}", style = BubblesTheme.typography.labelLarge)
        accentSwatches(settings.flavor, settings.accent) { accent -> update { it.copy(accent = accent) } }
    }
}

/** One clickable circle per accent in [flavor]'s colours; [selected] is outlined. */
@Composable
private fun accentSwatches(flavor: Flavor, selected: Accent, onSelect: (Accent) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (accent in Accent.entries) {
            val outline = if (accent == selected) {
                BubblesTheme.colors.onSurface
            } else {
                BubblesTheme.colors.surface
            }
            Box(
                Modifier
                    .size(28.dp)
                    .border(BorderStroke(2.dp, outline), CircleShape)
                    .padding(3.dp)
                    .clip(CircleShape)
                    .background(accentColor(flavor, accent))
                    .selectable(accent == selected, role = Role.RadioButton) { onSelect(accent) },
            )
        }
    }
}

/** The remembered address with a button to forget it and its kept password, and the signed-in account if any. */
@Composable
private fun accountSection(savedAddress: String?, signedInAs: String?, onForget: () -> Unit) {
    section("Account") {
        signedInAs?.let { text("Signed in as $it") }
        text("Remembered address: ${savedAddress ?: "none"}")
        outlinedButton(
            onClick = onForget,
            enabled = savedAddress != null,
            label = "Forget remembered address and password",
        )
    }
}

/** Whether outgoing messages are encrypted, and how new OMEMO devices are treated. */
@Composable
private fun privacySection(
    settings: Settings,
    update: ((Settings) -> Settings) -> Unit,
    canManageKeys: Boolean,
    onOpenEncryption: () -> Unit,
) {
    section("Privacy") {
        toggle("Encrypt messages with OMEMO when the contact supports it", settings.encryptMessages) { on ->
            update { it.copy(encryptMessages = on) }
        }
        toggle("Tell contacts when I've read their messages", settings.sendReadReceipts) { on ->
            update { it.copy(sendReadReceipts = on) }
        }
        toggle("Ask before trusting a contact's new OMEMO device", settings.requireDeviceApproval) { on ->
            update { it.copy(requireDeviceApproval = on) }
        }
        outlinedButton(onClick = onOpenEncryption, enabled = canManageKeys, label = "Manage OMEMO keys…")
        if (!canManageKeys) text("Sign in to manage keys.", style = BubblesTheme.typography.labelSmall)
    }
}

/** What happens when a message arrives. */
@Composable
private fun notificationSection(settings: Settings, update: ((Settings) -> Settings) -> Unit) {
    section("Notifications") {
        toggle("Open the conversation when a message arrives", settings.openOnMessage) { on ->
            update { it.copy(openOnMessage = on) }
        }
        toggle("Bring the conversation to the front", settings.raiseOnMessage) { on ->
            update { it.copy(raiseOnMessage = on) }
        }
        toggle("Flash the window in the taskbar", settings.requestAttention) { on ->
            update { it.copy(requestAttention = on) }
        }
    }
}

/** Sending shortcut, message grouping and time format. */
@Composable
private fun chatSection(settings: Settings, update: ((Settings) -> Settings) -> Unit) {
    section("Chat") {
        choice("Enter sends, Shift+Enter starts a new line", selected = settings.enterSends) {
            update { it.copy(enterSends = true) }
        }
        choice("Ctrl+Enter sends, Enter starts a new line", selected = !settings.enterSends) {
            update { it.copy(enterSends = false) }
        }
        toggle("24-hour clock", settings.use24HourClock) { on -> update { it.copy(use24HourClock = on) } }
        runGapField(settings.runGapMinutes) { minutes -> update { it.copy(runGapMinutes = minutes) } }
    }
}

/**
 * Number field for [Settings.runGapMinutes]. The value is committed through [onCommit] when the field loses
 * focus, clamped to [Settings.RUN_GAP_RANGE]; anything that isn't a number reverts to [current].
 */
@Composable
private fun runGapField(current: Int, onCommit: (Int) -> Unit) {
    var draft by remember(current) { mutableStateOf(current.toString()) }
    outlinedTextField(
        draft, { text -> draft = text.filter(Char::isDigit) },
        Modifier.fillMaxWidth().onFocusChanged { focus ->
            if (!focus.isFocused) {
                val minutes = draft.toIntOrNull()?.coerceIn(Settings.RUN_GAP_RANGE) ?: current
                draft = minutes.toString()
                if (minutes != current) onCommit(minutes)
            }
        },
        label = "Start a new \"says:\" block after (minutes)",
        singleLine = true,
    )
}

/** A radio button row; the whole row is clickable. */
@Composable
private fun choice(text: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        radioButton(selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        text(text)
    }
}

/** A labelled switch; the whole row is clickable. */
@Composable
private fun toggle(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(checked, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        text(text, Modifier.weight(1f))
        switch(checked, onCheckedChange = null)
    }
}
