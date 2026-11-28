package team.elrant.bubbles.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import team.elrant.bubbles.ui.theme.BubblesTheme

/** One turn of the spinner, in milliseconds. */
private const val TURN_MILLIS = 1_400

/** The length of the visible part of the ring, in degrees, at its shortest and longest. */
private const val SHORTEST_ARC = 40f
private const val LONGEST_ARC = 270f

/**
 * A ring that spins while something of unknown length is in progress.
 *
 * @param modifier applied to the ring; give it a size to change the default 48 dp.
 * @param color the colour of the ring.
 * @param strokeWidth how thick the ring is.
 */
@Composable
fun circularProgressIndicator(
    modifier: Modifier = Modifier,
    color: Color = BubblesTheme.colors.primary,
    strokeWidth: Dp = 4.dp,
) {
    val transition = rememberInfiniteTransition(label = "spinner")
    val turn by transition.animateFloat(
        0f, 360f, infiniteRepeatable(tween(TURN_MILLIS, easing = LinearEasing)), label = "turn",
    )
    val arc by transition.animateFloat(
        SHORTEST_ARC, LONGEST_ARC, infiniteRepeatable(tween(TURN_MILLIS), RepeatMode.Reverse), label = "arc",
    )
    Canvas(modifier.size(48.dp).semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }) {
        val stroke = strokeWidth.toPx()
        val inset = stroke / 2
        drawArc(
            color, turn, arc, useCenter = false,
            topLeft = Offset(inset, inset), size = Size(size.width - stroke, size.height - stroke),
            style = Stroke(stroke, cap = StrokeCap.Round),
        )
    }
}
