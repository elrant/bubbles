package team.elrant.bubbles.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import team.elrant.bubbles.ui.theme.BubblesTheme
import team.elrant.bubbles.ui.theme.LocalContentColor
import team.elrant.bubbles.ui.theme.LocalTextStyle

/** How much of its colour a disabled item keeps. */
private const val DISABLED_ALPHA = 0.38f

/**
 * Places a menu just below its anchor, or above it when there is no room, and keeps it inside the window.
 */
private object BelowAnchor : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x = anchorBounds.left.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val below = anchorBounds.bottom
        val fitsBelow = below + popupContentSize.height <= windowSize.height
        val y = if (fitsBelow) below else (anchorBounds.top - popupContentSize.height).coerceAtLeast(0)
        return IntOffset(x, y)
    }
}

/**
 * A pop-up list of [dropdownMenuItem]s anchored to the place where it is called. Escape and a click outside call
 * [onDismissRequest].
 *
 * @param expanded whether the menu is open.
 * @param onDismissRequest called when the user closes the menu without choosing.
 * @param modifier applied to the menu.
 * @param content the items.
 */
@Composable
fun dropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!expanded) return
    val colors = BubblesTheme.colors
    Popup(BelowAnchor, onDismissRequest, PopupProperties(focusable = true)) {
        surface(
            modifier.defaultMinSize(minWidth = 112.dp),
            shape = BubblesTheme.shapes.extraSmall,
            color = colors.surfaceContainer,
            shadowElevation = 3.dp,
        ) {
            Column(Modifier.width(IntrinsicSize.Max).padding(vertical = 8.dp), content = content)
        }
    }
}

/**
 * One row of a [dropdownMenu].
 *
 * @param text the label.
 * @param onClick called when chosen.
 * @param modifier applied to the row.
 * @param enabled whether it reacts.
 */
@Composable
fun dropdownMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = BubblesTheme.colors
    val ink = if (enabled) colors.onSurface else colors.onSurface.copy(DISABLED_ALPHA)
    Box(
        modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides ink,
            LocalTextStyle provides BubblesTheme.typography.bodyLarge,
        ) { text() }
    }
}
