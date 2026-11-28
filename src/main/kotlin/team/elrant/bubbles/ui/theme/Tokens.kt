package team.elrant.bubbles.ui.theme

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The colours every component draws from; components never use a literal colour (BUB-12).
 *
 * The role names follow Material's so call sites read the same, but nothing here depends on Material.
 *
 * @property primary accent colour: filled buttons, focused outlines, checked toggles.
 * @property onPrimary content drawn on [primary].
 * @property primaryContainer a quieter accent surface, e.g. a selected row.
 * @property onPrimaryContainer content drawn on [primaryContainer].
 * @property background window background behind the screens.
 * @property onBackground content drawn on [background].
 * @property surface the main surface of a screen.
 * @property onSurface default content colour on [surface].
 * @property surfaceVariant bars and cards that sit on [surface].
 * @property onSurfaceVariant secondary content: labels, hints, placeholders.
 * @property surfaceContainer menus.
 * @property surfaceContainerHigh dialogs.
 * @property outline borders of inputs and outlined buttons.
 * @property outlineVariant dividers.
 * @property error error text and error outlines.
 * @property onError content drawn on [error].
 * @property errorContainer background of an error label.
 * @property onErrorContainer content drawn on [errorContainer].
 * @property available presence colour of [team.elrant.bubbles.model.Status.Available].
 * @property busy presence colour of [team.elrant.bubbles.model.Status.Busy].
 * @property away presence colour of [team.elrant.bubbles.model.Status.Away].
 * @property offline presence colour of [team.elrant.bubbles.model.Status.Offline].
 */
@Immutable
data class BubblesColors(
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val background: Color,
    val onBackground: Color,
    val surface: Color,
    val onSurface: Color,
    val surfaceVariant: Color,
    val onSurfaceVariant: Color,
    val surfaceContainer: Color,
    val surfaceContainerHigh: Color,
    val outline: Color,
    val outlineVariant: Color,
    val error: Color,
    val onError: Color,
    val errorContainer: Color,
    val onErrorContainer: Color,
    val available: Color,
    val busy: Color,
    val away: Color,
    val offline: Color,
)

/** Builds a [TextStyle] with the given metrics; the type scale below is Material's default one. */
private fun style(size: Int, line: Int, weight: FontWeight, spacing: Float) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = spacing.sp)

/**
 * The type scale. The sizes and weights are the ones Material 3 shipped by default, which the screens were laid
 * out with, so removing Material changes no text metrics.
 *
 * @property headlineMedium page headings.
 * @property titleLarge large titles.
 * @property titleMedium section and window titles.
 * @property titleSmall group titles.
 * @property bodyLarge large running text.
 * @property bodyMedium default running text.
 * @property bodySmall small running text.
 * @property labelLarge buttons and emphasised labels.
 * @property labelMedium captions.
 * @property labelSmall the smallest captions.
 */
@Immutable
data class BubblesTypography(
    val headlineMedium: TextStyle = style(size = 28, line = 36, weight = FontWeight.Normal, spacing = 0f),
    val titleLarge: TextStyle = style(size = 22, line = 28, weight = FontWeight.Normal, spacing = 0f),
    val titleMedium: TextStyle = style(size = 16, line = 24, weight = FontWeight.Medium, spacing = 0.15f),
    val titleSmall: TextStyle = style(size = 14, line = 20, weight = FontWeight.Medium, spacing = 0.1f),
    val bodyLarge: TextStyle = style(size = 16, line = 24, weight = FontWeight.Normal, spacing = 0.5f),
    val bodyMedium: TextStyle = style(size = 14, line = 20, weight = FontWeight.Normal, spacing = 0.25f),
    val bodySmall: TextStyle = style(size = 12, line = 16, weight = FontWeight.Normal, spacing = 0.4f),
    val labelLarge: TextStyle = style(size = 14, line = 20, weight = FontWeight.Medium, spacing = 0.1f),
    val labelMedium: TextStyle = style(size = 12, line = 16, weight = FontWeight.Medium, spacing = 0.5f),
    val labelSmall: TextStyle = style(size = 11, line = 16, weight = FontWeight.Medium, spacing = 0.5f),
)

/**
 * Corner shapes.
 *
 * @property extraSmall menus and chips.
 * @property small cards and dragged rows.
 * @property medium text fields and buttons.
 * @property extraLarge dialogs.
 */
@Immutable
data class BubblesShapes(
    val extraSmall: CornerBasedShape = RoundedCornerShape(4.dp),
    val small: CornerBasedShape = RoundedCornerShape(8.dp),
    val medium: CornerBasedShape = RoundedCornerShape(12.dp),
    val extraLarge: CornerBasedShape = RoundedCornerShape(28.dp),
)
