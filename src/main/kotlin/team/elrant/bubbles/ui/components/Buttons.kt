package team.elrant.bubbles.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import team.elrant.bubbles.ui.theme.BubblesTheme
import team.elrant.bubbles.ui.theme.LocalContentColor
import team.elrant.bubbles.ui.theme.LocalTextStyle

/** How much of the content and container colour remains when a control is disabled. */
private const val DISABLED_CONTENT_ALPHA = 0.38f
private const val DISABLED_CONTAINER_ALPHA = 0.12f

/**
 * The shared body of the three button kinds: a pill that is clickable and focusable, with its content centred.
 *
 * @param onClick called when pressed.
 * @param container the fill, or [Color.Transparent].
 * @param contentColor the colour of the label.
 * @param borderColor the colour of a one-dp outline, or `null` for none.
 * @param padding space between the edge and the label.
 * @param modifier applied to the pill.
 * @param enabled whether it reacts; disabled buttons are dimmed.
 * @param content the label.
 */
@Composable
private fun buttonBody(
    onClick: () -> Unit,
    container: Color,
    contentColor: Color,
    borderColor: Color?,
    padding: PaddingValues,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = BubblesTheme.colors
    val dimmed = colors.onSurface.copy(DISABLED_CONTAINER_ALPHA)
    val fill = if (enabled || container == Color.Transparent) container else dimmed
    val ink = if (enabled) contentColor else colors.onSurface.copy(DISABLED_CONTENT_ALPHA)
    val outline = borderColor?.let { if (enabled) it else dimmed }
    Row(
        modifier
            .defaultMinSize(minHeight = 40.dp)
            .clip(PillShape)
            .background(fill)
            .let { if (outline != null) it.border(1.dp, outline, PillShape) else it }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(padding),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides ink,
            LocalTextStyle provides BubblesTheme.typography.labelLarge,
        ) { content() }
    }
}

/** Padding of the filled and outlined buttons. */
private val WidePadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp)

/** Padding of the text button. */
private val NarrowPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)

/**
 * The main action: a button filled with the accent colour.
 *
 * @param onClick called when pressed.
 * @param modifier applied to the button.
 * @param enabled whether it reacts.
 * @param content the label.
 */
@Composable
fun button(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = BubblesTheme.colors
    buttonBody(onClick, colors.primary, colors.onPrimary, null, WidePadding, modifier, enabled, content)
}

/**
 * A secondary action: a button with an outline and no fill.
 *
 * @param onClick called when pressed.
 * @param modifier applied to the button.
 * @param enabled whether it reacts.
 * @param content the label.
 */
@Composable
fun outlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = BubblesTheme.colors
    buttonBody(onClick, Color.Transparent, colors.primary, colors.outline, WidePadding, modifier, enabled, content)
}

/**
 * A low-emphasis action: only the label in the accent colour.
 *
 * @param onClick called when pressed.
 * @param modifier applied to the button.
 * @param enabled whether it reacts.
 * @param content the label.
 */
@Composable
fun textButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    buttonBody(
        onClick, Color.Transparent, BubblesTheme.colors.primary, null, NarrowPadding, modifier, enabled, content,
    )
}
