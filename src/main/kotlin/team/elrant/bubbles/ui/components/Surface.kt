package team.elrant.bubbles.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import team.elrant.bubbles.ui.theme.BubblesTheme
import team.elrant.bubbles.ui.theme.LocalContentColor
import team.elrant.bubbles.ui.theme.contentColorFor

/**
 * A filled area that sets the content colour for what it contains.
 *
 * @param modifier applied to the area.
 * @param shape the outline; content is clipped to it.
 * @param color the fill.
 * @param contentColor the colour of text inside; the matching "on" colour of [color] by default.
 * @param shadowElevation how far the area floats above its surroundings.
 * @param content what to show.
 */
@Composable
fun surface(
    modifier: Modifier = Modifier,
    shape: Shape = RectangleShape,
    color: Color = BubblesTheme.colors.surface,
    contentColor: Color = contentColorFor(color),
    shadowElevation: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalContentColor provides contentColor) {
        Box(modifier.shadow(shadowElevation, shape).clip(shape).background(color, shape)) { content() }
    }
}

/**
 * A thin horizontal line across the available width.
 *
 * @param modifier applied to the line.
 * @param thickness the height of the line.
 * @param color the colour of the line.
 */
@Composable
fun horizontalDivider(
    modifier: Modifier = Modifier,
    thickness: Dp = 1.dp,
    color: Color = BubblesTheme.colors.outlineVariant,
) {
    Box(modifier.fillMaxWidth().height(thickness).background(color))
}

/**
 * A thin vertical line across the available height.
 *
 * @param modifier applied to the line.
 * @param thickness the width of the line.
 * @param color the colour of the line.
 */
@Composable
fun verticalDivider(
    modifier: Modifier = Modifier,
    thickness: Dp = 1.dp,
    color: Color = BubblesTheme.colors.outlineVariant,
) {
    Box(modifier.fillMaxHeight().width(thickness).background(color))
}

/** The corner radius of the pill-shaped buttons. */
internal val PillShape = RoundedCornerShape(percent = 50)
