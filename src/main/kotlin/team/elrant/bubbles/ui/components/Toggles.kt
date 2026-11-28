package team.elrant.bubbles.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import team.elrant.bubbles.ui.theme.BubblesTheme

/** How much of its colour a disabled toggle keeps. */
private const val DISABLED_ALPHA = 0.38f

/**
 * Applies [onChange] as a toggle gesture with [role] when it is given; otherwise the toggle is only a picture of
 * [checked] and an enclosing row handles the input.
 */
private fun Modifier.toggle(checked: Boolean, enabled: Boolean, role: Role, onChange: ((Boolean) -> Unit)?) =
    if (onChange == null) this else toggleable(checked, enabled, role, onValueChange = onChange)

/**
 * A square box that is ticked when [checked].
 *
 * @param checked whether it is ticked.
 * @param onCheckedChange called with the new state when toggled; `null` if an enclosing control handles input.
 * @param modifier applied to the box.
 * @param enabled whether it reacts.
 */
@Composable
fun checkbox(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = BubblesTheme.colors
    val tone = if (enabled) colors.primary else colors.onSurface.copy(DISABLED_ALPHA)
    val ink = colors.onPrimary
    Box(modifier.toggle(checked, enabled, Role.Checkbox, onCheckedChange).padding(11.dp)) {
        val shape = RoundedCornerShape(2.dp)
        Canvas(
            Modifier
                .size(18.dp)
                .background(if (checked) tone else Color.Transparent, shape)
                .border(2.dp, if (checked) tone else colors.onSurfaceVariant, shape),
        ) {
            if (checked) {
                val tick = Path().apply {
                    moveTo(size.width * 0.22f, size.height * 0.52f)
                    lineTo(size.width * 0.42f, size.height * 0.72f)
                    lineTo(size.width * 0.78f, size.height * 0.30f)
                }
                drawPath(tick, ink, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
            }
        }
    }
}

/**
 * A round button that is filled when [selected].
 *
 * @param selected whether it is the chosen option.
 * @param onClick called when chosen; `null` if an enclosing control handles input.
 * @param modifier applied to the button.
 * @param enabled whether it reacts.
 */
@Composable
fun radioButton(selected: Boolean, onClick: (() -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val colors = BubblesTheme.colors
    val tone = when {
        !enabled -> colors.onSurface.copy(DISABLED_ALPHA)
        selected -> colors.primary
        else -> colors.onSurfaceVariant
    }
    val base = onClick?.let { modifier.selectable(selected, enabled, Role.RadioButton, onClick = it) } ?: modifier
    Box(base.padding(10.dp)) {
        Box(Modifier.size(20.dp).border(2.dp, tone, CircleShape), contentAlignment = Alignment.Center) {
            if (selected) Box(Modifier.size(10.dp).background(tone, CircleShape))
        }
    }
}

/**
 * An on/off switch.
 *
 * @param checked whether it is on.
 * @param onCheckedChange called with the new state when toggled; `null` if an enclosing control handles input.
 * @param modifier applied to the switch.
 * @param enabled whether it reacts.
 */
@Composable
fun switch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(modifier.toggle(checked, enabled, Role.Switch, onCheckedChange).padding(4.dp)) { switchBody(checked, enabled) }
}

/** The track and thumb of a [switch]. */
@Composable
private fun switchBody(checked: Boolean, enabled: Boolean) {
    val colors = BubblesTheme.colors
    val alpha = if (enabled) 1f else DISABLED_ALPHA
    val track = if (checked) colors.primary else colors.surfaceVariant
    val rim = if (checked) Color.Transparent else colors.outline
    Box(
        Modifier
            .size(width = 52.dp, height = 32.dp)
            .background(track.copy(alpha = alpha), CircleShape)
            .border(2.dp, rim.copy(alpha), CircleShape),
    ) {
        val thumb = if (checked) colors.onPrimary else colors.outline
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .padding(start = if (checked) 24.dp else 6.dp)
                .size(if (checked) 20.dp else 16.dp)
                .background(thumb.copy(alpha), CircleShape),
        )
    }
}
